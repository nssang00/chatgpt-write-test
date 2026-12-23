// Concurrent initialization / attachment test:
//   N processes race to create-or-attach the same named channel at once
//   (atomic CAS init_state + magic/version validation + OS init lock).
//   All of them must end up attached to the SAME segment: after a go signal
//   each worker publishes one uniquely tagged message which a subscriber in
//   the parent must receive from every worker.

#include "shm_ipc/shm_ipc.hpp"
#include "process_util.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"

#include <string>
#include <vector>

using namespace shm_ipc;

namespace {

static const uint32_t kWorkers = 8;

ChannelOptions test_options() { return ChannelOptions(64, 256, 128); }

struct InitMsg {
  uint32_t worker;
  uint32_t value;
};

int run_worker(const std::vector<std::string>& args) {
  // --init-worker <channel> <worker_id> <ready_file> <go_file>
  REQUIRE(args.size() >= 5);
  const std::string channel = args[1];
  const uint32_t worker = static_cast<uint32_t>(parse_int(args[2]));
  const std::string ready_file = args[3];
  const std::string go_file = args[4];

  Publisher pub;
  REQUIRE(pub.open(channel, test_options()));
  write_marker(ready_file);
  REQUIRE(wait_for_marker(go_file, 30000));

  uint32_t idx = pub.borrow<InitMsg>();
  REQUIRE(idx != kInvalidChunk);
  InitMsg* m = pub.payload<InitMsg>(idx);
  REQUIRE(m != 0);
  m->worker = worker;
  m->value = 1000 + worker;
  uint32_t delivered = 0;
  REQUIRE(pub.publish<InitMsg>(idx, &delivered));
  REQUIRE(delivered == 1);
  pub.close();
  return g_failures == 0 ? 0 : 1;
}

} // namespace

int main(int argc, char** argv) {
  if (argc >= 2 && std::string(argv[1]) == "--init-worker") {
    std::vector<std::string> args;
    for (int i = 1; i < argc; ++i) args.push_back(argv[i]);
    return run_worker(args);
  }

  const std::string exe = current_executable_path(argv[0]);
  const std::string channel = unique_channel("initrace");
  const std::string go_file = unique_flag_file("initrace_go");

  std::vector<std::string> ready_files;
  std::vector<ChildProcess> children;

  // Spawn all workers at once; nobody has created the channel yet, so they
  // all race through segment creation / attachment concurrently.
  for (uint32_t w = 0; w < kWorkers; ++w) {
    const std::string ready = unique_flag_file("initrace_ready");
    ready_files.push_back(ready);
    std::vector<std::string> a;
    a.push_back("--init-worker");
    a.push_back(channel);
    a.push_back(std::to_string(w));
    a.push_back(ready);
    a.push_back(go_file);
    ChildProcess cp = spawn_child(exe, a);
    REQUIRE(cp.valid);
    children.push_back(cp);
  }

  bool all_ready = true;
  for (size_t i = 0; i < ready_files.size(); ++i) {
    if (!wait_for_marker(ready_files[i], 20000)) {
      std::fprintf(stderr, "init worker %u not ready\n",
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

  // All 8 workers attached to the same single segment; attach a subscriber
  // before signalling go so every publish has exactly one recipient.
  Subscriber sub;
  REQUIRE(sub.open(channel, test_options()));
  Channel admin;
  REQUIRE(admin.open(channel, test_options()));
  Channel::Stats st = admin.stats();
  CHECK(st.active_publishers == kWorkers);
  CHECK(st.active_subscribers == 1);
  CHECK(st.free_chunks == 64);

  write_marker(go_file);

  std::vector<uint32_t> seen(kWorkers, 0);
  for (uint32_t i = 0; i < kWorkers; ++i) {
    uint32_t idx = kInvalidChunk;
    int waited = 0;
    while (!sub.dequeue(&idx)) {
      sleep_ms(1);
      if (++waited > 15000) {
        std::fprintf(stderr, "parent timed out waiting for worker messages\n");
        break;
      }
    }
    if (idx == kInvalidChunk) continue;
    const InitMsg* m = sub.payload<InitMsg>(idx);
    REQUIRE(m != 0);
    CHECK(m->worker < kWorkers);
    if (m->worker < kWorkers) {
      CHECK(m->value == 1000 + m->worker);
      ++seen[m->worker];
    }
    sub.release(idx);
  }
  for (uint32_t w = 0; w < kWorkers; ++w) {
    CHECK(seen[w] == 1);
  }

  for (size_t i = 0; i < children.size(); ++i) {
    int code = -1;
    bool done = wait_child_timeout(children[i], 20000, &code);
    CHECK(done);
    CHECK(code == 0);
    if (!done) kill_child_hard(children[i]);
    close_child(children[i]);
  }

  st = admin.stats();
  CHECK(st.active_publishers == 0);
  CHECK(st.free_chunks == 64);
  CHECK(st.published_chunks == 0);
  CHECK(st.total_published == kWorkers);

  sub.close();
  admin.close();
  for (size_t i = 0; i < ready_files.size(); ++i) remove_marker(ready_files[i]);
  remove_marker(go_file);
  Channel::destroy(channel);

  if (g_failures != 0) {
    std::fprintf(stderr, "test_concurrent_init: %d failure(s)\n", g_failures);
    return 1;
  }
  std::printf("test_concurrent_init: PASS (%u racing processes)\n", kWorkers);
  return 0;
}
