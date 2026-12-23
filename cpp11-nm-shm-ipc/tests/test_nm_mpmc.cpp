// Multi-process N:M test:
//   N publisher processes + M subscriber processes on one named channel.
//   Every subscriber must receive every message from every publisher exactly
//   once, in per-publisher order, with intact payload checksums.

#include "shm_ipc/shm_ipc.hpp"
#include "process_util.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"

#include <cstring>
#include <string>
#include <vector>

using namespace shm_ipc;

namespace {

static const uint32_t kNumPubs = 3;
static const uint32_t kNumSubs = 3;
static const uint32_t kMsgsPerPub = 400;
static const uint32_t kTotalMsgs = kNumPubs * kMsgsPerPub;
static const uint32_t kMpmcMagic = 0x4D504D43u; // "MPMC"

ChannelOptions test_options() { return ChannelOptions(256, 256, 2048); }

struct MpmcMsg {
  uint32_t pub_id;
  uint32_t seq;
  uint32_t magic;
  uint32_t value;
  uint64_t checksum;
};

uint64_t msg_checksum(uint32_t pub_id, uint32_t seq, uint32_t value) {
  uint64_t h = 1469598103934665603ull;
  const uint32_t words[4] = {pub_id, seq, kMpmcMagic, value};
  for (int i = 0; i < 4; ++i) {
    for (int b = 0; b < 4; ++b) {
      h ^= (words[i] >> (b * 8)) & 0xFFu;
      h *= 1099511628211ull;
    }
  }
  return h;
}

int run_pub(const std::vector<std::string>& args) {
  // --pub <channel> <pub_id> <count> <expected_subs> <ready_file> <go_file>
  REQUIRE(args.size() >= 7);
  const std::string channel = args[1];
  const uint32_t pub_id = static_cast<uint32_t>(parse_int(args[2]));
  const uint32_t count = static_cast<uint32_t>(parse_int(args[3]));
  const uint32_t expected_subs = static_cast<uint32_t>(parse_int(args[4]));
  const std::string ready_file = args[5];
  const std::string go_file = args[6];

  Publisher pub;
  REQUIRE(pub.open(channel, test_options()));
  write_marker(ready_file);
  REQUIRE(wait_for_marker(go_file, 30000));

  for (uint32_t seq = 0; seq < count; ++seq) {
    uint32_t idx = kInvalidChunk;
    int spins = 0;
    while ((idx = pub.borrow<MpmcMsg>()) == kInvalidChunk) {
      sleep_ms(1);
      if (++spins > 30000) {
        std::fprintf(stderr, "pub %u: pool exhausted for too long\n", pub_id);
        return 3;
      }
    }
    MpmcMsg* m = pub.payload<MpmcMsg>(idx);
    REQUIRE(m != 0);
    m->pub_id = pub_id;
    m->seq = seq;
    m->magic = kMpmcMagic;
    m->value = (pub_id << 16) ^ seq ^ 0xA5A5A5A5u;
    m->checksum = msg_checksum(m->pub_id, m->seq, m->value);
    uint32_t delivered = 0;
    REQUIRE(pub.publish<MpmcMsg>(idx, &delivered));
    REQUIRE(delivered == expected_subs);
  }
  pub.close();
  return g_failures == 0 ? 0 : 1;
}

int run_sub(const std::vector<std::string>& args) {
  // --sub <channel> <sub_id> <total> <num_pubs> <ready_file> <go_file>
  REQUIRE(args.size() >= 7);
  const std::string channel = args[1];
  const uint32_t sub_id = static_cast<uint32_t>(parse_int(args[2]));
  const uint32_t total = static_cast<uint32_t>(parse_int(args[3]));
  const uint32_t num_pubs = static_cast<uint32_t>(parse_int(args[4]));
  const std::string ready_file = args[5];
  const std::string go_file = args[6];

  Subscriber sub;
  REQUIRE(sub.open(channel, test_options()));
  write_marker(ready_file);
  REQUIRE(wait_for_marker(go_file, 30000));

  std::vector<uint32_t> next_seq(num_pubs, 0);
  std::vector<uint32_t> counts(num_pubs, 0);
  uint32_t received_total = 0;
  int idle = 0;
  while (received_total < total) {
    uint32_t idx = kInvalidChunk;
    if (sub.dequeue(&idx)) {
      const MpmcMsg* m = sub.payload<MpmcMsg>(idx);
      REQUIRE(m != 0);
      REQUIRE(sub.payload_size(idx) == sizeof(MpmcMsg));
      REQUIRE(m->magic == kMpmcMagic);
      REQUIRE(m->pub_id < num_pubs);
      REQUIRE(m->seq == next_seq[m->pub_id]);
      REQUIRE(m->checksum == msg_checksum(m->pub_id, m->seq, m->value));
      ++next_seq[m->pub_id];
      ++counts[m->pub_id];
      sub.release(idx);
      ++received_total;
      idle = 0;
    } else {
      sleep_ms(1);
      if (++idle > 20000) {
        std::fprintf(stderr, "sub %u: timeout, received %u/%u\n", sub_id,
                     received_total, total);
        return 3;
      }
    }
  }
  REQUIRE(sub.dropped_count() == 0);
  for (uint32_t p = 0; p < num_pubs; ++p) {
    REQUIRE(counts[p] == kMsgsPerPub);
  }
  uint32_t extra = kInvalidChunk;
  CHECK(!sub.dequeue(&extra));
  sub.close();
  return g_failures == 0 ? 0 : 1;
}

} // namespace

