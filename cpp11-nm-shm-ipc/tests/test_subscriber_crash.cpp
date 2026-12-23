// Subscriber crash test:
//   A child subscriber receives 3 messages and holds them (dequeued, NOT
//   released), then is SIGKILL'ed / TerminateProcess'ed while its ring also
//   contains unread messages (batch B).
//   A live subscriber in the parent holds 2 chunks of batch B and 2 of batch C
//   across the crash.
//   Verify:
//     * reclaim_dead_peers() clears the dead subscriber's bit from every
//       PUBLISHED chunk, frees chunks whose reader_mask reaches zero, and
//       releases the dead subscriber slot
//     * chunks still referenced by the live subscriber stay PUBLISHED until the
//       live subscriber releases them
//     * the live subscriber continues to receive messages unaffected
//     * zero chunk leak afterwards; a new subscriber can attach and receive

#include "shm_ipc/shm_ipc.hpp"
#include "process_util.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"

#include <string>
#include <vector>

using namespace shm_ipc;

namespace {

static const uint32_t kSubMagic = 0x53435253u; // "SCRS"

ChannelOptions test_options() { return ChannelOptions(32, 256, 128); }

struct SubMsg {
  uint32_t magic;
  uint32_t kind;
  uint32_t value;
  uint32_t pad;
};

bool dequeue_one(Subscriber& s, uint32_t* idx, int timeout_ms) {
  int waited = 0;
  while (waited <= timeout_ms) {
    if (s.dequeue(idx)) return true;
    sleep_ms(1);
    ++waited;
  }
  return false;
}

bool publish_value(Publisher& pub, uint32_t kind, uint32_t value,
                   uint32_t expected_delivered) {
  uint32_t idx = kInvalidChunk;
  for (int i = 0; i < 20000; ++i) {
    idx = pub.borrow<SubMsg>();
    if (idx != kInvalidChunk) break;
    sleep_ms(1);
  }
  if (idx == kInvalidChunk) return false;
  SubMsg* m = pub.payload<SubMsg>(idx);
  if (!m) return false;
  m->magic = kSubMagic;
  m->kind = kind;
  m->value = value;
  m->pad = 0;
  uint32_t delivered = 0;
  if (!pub.publish<SubMsg>(idx, &delivered)) return false;
  return delivered == expected_delivered;
}

int run_crash_sub(const std::vector<std::string>& args) {
  // --crash-sub <channel> <ready1> <ready2> <hold_count>
  REQUIRE(args.size() >= 5);
  const std::string channel = args[1];
  const std::string ready1 = args[2];
  const std::string ready2 = args[3];
  const uint32_t hold_count = static_cast<uint32_t>(parse_int(args[4]));

  Subscriber sub;
  REQUIRE(sub.open(channel, test_options()));
  write_marker(ready1);

  uint32_t held = 0;
  int idle = 0;
  while (held < hold_count) {
    uint32_t idx = kInvalidChunk;
    if (sub.dequeue(&idx)) {
      // Dequeue and hold WITHOUT releasing (borrowed chunk).
      ++held;
      idle = 0;
    } else {
      sleep_ms(1);
      if (++idle > 30000) {
        std::fprintf(stderr, "crash-sub: timeout waiting for messages (%u/%u)\n",
                     held, hold_count);
        return 3;
      }
    }
  }
  write_marker(ready2);
  for (int i = 0; i < 100000; ++i) sleep_ms(100);
  return 0;
}

} // namespace

