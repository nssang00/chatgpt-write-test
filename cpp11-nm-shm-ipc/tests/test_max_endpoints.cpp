// Eight independent processes, each owning 16 endpoints. All 64 publisher
// and 64 subscriber slots are live concurrently, and a 65th open must fail.
#include "shm_ipc/ipc.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"
#include <memory>
#include <vector>
#include <chrono>
#include <thread>

namespace ipc = shm_ipc::typed;
struct Msg { uint32_t source, seq; uint64_t checksum; };
const unsigned groups = 4, ports = 16, count = 4, total = groups * ports * count;
uint64_t digest(unsigned s, unsigned q) { return (uint64_t(s) << 32) ^ q ^ 0x3b9aca007ULL; }
int worker(const std::string& role, const std::string& name, unsigned group,
           const std::string& ready, const std::string& go) {
  if (role == "pub") {
    std::vector<std::unique_ptr<ipc::Publisher<Msg>>> pubs;
    for (unsigned i = 0; i < ports; ++i) {
      pubs.emplace_back(new ipc::Publisher<Msg>());
      REQUIRE(pubs.back()->open(name));
    }
    write_marker(ready);
    REQUIRE(wait_for_marker(go, 30000));
    for (unsigned q = 0; q < count; ++q) for (unsigned i = 0; i < ports; ++i) {
      const unsigned s = group * ports + i;
      REQUIRE(pubs[i]->publish(Msg{s,q,digest(s,q)}).delivered == 64);
    }
    return 0;
  }
  std::vector<std::unique_ptr<ipc::Subscriber<Msg>>> subs;
  for (unsigned i = 0; i < ports; ++i) {
    subs.emplace_back(new ipc::Subscriber<Msg>());
    REQUIRE(subs.back()->open(name));
  }
  write_marker(ready);
  REQUIRE(wait_for_marker(go, 30000));
  const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(45);
  unsigned next[ports][64] = {}, received[ports] = {};
  unsigned completed = 0;
  while (completed < ports) {
    bool progress = false;
    for (unsigned i = 0; i < ports; ++i) {
      if (received[i] == total) continue;
      auto m = subs[i]->take();
      if (!m) continue;
      REQUIRE(m->source < 64 && m->seq == next[i][m->source] &&
              m->checksum == digest(m->source,m->seq));
      ++next[i][m->source]; progress = true;
      if (++received[i] == total) ++completed;
    }
    REQUIRE(std::chrono::steady_clock::now() < deadline);
    if (!progress) sleep_ms(1);
  }
  for (unsigned i = 0; i < ports; ++i) {
    CHECK(subs[i]->dropped_count() == 0);
    CHECK(!subs[i]->take());
  }
  // Keep all subscribers registered until all publishers have finished;
  // the parent releases this barrier after the last producer exits.
  REQUIRE(wait_for_marker(go + ".done", 30000));
  return g_failures ? 1 : 0;
}
struct Children {
  std::vector<ChildProcess> ps;
  std::vector<std::string> markers;
  std::string channel, go;
  Children() : channel(unique_channel("max_endpoints")), go(unique_flag_file("max_go")) {
    remove_marker(go); remove_marker(go + ".done");
  }
  ~Children() {
    for (auto& p : ps) {
      if (p.valid && !p.finished) { kill_child_hard(p); wait_child_timeout(p, 5000, 0); }
      close_child(p);
    }
    for (auto& m : markers) remove_marker(m);
    remove_marker(go); remove_marker(go + ".done");
    shm_ipc::Channel::destroy(channel);
  }
};
int main(int argc, char** argv) {
  if (argc == 6) return worker(argv[1], argv[2], parse_int(argv[3]), argv[4], argv[5]);
  Children c;
  shm_ipc::Channel admin;
  REQUIRE(admin.open(c.channel, shm_ipc::ChannelOptions(1024, sizeof(Msg), 512)));
  const auto exe = current_executable_path(argv[0]);
  for (unsigned k=0;k<2;++k) for(unsigned group=0;group<groups;++group) {
    const auto marker = unique_flag_file("max_ready");
    remove_marker(marker); c.markers.push_back(marker);
    c.ps.push_back(spawn_child(exe, {k==0?"pub":"sub",c.channel,std::to_string(group),marker,c.go}));
    REQUIRE(c.ps.back().valid);
  }
  for (const auto& m : c.markers) REQUIRE(wait_for_marker(m, 30000));
  CHECK(admin.stats().active_publishers == 64 && admin.stats().active_subscribers == 64);
  ipc::Publisher<Msg> extra_pub;
  ipc::Subscriber<Msg> extra_sub;
  CHECK(!extra_pub.open(c.channel) && !extra_sub.open(c.channel));
  write_marker(c.go);
  for (unsigned i=0;i<groups;++i) {
    int code=-1;
    REQUIRE(wait_child_timeout(c.ps[i], 60000, &code) && code==0);
  }
  write_marker(c.go + ".done");
  for (unsigned i=groups;i<2*groups;++i) {
    int code=-1;
    REQUIRE(wait_child_timeout(c.ps[i], 60000, &code) && code==0);
  }
  const auto st=admin.stats();
  CHECK(st.free_chunks==1024 && st.loaned_chunks==0 && st.published_chunks==0);
  CHECK(st.active_publishers==0 && st.active_subscribers==0);
  REQUIRE(extra_pub.open(c.channel) && extra_sub.open(c.channel));
  REQUIRE(extra_pub.publish(Msg{0,0,digest(0,0)}).delivered==1);
  REQUIRE(extra_sub.take());
  extra_pub.close();extra_sub.close();
  CHECK(admin.stats().free_chunks==1024);
  std::printf("64:64 (%u processes, %u messages, %u deliveries): %s\n", 2*groups,total,total*64,g_failures?"FAIL":"PASS");
  return g_failures?1:0;
}
