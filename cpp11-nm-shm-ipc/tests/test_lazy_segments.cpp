// B1/B2/B3 comparison: a queued sample must survive even when the publisher
// dies before the subscriber obtains its first data mapping.
#include "shm_ipc/shm_ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
using namespace shm_ipc;
struct Msg { uint64_t seq, check; };
const ChannelOptions options(256, sizeof(Msg), 16, 4);
struct Cleanup {
  std::string name;
  Cleanup() : name(unique_channel("lazy_lifetime")) {}
  ~Cleanup() { Channel::destroy(name); }
};
struct Child {
  ChildProcess p;
  std::string ready;
  Child(const std::string& exe, const std::string& name) : ready(unique_flag_file("lazy_ready")) {
    remove_marker(ready); p=spawn_child(exe,{"writer",name,ready});
  }
  ~Child() {
    if(p.valid&&!p.finished){kill_child_hard(p);wait_child_timeout(p,5000,0);}
    close_child(p);remove_marker(ready);
  }
};
int writer(const std::string& name,const std::string& marker) {
  Publisher pub;
  REQUIRE(pub.open(name, options));
  for (uint64_t i=0;i<2;++i) {
    auto idx=pub.borrow<Msg>(); REQUIRE(idx!=kInvalidChunk);
    *pub.payload<Msg>(idx)=Msg{i,i+123};
    uint32_t delivered=0;
    REQUIRE(pub.publish<Msg>(idx,&delivered) && delivered==1);
  }
  REQUIRE(pub.borrow<Msg>()!=kInvalidChunk); // intentionally orphan a loan
  write_marker(marker);
  for(;;) sleep_ms(100);
}
int run(const std::string& exe) {
  Cleanup c;
  {
    Channel admin;
    Subscriber sub;
    REQUIRE(admin.open(c.name,options) && sub.open(c.name,options));
    const auto initial=admin.stats();
    const auto before=sub.stats();
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
    REQUIRE(initial.data_segments==64 && initial.local_data_mappings==0);
    REQUIRE(initial.local_data_handles==64 && before.local_data_handles==64);
    REQUIRE(before.local_data_mappings==0);
#elif defined(NMIPC_LAZY_SEGMENTS)
    REQUIRE(initial.data_segments==0 && initial.local_data_mappings==0);
    REQUIRE(before.local_data_mappings==0);
#else
    REQUIRE(initial.data_segments==64 && initial.local_data_mappings==64);
    REQUIRE(before.local_data_mappings==64);
#endif
    // The passive subscriber must retain data without an admin anchor.
    admin.close();
    Child child(exe,c.name);
    REQUIRE(child.p.valid && wait_for_marker(child.ready,10000));
    const auto queued=sub.stats();
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
    REQUIRE(queued.data_segments==64 && queued.local_data_mappings==0);
#elif defined(NMIPC_LAZY_SEGMENTS)
    REQUIRE(queued.data_segments==1 && queued.local_data_mappings==0);
#endif
    REQUIRE(queued.published_chunks==2 && queued.loaned_chunks==1);
    kill_child_hard(child.p); int code=0;
    REQUIRE(wait_child_timeout(child.p,10000,&code) && code!=0);
    REQUIRE(admin.open(c.name,options));
    const auto report=admin.reclaim_dead_peers();
    admin.close();
    REQUIRE(report.dead_publishers==1 && report.reclaimed_loaned_chunks==1);
    uint32_t idx;
    REQUIRE(sub.dequeue(&idx));
    REQUIRE(sub.payload<Msg>(idx)->seq==0 && sub.payload<Msg>(idx)->check==123);
    const auto first=sub.stats();
    sub.release(idx);
    REQUIRE(sub.dequeue(&idx));
    REQUIRE(sub.payload<Msg>(idx)->seq==1 && sub.payload<Msg>(idx)->check==124);
    sub.release(idx);
    Publisher replacement;
    REQUIRE(replacement.open(c.name,options));
    const auto writer_stats=replacement.stats();
    auto loan=replacement.borrow<Msg>(); REQUIRE(loan!=kInvalidChunk);
    *replacement.payload<Msg>(loan)=Msg{2,125};
    REQUIRE(replacement.publish<Msg>(loan));
    REQUIRE(sub.dequeue(&idx) && sub.payload<Msg>(idx)->seq==2);
    sub.release(idx);
    const auto after=sub.stats();
#ifdef NMIPC_LAZY_SEGMENTS
#ifdef NMIPC_SHARED_CONTEXT
    REQUIRE(first.local_data_mappings==1 && writer_stats.local_data_mappings==2);
#else
    REQUIRE(first.local_data_mappings==1 && writer_stats.local_data_mappings==1);
#endif
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
    REQUIRE(after.data_segments==64 && after.local_data_mappings==2);
    REQUIRE(writer_stats.local_data_handles==65 && after.local_data_handles==64);
#else
    REQUIRE(after.data_segments==2 && after.local_data_mappings==2);
#endif
    REQUIRE(admin.open(c.name,options));
#ifdef NMIPC_SHARED_CONTEXT
    REQUIRE(admin.stats().local_data_mappings==2);
#else
    REQUIRE(admin.stats().local_data_mappings==0);
#endif
#else
    REQUIRE(admin.open(c.name,options));
#endif
    REQUIRE(after.free_chunks==options.num_chunks && after.loaned_chunks==0 && after.published_chunks==0);
    std::printf("data segments initial=%u queued=%u final=%u; local payload mappings admin=%u, subscriber before=%u first=%u final=%u, publisher=%u; late read after kill: PASS\n",
      initial.data_segments,queued.data_segments,after.data_segments,admin.stats().local_data_mappings,
      before.local_data_mappings,first.local_data_mappings,after.local_data_mappings,writer_stats.local_data_mappings);
    std::printf("local section handles admin=%u subscriber=%u publisher=%u\n",initial.local_data_handles,after.local_data_handles,writer_stats.local_data_handles);
  }
  REQUIRE(Channel::destroy(c.name));
  // Recreate with a different payload size; stale backing must not interfere.
  {
    Channel admin;
    Publisher pub;
    Subscriber sub;
    const ChannelOptions next(256,4096,16,4);
    REQUIRE(admin.open(c.name,next) && pub.open(c.name,next) && sub.open(c.name,next));
    auto idx=pub.borrow<Msg>(); REQUIRE(idx!=kInvalidChunk);
    *pub.payload<Msg>(idx)=Msg{5,128};
    REQUIRE(pub.publish<Msg>(idx));
    uint32_t got; REQUIRE(sub.dequeue(&got) && sub.payload<Msg>(got)->check==128);
    sub.release(got);
  }
  REQUIRE(Channel::destroy(c.name));
  return g_failures?1:0;
}
int main(int argc,char** argv) {
  if(argc==4) return writer(argv[2],argv[3]);
  return run(current_executable_path(argv[0]));
}
