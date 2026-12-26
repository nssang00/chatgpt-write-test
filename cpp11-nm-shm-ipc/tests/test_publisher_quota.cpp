#include "shm_ipc/ipc.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"
#include <memory>
#include <vector>

namespace ipc = shm_ipc::typed;
using shm_ipc::Channel;
using shm_ipc::ChannelOptions;
using shm_ipc::kInvalidChunk;
struct Msg { uint64_t value; uint64_t check; };
struct Cleanup {
  std::string name;
  explicit Cleanup(const std::string& n) : name(n) {}
  ~Cleanup() { Channel::destroy(name); }
};
struct Child {
  ChildProcess p;
  std::string marker;
  Child(const std::string& exe, const std::string& name)
      : marker(unique_flag_file("quota_ready")) {
    remove_marker(marker);
    p = spawn_child(exe, {"--hold", name, marker});
  }
  ~Child() {
    if (p.valid && !p.finished) { kill_child_hard(p); wait_child_timeout(p, 5000, 0); }
    close_child(p);
    remove_marker(marker);
  }
};
int isolation() {
  Cleanup c(unique_channel("quota_isolation"));
  ipc::Publisher<Msg> heavy, live;
  ipc::Subscriber<Msg> fast, slow;
  REQUIRE(heavy.open(c.name, 4));
  REQUIRE(fast.open(c.name) && slow.open(c.name) && live.open(c.name));
  Channel admin;
  REQUIRE(admin.open(c.name));
  CHECK(admin.effective_options().publisher_chunk_limit == 5);
  // Four queued messages plus one retained sample fill the sender's quota.
  REQUIRE(heavy.publish(Msg{0, 100}).delivered == 2);
  auto pinned = slow.take();
  REQUIRE(pinned && pinned->value == 0);
  Msg m;
  REQUIRE(fast.receive(m));
  for (uint64_t i = 1; i <= 4; ++i) {
    REQUIRE(heavy.publish(Msg{i, i + 100}).delivered == 2);
    REQUIRE(fast.receive(m) && m.value == i && m.check == i + 100);
  }
  CHECK(!heavy.loan());
  CHECK(admin.stats().free_chunks == 3);
  for (uint64_t i = 10; i < 110; ++i) {
    // Slow queue is full; another publisher can still reach the fast reader.
    const auto r = live.publish(Msg{i, i + 100});
    REQUIRE(r.accepted && r.delivered == 1);
    REQUIRE(fast.receive(m) && m.value == i && m.check == i + 100);
    REQUIRE(pinned->value == 0 && pinned->check == 100);
  }
  CHECK(slow.dropped_count() == 100);
  pinned.reset();
  for (uint64_t i = 1; i <= 4; ++i) REQUIRE(slow.receive(m) && m.value == i);
  REQUIRE(heavy.publish(Msg{200, 300}).delivered == 2);
  REQUIRE(fast.receive(m) && slow.receive(m));
  CHECK(admin.stats().free_chunks == 8);
  return g_failures ? 1 : 0;
}
int reuse() {
  Cleanup c(unique_channel("quota_reuse"));
  const ChannelOptions opt(8, sizeof(Msg), 8, 5);
  shm_ipc::Publisher old, next;
  shm_ipc::Subscriber sub;
  Channel admin;
  REQUIRE(admin.open(c.name, opt) && old.open(c.name, opt) && sub.open(c.name, opt));
  const uint32_t slot = old.slot();
  for (uint64_t i = 0; i < 5; ++i) {
    auto idx = old.borrow<Msg>();
    REQUIRE(idx != kInvalidChunk);
    *old.payload<Msg>(idx) = Msg{i, i + 100};
    REQUIRE(old.publish<Msg>(idx));
  }
  CHECK(old.borrow<Msg>() == kInvalidChunk);
  old.close();
  // Force the exact slot to be recycled; previous generation's live chunks
  // are still charged against it, never overwritten or silently forgotten.
  for (unsigned i = 0; i < 64; ++i) {
    REQUIRE(next.open(c.name, opt));
    if (next.slot() == slot) break;
    next.close();
  }
  REQUIRE(next.is_open() && next.slot() == slot);
  CHECK(next.borrow<Msg>() == kInvalidChunk);
  uint32_t idx;
  for (uint64_t i = 0; i < 5; ++i) {
    REQUIRE(sub.dequeue(&idx));
    REQUIRE(sub.payload<Msg>(idx)->value == i);
    sub.release(idx);
  }
  for (unsigned i = 0; i < 5; ++i) REQUIRE(next.borrow<Msg>() != kInvalidChunk);
  CHECK(next.borrow<Msg>() == kInvalidChunk);
  next.close();
  CHECK(admin.stats().free_chunks == 8);
  return g_failures ? 1 : 0;
}
int crash(const std::string& exe) {
  Cleanup c(unique_channel("quota_crash"));
  ipc::Publisher<Msg> live;
  ipc::Subscriber<Msg> sub;
  Channel admin;
  REQUIRE(live.open(c.name, 4) && sub.open(c.name) && admin.open(c.name));
  Child child(exe, c.name);
  REQUIRE(child.p.valid && wait_for_marker(child.marker, 10000));
  CHECK(admin.stats().loaned_chunks == 5);
  CHECK(admin.stats().free_chunks == 3);
  Msg out;
  for (uint64_t i = 0; i < 100; ++i) {
    REQUIRE(live.publish(Msg{i, i + 1}).delivered == 1);
    REQUIRE(sub.receive(out) && out.value == i && out.check == i + 1);
  }
  kill_child_hard(child.p);
  int code = 0;
  REQUIRE(wait_child_timeout(child.p, 10000, &code) && code != 0);
  CHECK(admin.reclaim_dead_peers().reclaimed_loaned_chunks == 5);
  CHECK(admin.stats().free_chunks == 8);
  std::vector<ipc::Loan<Msg>> loans;
  for (unsigned i = 0; i < 5; ++i) { loans.push_back(live.loan()); REQUIRE(loans.back()); }
  CHECK(!live.loan());
  loans.clear();
  CHECK(admin.stats().free_chunks == 8);
  return g_failures ? 1 : 0;
}
int main(int argc, char** argv) {
  if (argc == 4 && std::string(argv[1]) == "--hold") {
    ipc::Publisher<Msg> pub;
    REQUIRE(pub.open(argv[2]));
    std::vector<ipc::Loan<Msg>> loans;
    for (unsigned i = 0; i < 5; ++i) { loans.push_back(pub.loan()); REQUIRE(loans.back()); }
    REQUIRE(!pub.loan());
    write_marker(argv[3]);
    for (;;) sleep_ms(100);
  }
  if (argc != 2) return 1;
  const std::string mode = argv[1];
  int result = 1;
  if (mode == "isolation") result = isolation();
  if (mode == "reuse") result = reuse();
  if (mode == "crash") result = crash(current_executable_path(argv[0]));
  std::printf("quota %s: %s\n", mode.c_str(), result ? "FAIL" : "PASS");
  return result;
}
