#include "shm_ipc/ipc.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"
#include <vector>
#include <csignal>
namespace ipc = shm_ipc::typed;
using shm_ipc::Channel;
using shm_ipc::ChannelOptions;
using shm_ipc::kInvalidChunk;
struct Msg { uint64_t value, checksum; };
const uint32_t total = 256, per_slot = 4;
struct Cleanup {
  std::string name;
  Cleanup() : name(unique_channel("ab")) {}
  ~Cleanup() { Channel::destroy(name); }
};
int capacity(bool matched) {
  Cleanup c;
  Channel admin;
  shm_ipc::Publisher heavy1, heavy2, live;
  shm_ipc::Subscriber sub;
  const ChannelOptions opts(total, sizeof(Msg), 16, matched ? per_slot : 0);
  REQUIRE(admin.open(c.name, opts) && heavy1.open(c.name, opts) &&
          heavy2.open(c.name, opts) && live.open(c.name, opts) && sub.open(c.name, opts));
  unsigned h1=0,h2=0;
  while (heavy1.borrow<Msg>() != kInvalidChunk) ++h1;
  while (heavy2.borrow<Msg>() != kInvalidChunk) ++h2;
  const auto before=admin.stats();
  unsigned sent=0;
  for (unsigned i=0;i<100;++i) {
    const auto idx=live.borrow<Msg>();
    if (idx==kInvalidChunk) break;
    *live.payload<Msg>(idx)=Msg{i,i^0x42u};
    REQUIRE(live.publish<Msg>(idx));
    uint32_t got;
    REQUIRE(sub.dequeue(&got));
    REQUIRE(sub.payload<Msg>(got)->value==i && sub.payload<Msg>(got)->checksum==(i^0x42u));
    sub.release(got);
    ++sent;
  }
#if defined(NMIPC_SEGMENTED)
  CHECK(h1==per_slot && h2==per_slot && sent==100);
#else
  if (matched) CHECK(h1==per_slot && h2==per_slot && sent==100);
  else CHECK(h1+h2==total && sent==0);
#endif
  std::printf("capacity mode=%s effective_limit=%u heavy1=%u heavy2=%u free=%u survivor=%u/100\n",
              matched?"equal-quota":"automatic", admin.effective_options().publisher_chunk_limit,
              h1,h2,before.free_chunks,sent);
  heavy1.close(); heavy2.close(); live.close(); sub.close();
  CHECK(admin.stats().free_chunks==total);
  return g_failures?1:0;
}
int retained() {
  Cleanup c;
  const ChannelOptions opts(total,sizeof(Msg),16,per_slot);
  Channel admin;
  shm_ipc::Publisher old,next;
  shm_ipc::Subscriber sub;
  REQUIRE(admin.open(c.name,opts) && old.open(c.name,opts) && sub.open(c.name,opts));
  const auto slot=old.slot();
  for (unsigned i=0;i<per_slot;++i) {
    const auto idx=old.borrow<Msg>();
    REQUIRE(idx!=kInvalidChunk);
    *old.payload<Msg>(idx)=Msg{i,i+100};
    REQUIRE(old.publish<Msg>(idx));
  }
  old.close();
  for(unsigned i=0;i<64;++i) {
    REQUIRE(next.open(c.name,opts));
    if(next.slot()==slot) break;
    next.close();
  }
  REQUIRE(next.is_open() && next.slot()==slot);
  REQUIRE(next.borrow<Msg>()==kInvalidChunk);
  for(unsigned i=0;i<per_slot;++i) {
    uint32_t idx;
    REQUIRE(sub.dequeue(&idx));
    REQUIRE(sub.payload<Msg>(idx)->value==i && sub.payload<Msg>(idx)->checksum==i+100);
    sub.release(idx);
  }
  REQUIRE(next.borrow<Msg>()!=kInvalidChunk);
  next.close(); sub.close();
  CHECK(admin.stats().free_chunks==total);
  std::printf("retained samples after exact slot reuse: %u/%u intact\n",per_slot,per_slot);
  return g_failures?1:0;
}
int writer(const std::string& name, const std::string& ready, const std::string& go) {
#ifdef _WIN32
  SetErrorMode(SEM_FAILCRITICALERRORS | SEM_NOGPFAULTERRORBOX);
#endif
  ipc::Subscriber<Msg> sub;
  REQUIRE(sub.open(name));
  write_marker(ready);
  REQUIRE(wait_for_marker(go,10000));
  auto sample=sub.take();
  REQUIRE(sample && sample->value==123);
  // Deliberately violate the const view in a sacrificial child only.
  volatile uint64_t* bad=const_cast<volatile uint64_t*>(&sample->value);
  *bad=999;
  REQUIRE(*bad==999);
  return 0;
}
struct Child {
  ChildProcess p;
  std::string ready,go;
  Child(const std::string& exe,const std::string& name):
    ready(unique_flag_file("ab_ready")),go(unique_flag_file("ab_go")) {
    remove_marker(ready); remove_marker(go);
    p=spawn_child(exe,{"writer",name,ready,go});
  }
  ~Child() {
    if(p.valid&&!p.finished){kill_child_hard(p);wait_child_timeout(p,5000,0);}
    close_child(p);remove_marker(ready);remove_marker(go);
  }
};
int protection(const std::string& exe) {
  Cleanup c;
  Channel admin;
  ipc::Publisher<Msg> pub;
  ipc::Subscriber<Msg> sub;
  REQUIRE(admin.open(c.name,ChannelOptions(total,sizeof(Msg),16,per_slot)));
  REQUIRE(pub.open(c.name) && sub.open(c.name));
  Child child(exe,c.name);
  REQUIRE(child.p.valid && wait_for_marker(child.ready,10000));
  REQUIRE(pub.publish(Msg{123,456}).delivered==2);
  write_marker(child.go);
  int code=-1;
  REQUIRE(wait_child_timeout(child.p,10000,&code));
  auto got=sub.take();
  REQUIRE(got);
#ifdef NMIPC_SEGMENTED
#ifdef _WIN32
  CHECK(static_cast<uint32_t>(code)==0xc0000005u);
#else
  CHECK(code==128+SIGSEGV);
#endif
  CHECK(got->value==123 && got->checksum==456);
#else
  CHECK(code==0 && got->value==999 && got->checksum==456);
#endif
  std::printf("invalid subscriber write: child_exit=%d survivor_payload=%llu\n",
              code,static_cast<unsigned long long>(got->value));
  got.reset();
  admin.reclaim_dead_peers();
  REQUIRE(pub.publish(Msg{321,654}).delivered==1);
  auto fresh=sub.take();
  REQUIRE(fresh && fresh->value==321 && fresh->checksum==654);
  fresh.reset();
  CHECK(admin.stats().free_chunks==total);
  return g_failures?1:0;
}
int main(int argc,char** argv) {
  if(argc==5) return writer(argv[2],argv[3],argv[4]);
  return capacity(false) || capacity(true) || retained() || protection(current_executable_path(argv[0]));
}
