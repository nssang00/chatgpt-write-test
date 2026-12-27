// Real OS process scaling. Every child owns exactly ONE endpoint.
// All children register before any data is published, and remain registered
// until all senders finish and all consumers verify their entire streams.
#include "shm_ipc/ipc.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"

#include <chrono>
#include <set>
#include <vector>

namespace ipc = shm_ipc::typed;
using Clock = std::chrono::steady_clock;
struct Message { uint32_t source, seq; uint64_t checksum; };
const unsigned messages_per_publisher = 16;
uint64_t digest(unsigned s, unsigned q) {
  return (uint64_t(s) << 32) ^ (uint64_t(q) * 0x9e3779b9ULL) ^ 0xa5d3722bULL;
}
bool wait_marker(const std::string& path, int seconds) {
  const auto deadline = Clock::now() + std::chrono::seconds(seconds);
  do {
    if (marker_exists(path)) return true;
    sleep_ms(10);
  } while (Clock::now() < deadline);
  return marker_exists(path);
}

int worker(const std::string& role, const std::string& name, unsigned id,
           unsigned publishers, unsigned subscribers,
           const std::string& ready, const std::string& go) {
  if (role == "pub") {
    ipc::Publisher<Message> pub;
    REQUIRE(pub.open(name));
    write_marker(ready);
    REQUIRE(wait_marker(go, 90));
    for (unsigned seq = 0; seq < messages_per_publisher; ++seq) {
      auto loan = pub.loan();
      REQUIRE(loan);
      loan->source = id;
      loan->seq = seq;
      loan->checksum = digest(id, seq);
      const auto sent = loan.publish();
      REQUIRE(sent.accepted && sent.delivered == subscribers);
      // Four independent send rates: burst, 1 ms, 3 ms, 7 ms.
      // Timings are requested sleeps, not hard real-time assertions.
      const int delays[] = {0, 1, 3, 7};
      if (delays[id % 4]) sleep_ms(delays[id % 4]);
    }
    return 0;
  }
  REQUIRE(role == "sub");
  ipc::Subscriber<Message> sub;
  REQUIRE(sub.open(name));
  write_marker(ready);
  REQUIRE(wait_marker(go, 90));
  const auto deadline = Clock::now() + std::chrono::seconds(90);
  std::vector<unsigned> expected(publishers, 0);
  const unsigned total = publishers * messages_per_publisher;
  unsigned received = 0;
  while (received < total) {
    auto sample = sub.take();
    if (!sample) {
      REQUIRE(Clock::now() < deadline);
      sleep_ms(1);
      continue;
    }
    REQUIRE(sample->source < publishers);
    REQUIRE(sample->seq < messages_per_publisher);
    REQUIRE(sample->seq == expected[sample->source]);
    REQUIRE(sample->checksum == digest(sample->source, sample->seq));
    ++expected[sample->source];
    ++received;
    // Some consumers run at a different pace, with enough ring capacity
    // to hold the entire test stream even when the receiver is delayed.
    if (id % 4 == 3 && received % 32 == 0) sleep_ms(2);
    REQUIRE(Clock::now() < deadline);
  }
  for (unsigned n : expected) CHECK(n == messages_per_publisher);
  CHECK(sub.dropped_count() == 0);
  REQUIRE(wait_marker(go + ".done", 90));
  CHECK(!sub.take());
  CHECK(sub.dropped_count() == 0);
  return g_failures ? 1 : 0;
}

struct Children {
  std::vector<ChildProcess> processes;
  std::vector<std::string> ready;
  std::string name, go;
  Children() : name(unique_channel("process_scale")), go(unique_flag_file("scale_go")) {
    remove_marker(go);
    remove_marker(go + ".done");
  }
  ~Children() {
    // Kill all remaining children before waiting for any one of them.
    for (auto& p : processes)
      if (p.valid && !p.finished) kill_child_hard(p);
    for (auto& p : processes) {
      if (p.valid && !p.finished) wait_child_timeout(p, 5000, 0);
      close_child(p);
    }
    for (const auto& path : ready) remove_marker(path);
    remove_marker(go);
    remove_marker(go + ".done");
    shm_ipc::Channel::destroy(name);
  }
  bool all_ready() {
    const auto deadline = Clock::now() + std::chrono::seconds(90);
    for (;;) {
      bool ready_now = true;
      for (size_t i = 0; i < ready.size(); ++i) {
        int code = -1;
        if (wait_child_timeout(processes[i], 0, &code)) {
          std::fprintf(stderr, "child %u exited before barrier: %d\n",
                       static_cast<unsigned>(i), code);
          return false;
        }
        if (!marker_exists(ready[i])) ready_now = false;
      }
      if (ready_now) return true;
      if (Clock::now() >= deadline) return false;
      sleep_ms(10);
    }
  }
  bool wait_range(unsigned first, unsigned end) {
    // A single deadline for the entire group, not N individual timeouts.
    const auto deadline = Clock::now() + std::chrono::seconds(90);
    for (unsigned i = first; i < end; ++i) {
      const auto remaining = std::chrono::duration_cast<std::chrono::milliseconds>(
          deadline - Clock::now()).count();
      int code = -1;
      if (remaining < 0 ||
          !wait_child_timeout(processes[i], static_cast<int>(remaining), &code) ||
          code != 0) {
        std::fprintf(stderr, "child %u failed/timed out: %d\n", i, code);
        return false;
      }
    }
    return true;
  }
};

