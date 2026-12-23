// Publisher crash test:
//   A child publisher borrows 5 chunks (LOANED, never published), publishes one
//   message, then is SIGKILL'ed / TerminateProcess'ed.
//   A live publisher in the parent holds a LOANED chunk across the crash.
//   Verify:
//     * the dead publisher's published message is still readable & releasable
//     * reclaim_dead_peers() reclaims the 5 LOANED chunks back to FREE
//     * the live publisher's LOANED chunk is untouched and can still publish
//     * no deadlock, zero chunk leak afterwards

#include "shm_ipc/shm_ipc.hpp"
#include "process_util.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"

#include <string>
#include <vector>

using namespace shm_ipc;

namespace {

static const uint32_t kCrashMagic = 0x43524153u; // "CRAS"

ChannelOptions test_options() { return ChannelOptions(32, 256, 128); }

struct CrashMsg {
  uint32_t magic;
  uint32_t origin;
  uint32_t value;
  uint32_t pad;
};

int run_crash_pub(const std::vector<std::string>& args) {
  // --crash-pub <channel> <ready_file> <num_loaned>
  REQUIRE(args.size() >= 4);
  const std::string channel = args[1];
  const std::string ready_file = args[2];
  const uint32_t num_loaned = static_cast<uint32_t>(parse_int(args[3]));

  Publisher pub;
  REQUIRE(pub.open(channel, test_options()));

  // Loan chunks and leave them LOANED (never published, never cancelled).
  for (uint32_t i = 0; i < num_loaned; ++i) {
    uint32_t idx = pub.borrow<CrashMsg>();
    REQUIRE(idx != kInvalidChunk);
    CrashMsg* m = pub.payload<CrashMsg>(idx);
    REQUIRE(m != 0);
    m->magic = kCrashMagic;
    m->origin = 0xDEADu;
    m->value = i;
    m->pad = 0;
  }

  // Publish one message so there is also a PUBLISHED chunk owned by this
  // publisher when it dies.
  uint32_t pidx = pub.borrow<CrashMsg>();
  REQUIRE(pidx != kInvalidChunk);
  CrashMsg* pm = pub.payload<CrashMsg>(pidx);
  REQUIRE(pm != 0);
  pm->magic = kCrashMagic;
  pm->origin = 0xDEADu;
  pm->value = 777;
  pm->pad = 0;
  uint32_t delivered = 0;
  REQUIRE(pub.publish<CrashMsg>(pidx, &delivered));
  REQUIRE(delivered == 1);

  write_marker(ready_file);
  // Wait to be killed.
  for (int i = 0; i < 100000; ++i) sleep_ms(100);
  return 0;
}

} // namespace