int main(int argc, char** argv) {
  if (argc >= 2 && std::string(argv[1]) == "--crash-sub") {
    std::vector<std::string> args;
    for (int i = 1; i < argc; ++i) args.push_back(argv[i]);
    return run_crash_sub(args);
  }

  const std::string exe = current_executable_path(argv[0]);
  const std::string channel = unique_channel("subcrash");
  const std::string ready1 = unique_flag_file("subcrash_ready1");
  const std::string ready2 = unique_flag_file("subcrash_ready2");

  Publisher pub;
  REQUIRE(pub.open(channel, test_options()));
  Subscriber live;
  REQUIRE(live.open(channel, test_options()));

  Channel admin;
  REQUIRE(admin.open(channel, test_options()));

  std::vector<std::string> a;
  a.push_back("--crash-sub");
  a.push_back(channel);
  a.push_back(ready1);
  a.push_back(ready2);
  a.push_back("3");
  ChildProcess child = spawn_child(exe, a);
  REQUIRE(child.valid);
  REQUIRE(wait_for_marker(ready1, 20000));

  // Batch A: 3 messages -> both subscribers receive them. The child holds
  // all 3 without releasing; the live subscriber reads and releases them.
  for (uint32_t i = 0; i < 3; ++i) {
    REQUIRE(publish_value(pub, 1, 100 + i, 2));
  }
  for (uint32_t i = 0; i < 3; ++i) {
    uint32_t idx = kInvalidChunk;
    REQUIRE(dequeue_one(live, &idx, 10000));
    const SubMsg* m = live.payload<SubMsg>(idx);
    REQUIRE(m != 0);
    CHECK(m->magic == kSubMagic);
    CHECK(m->kind == 1);
    CHECK(m->value == 100 + i);
    live.release(idx);
  }

  // Wait until the child confirms it holds its 3 chunks.
  REQUIRE(wait_for_marker(ready2, 20000));

  Channel::Stats st = admin.stats();
  CHECK(st.published_chunks == 3); // child's 3 held chunks (live already released)
  CHECK(st.free_chunks == 29);
  CHECK(st.active_subscribers == 2);

  // Batch B: 4 messages. Child does not read them (unread in its ring).
  // Live subscriber holds the first 2 and releases the last 2.
  for (uint32_t i = 0; i < 4; ++i) {
    REQUIRE(publish_value(pub, 2, 200 + i, 2));
  }
  std::vector<uint32_t> held_by_live;
  for (uint32_t i = 0; i < 4; ++i) {
    uint32_t idx = kInvalidChunk;
    REQUIRE(dequeue_one(live, &idx, 10000));
    const SubMsg* m = live.payload<SubMsg>(idx);
    REQUIRE(m != 0);
    CHECK(m->kind == 2);
    CHECK(m->value == 200 + i);
    if (i < 2) {
      held_by_live.push_back(idx); // keep borrowed
    } else {
      live.release(idx);
    }
  }

  st = admin.stats();
  // 3 (A, child only) + 4 (B: 2 child+live held, 2 child only) = 7 published.
  CHECK(st.published_chunks == 7);
  CHECK(st.free_chunks == 25);

  // Kill the subscriber hard.
  kill_child_hard(child);
  int code = -1;
  REQUIRE(wait_child_timeout(child, 10000, &code));
  CHECK(child.finished);
  close_child(child);

  // Batch C published after the child died but before reclamation: the dead
  // subscriber's bit is still set (slot not reclaimed yet), so both chunk
  // bits include the dead subscriber. Live subscriber holds both C chunks.
  for (uint32_t i = 0; i < 2; ++i) {
    REQUIRE(publish_value(pub, 3, 300 + i, 2));
  }
  for (uint32_t i = 0; i < 2; ++i) {
    uint32_t idx = kInvalidChunk;
    REQUIRE(dequeue_one(live, &idx, 10000));
    const SubMsg* m = live.payload<SubMsg>(idx);
    REQUIRE(m != 0);
    CHECK(m->kind == 3);
    CHECK(m->value == 300 + i);
    held_by_live.push_back(idx);
  }

  st = admin.stats();
  CHECK(st.published_chunks == 9); // 3 A + 4 B + 2 C
  CHECK(st.free_chunks == 23);

  // ---- Reclaim the dead subscriber ----
  Channel::ReclaimReport rep = admin.reclaim_dead_peers();
  CHECK(rep.dead_subscribers == 1);
  CHECK(rep.dead_publishers == 0);
  CHECK(rep.cleared_reader_bits == 9); // dead bit on every one of the 9 chunks
  CHECK(rep.freed_published_chunks == 5); // 3 A + 2 B where only child held bit

  st = admin.stats();
  CHECK(st.active_subscribers == 1);
  CHECK(st.published_chunks == 4); // 2 B + 2 C still held by live
  CHECK(st.free_chunks == 28);
  CHECK(st.loaned_chunks == 0);

  // Idempotent: second sweep finds nothing.
  Channel::ReclaimReport rep2 = admin.reclaim_dead_peers();
  CHECK(rep2.dead_subscribers == 0);
  CHECK(rep2.cleared_reader_bits == 0);
  CHECK(rep2.freed_published_chunks == 0);

  // Live subscriber releases its borrowed chunks -> everything returns FREE.
  for (size_t i = 0; i < held_by_live.size(); ++i) {
    live.release(held_by_live[i]);
  }
  st = admin.stats();
  CHECK(st.published_chunks == 0);
  CHECK(st.loaned_chunks == 0);
  CHECK(st.free_chunks == 32);

  // Live subscriber continues to work after the crash + reclaim.
  REQUIRE(publish_value(pub, 4, 400, 1));
  uint32_t idx = kInvalidChunk;
  REQUIRE(dequeue_one(live, &idx, 10000));
  CHECK(live.payload<SubMsg>(idx)->value == 400);
  live.release(idx);
  st = admin.stats();
  CHECK(st.free_chunks == 32);

  // A new subscriber can attach to the reclaimed slot space and receive.
  Subscriber fresh;
  REQUIRE(fresh.open(channel, test_options()));
  CHECK(fresh.slot() != live.slot());
  REQUIRE(publish_value(pub, 5, 500, 2));
  uint32_t i1 = kInvalidChunk, i2 = kInvalidChunk;
  REQUIRE(dequeue_one(live, &i1, 10000));
  REQUIRE(dequeue_one(fresh, &i2, 10000));
  CHECK(live.payload<SubMsg>(i1)->value == 500);
  CHECK(fresh.payload<SubMsg>(i2)->value == 500);
  live.release(i1);
  fresh.release(i2);
  fresh.close();
  live.close();
  pub.close();

  st = admin.stats();
  CHECK(st.free_chunks == 32);
  CHECK(st.published_chunks == 0);
  CHECK(st.active_subscribers == 0);
  CHECK(st.active_publishers == 0);

  admin.close();
  remove_marker(ready1);
  remove_marker(ready2);
  Channel::destroy(channel);

  if (g_failures != 0) {
    std::fprintf(stderr, "test_subscriber_crash: %d failure(s)\n", g_failures);
    return 1;
  }
  std::printf("test_subscriber_crash: PASS\n");
  return 0;
}