int run(const std::string& exe, unsigned publishers, unsigned subscribers) {
  REQUIRE(publishers > 0 && publishers <= 64 && subscribers > 0 && subscribers <= 64);
  Children children;
  shm_ipc::Channel admin;
  // Zero drops are expected: even a completely delayed receiver can buffer
  // the complete stream, and the pool can hold all messages simultaneously.
  const uint32_t pool = 2048, ring = 2048;
  REQUIRE(admin.open(children.name, shm_ipc::ChannelOptions(pool, sizeof(Message), ring)));
  std::set<uint32_t> pids;
  const auto start = Clock::now();
  for (unsigned k = 0; k < 2; ++k) {
    const unsigned n = k == 0 ? publishers : subscribers;
    for (unsigned i = 0; i < n; ++i) {
      const auto marker = unique_flag_file("scale_ready");
      remove_marker(marker);
      children.ready.push_back(marker);
      children.processes.push_back(spawn_child(exe, {
          k == 0 ? "pub" : "sub", children.name, std::to_string(i),
          std::to_string(publishers), std::to_string(subscribers), marker, children.go}));
      REQUIRE(children.processes.back().valid);
      REQUIRE(pids.insert(static_cast<uint32_t>(children.processes.back().pid)).second);
    }
  }
  REQUIRE(children.all_ready());
  const auto registered = admin.stats();
  REQUIRE(registered.active_publishers == publishers);
  REQUIRE(registered.active_subscribers == subscribers);
  // Confirm saturation against independent OS processes at the maximum.
  ipc::Publisher<Message> extra_pub;
  ipc::Subscriber<Message> extra_sub;
  if (publishers == 64) REQUIRE(!extra_pub.open(children.name));
  if (subscribers == 64) REQUIRE(!extra_sub.open(children.name));

  write_marker(children.go);
  REQUIRE(children.wait_range(0, publishers));
  write_marker(children.go + ".done");
  REQUIRE(children.wait_range(publishers, publishers + subscribers));
  const auto st = admin.stats();
  CHECK(st.active_publishers == 0 && st.active_subscribers == 0);
  CHECK(st.free_chunks == pool && st.loaned_chunks == 0 && st.published_chunks == 0);
  CHECK(st.total_published == publishers * messages_per_publisher);
  REQUIRE(extra_pub.open(children.name) && extra_sub.open(children.name));
  REQUIRE(extra_pub.publish(Message{0,0,digest(0,0)}).delivered == 1);
  {
    auto m = extra_sub.take();
    REQUIRE(m && m->checksum == digest(0,0));
  }
  extra_pub.close();
  extra_sub.close();
  CHECK(admin.stats().free_chunks == pool);
  const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now()-start).count();
  std::printf("scale: %u publisher processes + %u subscriber processes, %u unique PIDs, "
              "%u messages, %u deliveries, free=%u/%u, elapsed=%lld ms: %s\n",
              publishers, subscribers, static_cast<unsigned>(pids.size()),
              publishers * messages_per_publisher, publishers * messages_per_publisher * subscribers,
              admin.stats().free_chunks, pool, static_cast<long long>(ms), g_failures ? "FAIL" : "PASS");
  return g_failures ? 1 : 0;
}

int main(int argc, char** argv) {
  if (argc == 8) return worker(argv[1], argv[2], parse_int(argv[3]),
      parse_int(argv[4]), parse_int(argv[5]), argv[6], argv[7]);
  REQUIRE(argc == 3);
  return run(current_executable_path(argv[0]), parse_int(argv[1]), parse_int(argv[2]));
}
