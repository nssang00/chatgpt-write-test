// Concurrent threads in one process exercise POSIX's process-scoped lock
// behavior as well as registration/reclaim/slot reuse while traffic flows.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"

#include <atomic>
#include <chrono>
#include <thread>
#include <vector>

namespace ipc = shm_ipc::typed;
struct Msg { uint32_t publisher; uint32_t seq; uint64_t checksum; };
const uint32_t publishers = 3, subscribers = 2, messages = 1000;
const uint32_t depth = 4096;
uint64_t checksum(uint32_t pub, uint32_t seq) {
  return (static_cast<uint64_t>(pub) << 32) ^ seq ^ 0x123456789abcdef0ULL;
}

int main() {
  const std::string name = unique_channel("threaded_churn");
  shm_ipc::Channel admin;
  REQUIRE(admin.open(name, shm_ipc::ChannelOptions(depth * 2, sizeof(Msg), depth)));
  const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(45);
  std::atomic<bool> go(false), failed(false);
  std::atomic<unsigned> ready(0);
  std::vector<std::thread> workers;
  for (uint32_t p = 0; p < publishers; ++p) {
    workers.emplace_back([&,p]() {
      ipc::Publisher<Msg> pub;
      if (!pub.open(name)) { failed = true; return; }
      ++ready;
      while (!go && !failed) std::this_thread::yield();
      for (uint32_t seq = 0; seq < messages && !failed; ++seq) {
        Msg m = {p, seq, checksum(p, seq)};
        const auto r = pub.publish(m);
        if (!r || r.delivered < subscribers) {
          std::fprintf(stderr, "publisher %u failed at %u\n", p, seq);
          failed = true;
        }
      }
    });
  }
  for (uint32_t s = 0; s < subscribers; ++s) {
    workers.emplace_back([&,s]() {
      ipc::Subscriber<Msg> sub;
      if (!sub.open(name)) { failed = true; return; }
      ++ready;
      while (!go && !failed) std::this_thread::yield();
      uint32_t next[publishers] = {};
      for (uint32_t n = 0; n < publishers * messages && !failed;) {
        auto sample = sub.take();
        if (!sample) {
          if (std::chrono::steady_clock::now() > deadline) {
            std::fprintf(stderr, "subscriber %u timed out at %u\n", s, n);
            failed = true;
          } else {
            std::this_thread::yield();
          }
          continue;
        }
        const Msg& m = *sample;
        if (m.publisher >= publishers ||
            m.seq != next[m.publisher] ||
            m.checksum != checksum(m.publisher, m.seq)) {
          std::fprintf(stderr, "subscriber %u received corrupted/out-of-order data\n", s);
          failed = true;
          break;
        }
        ++next[m.publisher];
        ++n;
      }
      if (sub.dropped_count() != 0) failed = true;
    });
  }
  workers.emplace_back([&]() {
    ++ready;
    while (!go && !failed) std::this_thread::yield();
    for (int i = 0; i < 96 && !failed; ++i) {
      ipc::Subscriber<Msg> temporary;
      if (!temporary.open(name)) { failed = true; return; }
      // Open/reclaim/close concurrently with publishers and long-lived readers.
      admin.reclaim_dead_peers();
      Msg m;
      if (temporary.receive(m) &&
          (m.publisher >= publishers || m.checksum != checksum(m.publisher, m.seq)))
        failed = true;
    }
  });
  while (ready != publishers + subscribers + 1 && !failed) {
    if (std::chrono::steady_clock::now() > deadline) { failed = true; break; }
    std::this_thread::yield();
  }
  go = true;
  for (auto& thread : workers) thread.join();
  CHECK(!failed);
  const auto st = admin.stats();
  CHECK(st.free_chunks == depth * 2);
  CHECK(st.loaned_chunks == 0);
  CHECK(st.published_chunks == 0);
  CHECK(st.active_publishers == 0 && st.active_subscribers == 0);
  CHECK(st.total_published == publishers * messages);
  admin.close();
  shm_ipc::Channel::destroy(name);
  std::printf("test_threaded_churn: %s (%u messages, %u receivers, 96 slot churns)\n",
              g_failures ? "FAIL" : "PASS", publishers * messages, subscribers);
  return g_failures ? 1 : 0;
}