int main(int argc, char** argv) {
  if (argc >= 2 && std::string(argv[1]) == "--crash-pub") {
    std::vector<std::string> args;
    for (int i = 1; i < argc; ++i) args.push_back(argv[i]);
    return run_crash_pub(args);
  }

  const std::string exe = current_executable_path(argv[0]);
  const std::string channel = unique_channel("pubcrash");
  const std::string ready_file = unique_flag_file("pubcrash_ready");

  Publisher live_pub;
  REQUIRE(live_pub.open(channel, test_options()));
  Subscriber live_sub;
  REQUIRE(live_sub.open(channel, test_options()));

  // Live publisher borrows a chunk and keeps it LOANED across the crash and
  // the reclaim sweep; it must NOT be touched by reclamation.
  uint32_t live_idx = live_pub.borrow<CrashMsg>();
  REQUIRE(live_idx != kInvalidChunk);
  CrashMsg* lm = live_pub.payload<CrashMsg>(live_idx);
  REQUIRE(lm != 0);
  lm->magic = kCrashMagic;
  lm->origin = 0x11AEu;
  lm->value = 4242;
  lm->pad = 0;

  std::vector<std::string> a;
  a.push_back("--crash-pub");
  a.push_back(channel);
  a.push_back(ready_file);
  a.push_back("5");
  ChildProcess child = spawn_child(exe, a);
  REQUIRE(child.valid);

  REQUIRE(wait_for_marker(ready_file, 20000));

  Channel admin;
  REQUIRE(admin.open(channel, test_options()));

  Channel::Stats st = admin.stats();
  CHECK(st.active_publishers == 2);
  CHECK(st.active_subscribers == 1);
  CHECK(st.loaned_chunks == 6);    // 5 dead-but-not-yet-reclaimed + 1 live
  CHECK(st.published_chunks == 1); // child's published message
  CHECK(st.free_chunks == 25);

  // Hard-kill the child publisher (SIGKILL / TerminateProcess).
  kill_child_hard(child);
  int code = -1;
  REQUIRE(wait_child_timeout(child, 10000, &code));
  CHECK(child.finished);
  close_child(child);

  // The dead publisher's published message must still be readable.
  uint32_t ridx = kInvalidChunk;
  REQUIRE(live_sub.dequeue(&ridx));
  const CrashMsg* rm = live_sub.payload<CrashMsg>(ridx);
  REQUIRE(rm != 0);
  CHECK(rm->magic == kCrashMagic);
  CHECK(rm->origin == 0xDEADu);
  CHECK(rm->value == 777);
  live_sub.release(ridx);

  st = admin.stats();
  CHECK(st.published_chunks == 0);
  CHECK(st.loaned_chunks == 6);
  CHECK(st.free_chunks == 26);

  // Reclaim. The dead publisher's 5 LOANED chunks must return to FREE, while
  // the live publisher's LOANED chunk (in this process) must remain untouched.
  Channel::ReclaimReport rep = admin.reclaim_dead_peers();
  CHECK(rep.dead_publishers == 1);
  CHECK(rep.dead_subscribers == 0);
  CHECK(rep.reclaimed_loaned_chunks == 5);
  CHECK(rep.freed_published_chunks == 0);

  st = admin.stats();
  CHECK(st.active_publishers == 1);
  CHECK(st.loaned_chunks == 1); // the live publisher's chunk
  CHECK(st.free_chunks == 31);
  CHECK(st.published_chunks == 0);

  // A second reclaim sweep must be a no-op (idempotent).
  Channel::ReclaimReport rep2 = admin.reclaim_dead_peers();
  CHECK(rep2.dead_publishers == 0);
  CHECK(rep2.dead_subscribers == 0);
  CHECK(rep2.reclaimed_loaned_chunks == 0);

  // The live publisher can still publish the chunk it held across the sweep.
  uint32_t delivered = 0;
  REQUIRE(live_pub.publish<CrashMsg>(live_idx, &delivered));
  CHECK(delivered == 1);
  uint32_t ridx2 = kInvalidChunk;
  REQUIRE(live_sub.dequeue(&ridx2));
  CHECK(ridx2 == live_idx);
  const CrashMsg* rm2 = live_sub.payload<CrashMsg>(ridx2);
  REQUIRE(rm2 != 0);
  CHECK(rm2->magic == kCrashMagic);
  CHECK(rm2->origin == 0x11AEu);
  CHECK(rm2->value == 4242);
  live_sub.release(ridx2);

  st = admin.stats();
  CHECK(st.free_chunks == 32);
  CHECK(st.loaned_chunks == 0);
  CHECK(st.published_chunks == 0);

  // The pool is fully usable again: a brand new publisher works.
  Publisher fresh;
  REQUIRE(fresh.open(channel, test_options()));
  uint32_t fidx = fresh.borrow<CrashMsg>();
  REQUIRE(fidx != kInvalidChunk);
  CrashMsg* fm = fresh.payload<CrashMsg>(fidx);
  REQUIRE(fm != 0);
  fm->magic = kCrashMagic;
  fm->origin = 2;
  fm->value = 99;
  delivered = 0;
  REQUIRE(fresh.publish<CrashMsg>(fidx, &delivered));
  CHECK(delivered == 1);
  uint32_t ridx3 = kInvalidChunk;
  REQUIRE(live_sub.dequeue(&ridx3));
  CHECK(live_sub.payload<CrashMsg>(ridx3)->value == 99);
  live_sub.release(ridx3);
  fresh.close();

  st = admin.stats();
  CHECK(st.free_chunks == 32);
  CHECK(st.active_publishers == 1);
  CHECK(st.active_subscribers == 1);

  live_sub.close();
  live_pub.close();
  admin.close();
  remove_marker(ready_file);
  Channel::destroy(channel);

  if (g_failures != 0) {
    std::fprintf(stderr, "test_publisher_crash: %d failure(s)\n", g_failures);
    return 1;
  }
  std::printf("test_publisher_crash: PASS\n");
  return 0;
}
