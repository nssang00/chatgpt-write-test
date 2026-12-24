// Live producer and consumer continue exchanging messages while a separate
// producer process is repeatedly hard-killed at varied times under load.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <chrono>
#include <thread>

namespace ipc = shm_ipc::typed;
struct Msg { uint32_t source; uint32_t seq; uint64_t check; };
uint64_t digest(uint32_t src, uint32_t seq) {
  return (static_cast<uint64_t>(src) << 32) ^ seq ^ 0x9e3779b97f4a7c15ULL;
}
Msg message(uint32_t src, uint32_t seq) {
  Msg m = {src, seq, digest(src, seq)};
  return m;
}
bool valid(const Msg& m) { return m.check == digest(m.source, m.seq); }

int main(int argc, char** argv) {
  if (argc == 5 && std::string(argv[1]) == "--victim") {
    ipc::Publisher<Msg> pub;
    REQUIRE(pub.open(argv[2]));
    const uint32_t generation = static_cast<uint32_t>(parse_int(argv[4]));
    write_marker(argv[3]);
    for (uint32_t seq = 0;; ++seq) {
      pub.publish(message(generation, seq));
      if ((seq & 31u) == 31u) std::this_thread::yield();
    }
  }
  const uint32_t depth = 64, rounds = 20;
  const std::string name = unique_channel("mixed_crash_load");
  const std::string exe = current_executable_path(argv[0]);
  shm_ipc::Channel admin;
  REQUIRE(admin.open(name, shm_ipc::ChannelOptions(depth * 2, sizeof(Msg), depth)));
  ipc::Publisher<Msg> pub;
  ipc::Subscriber<Msg> sub;
  REQUIRE(pub.open(name));
  REQUIRE(sub.open(name));
  uint32_t live_seq = 0, received_live = 0;

  // Every received live message must be the next successfully enqueued value.
  // Victim messages may be dropped, but any that are received must be intact.
  auto drain = [&]() {
    for (uint32_t i = 0; i < depth * 2; ++i) {
      auto s = sub.take();
      if (!s) break;
      CHECK(valid(*s));
      if (s->source == 0) {
        CHECK(s->seq == received_live);
        ++received_live;
      }
    }
  };

  for (uint32_t round = 1; round <= rounds; ++round) {
    const std::string marker = unique_flag_file("mixed_victim");
    remove_marker(marker);
    ChildProcess child = spawn_child(exe, {"--victim", name, marker, std::to_string(round)});
    REQUIRE(child.valid);
    if (!wait_for_marker(marker, 10000)) {
      kill_child_hard(child);
      wait_child_timeout(child, 5000, 0);
      close_child(child);
      remove_marker(marker);
      REQUIRE(false);
    }
    // Independent killer, so a blocked survivor cannot prevent termination.
    std::thread killer([&]() {
      sleep_ms(1 + static_cast<int>((round * 13u) % 17u));
      kill_child_hard(child);
    });
    for (int i = 0; i < 32; ++i) {
      drain();
      const auto r = pub.publish(message(0, live_seq));
      if (r && r.delivered == 1) ++live_seq;
    }
    killer.join();
    int exit_code = 0;
    const bool dead = wait_child_timeout(child, 5000, &exit_code);
    if (!dead) { kill_child_hard(child); wait_child_timeout(child, 5000, 0); }
    close_child(child);
    remove_marker(marker);
    REQUIRE(dead && exit_code != 0);
    // No manual repair before first post-crash message; old queue must drain.
    drain();
    REQUIRE(pub.publish(message(0, live_seq)).delivered == 1);
    ++live_seq;
    drain();
    CHECK(received_live == live_seq);
    admin.reclaim_dead_peers();
    const auto st = admin.stats();
    REQUIRE(st.free_chunks == depth * 2);
    REQUIRE(st.loaned_chunks == 0 && st.published_chunks == 0);
    REQUIRE(st.active_publishers == 1 && st.active_subscribers == 1);
  }
  pub.close();
  sub.close();
  admin.close();
  shm_ipc::Channel::destroy(name);
  std::printf("test_mixed_crash_load: %s (%u kills, %u intact live messages)\n",
              g_failures ? "FAIL" : "PASS", rounds, received_live);
  return g_failures ? 1 : 0;
}