int main(int argc, char** argv) {
  if (argc >= 2 && std::string(argv[1]) == "--pub") {
    std::vector<std::string> args;
    for (int i = 1; i < argc; ++i) args.push_back(argv[i]);
    return run_pub(args);
  }
  if (argc >= 2 && std::string(argv[1]) == "--sub") {
    std::vector<std::string> args;
    for (int i = 1; i < argc; ++i) args.push_back(argv[i]);
    return run_sub(args);
  }

  const std::string exe = current_executable_path(argv[0]);
  const std::string channel = unique_channel("mpmc");
  const std::string go_file = unique_flag_file("mpmc_go");

  // Keep one attachment open in the parent for the whole test. On Windows a
  // named section object disappears as soon as its last handle is closed,
  // whereas POSIX shared memory persists until shm_unlink(). Without this
  // anchor the segment would vanish when the last child exits, and the final
  // stats check would open a brand-new (zeroed) segment instead of the
  // finished channel.
  Channel anchor;
  REQUIRE(anchor.open(channel, test_options()));

  std::vector<std::string> ready_files;
  std::vector<ChildProcess> children;

  for (uint32_t p = 0; p < kNumPubs; ++p) {
    const std::string ready = unique_flag_file("mpmc_pub_ready");
    ready_files.push_back(ready);
    std::vector<std::string> a;
    a.push_back("--pub");
    a.push_back(channel);
    a.push_back(std::to_string(p));
    a.push_back(std::to_string(kMsgsPerPub));
    a.push_back(std::to_string(kNumSubs));
    a.push_back(ready);
    a.push_back(go_file);
    ChildProcess cp = spawn_child(exe, a);
    REQUIRE(cp.valid);
    children.push_back(cp);
  }
  for (uint32_t s = 0; s < kNumSubs; ++s) {
    const std::string ready = unique_flag_file("mpmc_sub_ready");
    ready_files.push_back(ready);
    std::vector<std::string> a;
    a.push_back("--sub");
    a.push_back(channel);
    a.push_back(std::to_string(s));
    a.push_back(std::to_string(kTotalMsgs));
    a.push_back(std::to_string(kNumPubs));
    a.push_back(ready);
    a.push_back(go_file);
    ChildProcess cp = spawn_child(exe, a);
    REQUIRE(cp.valid);
    children.push_back(cp);
  }

  bool all_ready = true;
  for (size_t i = 0; i < ready_files.size(); ++i) {
    if (!wait_for_marker(ready_files[i], 20000)) {
      std::fprintf(stderr, "child %u did not become ready\n",
                   static_cast<unsigned>(i));
      all_ready = false;
    }
  }
  if (!all_ready) {
    for (size_t i = 0; i < children.size(); ++i) {
      kill_child_hard(children[i]);
      wait_child_timeout(children[i], 3000, 0);
      close_child(children[i]);
    }
    Channel::destroy(channel);
    return 1;
  }
  write_marker(go_file);

  bool all_ok = true;
  for (size_t i = 0; i < children.size(); ++i) {
    int code = -1;
    if (!wait_child_timeout(children[i], 90000, &code)) {
      std::fprintf(stderr, "child %u timed out\n", static_cast<unsigned>(i));
      kill_child_hard(children[i]);
      wait_child_timeout(children[i], 3000, &code);
      all_ok = false;
    } else if (code != 0) {
      std::fprintf(stderr, "child %u exited with code %d\n",
                   static_cast<unsigned>(i), code);
      all_ok = false;
    }
    close_child(children[i]);
  }

  // After all children exited cleanly, nothing may be leaked.
  Channel admin;
  REQUIRE(admin.open(channel, test_options()));
  Channel::Stats st = admin.stats();
  CHECK(st.free_chunks == 256);
  CHECK(st.loaned_chunks == 0);
  CHECK(st.published_chunks == 0);
  CHECK(st.active_publishers == 0);
  CHECK(st.active_subscribers == 0);
  CHECK(st.total_published == static_cast<uint64_t>(kTotalMsgs));
  admin.close();
  anchor.close();

  for (size_t i = 0; i < ready_files.size(); ++i) remove_marker(ready_files[i]);
  remove_marker(go_file);
  Channel::destroy(channel);

  if (!all_ok || g_failures != 0) {
    std::fprintf(stderr, "test_nm_mpmc: FAILED (%d check failures)\n",
                 g_failures);
    return 1;
  }
  std::printf("test_nm_mpmc: PASS (%u pubs x %u subs x %u msgs each = %u msgs/sub)\n",
              kNumPubs, kNumSubs, kMsgsPerPub, kTotalMsgs);
  return 0;
}
