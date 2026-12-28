// Independent process rates: 1 ms / 4 ms producers, 1 ms / 8 ms
// consumers, plus one paused consumer. No timing threshold as CI varies.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <chrono>
#include <vector>

namespace ipc = shm_ipc::typed;
struct Msg { uint32_t source, seq; uint64_t checksum; };
const unsigned messages = 60, total = 2 * messages;
#if defined(NMIPC_SEGMENTED) || defined(NMIPC_RATE_COMPARE)
// Each source sends 60 distinct samples; asynchronous queues may retain disjoint
// subsets. Reserve at least all 60 so this checks FIFO overflow, not pool exhaustion.
const unsigned pool = 4096, quota = 64;
#else
const unsigned pool = 128, quota = 0;
#endif
uint64_t digest(unsigned s, unsigned q) { return (uint64_t(s) << 32) ^ q ^ 0x7385abULL; }
int worker(const std::string& role, const std::string& name, unsigned id,
           const std::string& ready, const std::string& go) {
  if (role == "pub") {
    ipc::Publisher<Msg> pub;
    REQUIRE(pub.open(name));
    write_marker(ready);
    REQUIRE(wait_for_marker(go, 10000));
    for (unsigned seq=0;seq<messages;++seq) {
      const auto result=pub.publish(Msg{id,seq,digest(id,seq)});
      REQUIRE(result.accepted);
      sleep_ms(id==0?1:4);
    }
    return 0;
  }
  ipc::Subscriber<Msg> sub;
  REQUIRE(sub.open(name));
  write_marker(ready);
  REQUIRE(wait_for_marker(go, 10000));
  if (id==2) REQUIRE(wait_for_marker(go + ".done", 20000));
  const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(20);
  unsigned received=0, next[2]={};
  while (true) {
    auto m=sub.take();
    if (m) {
      REQUIRE(m->source<2 && m->seq<messages && m->seq>=next[m->source]);
      REQUIRE(m->checksum==digest(m->source,m->seq));
      next[m->source]=m->seq+1;
      ++received;
    } else if (marker_exists(go+".done")) {
      // The marker is written only after both producer processes exited.
      // Recheck after observing it to exclude the last enqueue race.
      auto last=sub.take();
      if (!last) break;
      REQUIRE(last->source<2 && last->seq<messages && last->seq>=next[last->source]);
      REQUIRE(last->checksum==digest(last->source,last->seq));
      next[last->source]=last->seq+1;
      ++received;
    }
    REQUIRE(std::chrono::steady_clock::now()<deadline);
    sleep_ms(id==1?8:1);
  }
  const uint64_t dropped=sub.dropped_count();
  CHECK(received+dropped==total);
  CHECK(received>0);
  if(id==2) CHECK(received==16 && dropped==total-16);
  std::printf("receiver %u: received=%u dropped=%llu\n",id,received,static_cast<unsigned long long>(dropped));
  return g_failures?1:0;
}
struct Cleanup {
  std::string name,go;
  std::vector<std::string> markers;
  std::vector<ChildProcess> children;
  Cleanup():name(unique_channel("rate_mix")),go(unique_flag_file("rate_go")) {
    remove_marker(go);remove_marker(go+".done");
  }
  ~Cleanup(){
    for(auto& p:children){
      if(p.valid&&!p.finished){kill_child_hard(p);wait_child_timeout(p,5000,0);}
      close_child(p);
    }
    for(auto& m:markers)remove_marker(m);
    remove_marker(go);remove_marker(go+".done");
    shm_ipc::Channel::destroy(name);
  }
};
int main(int argc,char** argv){
  if(argc==6)return worker(argv[1],argv[2],parse_int(argv[3]),argv[4],argv[5]);
  Cleanup c;
  shm_ipc::Channel admin;
  REQUIRE(admin.open(c.name,shm_ipc::ChannelOptions(pool,sizeof(Msg),16,quota)));
  const auto exe=current_executable_path(argv[0]);
  for(unsigned role=0;role<2;++role)for(unsigned i=0;i<(role==0?2u:3u);++i){
    const auto ready=unique_flag_file("rate_ready");
    remove_marker(ready);c.markers.push_back(ready);
    c.children.push_back(spawn_child(exe,{role==0?"pub":"sub",c.name,std::to_string(i),ready,c.go}));
    REQUIRE(c.children.back().valid);
  }
  for(auto& m:c.markers)REQUIRE(wait_for_marker(m,10000));
  write_marker(c.go);
  for(unsigned i=0;i<2;++i){int code=-1;REQUIRE(wait_child_timeout(c.children[i],20000,&code)&&code==0);}
  write_marker(c.go+".done");
  for(unsigned i=2;i<5;++i){int code=-1;REQUIRE(wait_child_timeout(c.children[i],30000,&code)&&code==0);}
  const auto st=admin.stats();
  CHECK(st.free_chunks==pool&&st.loaned_chunks==0&&st.published_chunks==0);
  CHECK(st.active_publishers==0&&st.active_subscribers==0);
  return g_failures?1:0;
}
