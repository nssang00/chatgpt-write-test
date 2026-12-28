// Crash at an exact instruction boundary in the instrumented IPC library.
// The parent always kills the paused child from outside the process, so
// destructors and normal close paths cannot hide resource-recovery defects.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"

#include <cstdio>
#include <string>
#include <vector>

namespace ipc = shm_ipc::typed;
using shm_ipc::Channel;
struct Msg { uint64_t seq; uint64_t check; };

namespace {
std::string stop_point, reached_file;
const uint32_t depth = 4;
#ifdef NMIPC_SEGMENTED
const uint32_t pool_size = depth * 2 * shm_ipc::kMaxPublishers;
#else
const uint32_t pool_size = depth * 2;
#endif

Msg message(uint64_t seq) {
  Msg m = {seq, seq ^ 0x789abcdeULL};
  return m;
}
bool same(const Msg& m, uint64_t seq) {
  return m.seq == seq && m.check == message(seq).check;
}

struct Child {
  ChildProcess process;
  std::string marker, ready, go;
  explicit Child(const std::string& exe, const std::string& name,
                 const std::string& point)
      : marker(unique_flag_file("fault_hit")), ready(unique_flag_file("fault_ready")),
        go(unique_flag_file("fault_go")) {
    remove_marker(marker);
    remove_marker(ready);
    remove_marker(go);
    process = spawn_child(exe, {"--child", name, point, marker, ready, go});
  }
  ~Child() {
    if (process.valid && !process.finished) {
      kill_child_hard(process);
      wait_child_timeout(process, 5000, 0);
    }
    close_child(process);
    remove_marker(marker);
    remove_marker(ready);
    remove_marker(go);
  }
  bool kill_at_point() {
    if (!process.valid || !wait_for_marker(marker, 10000)) {
      std::fprintf(stderr, "ERROR: child never reached requested fault point\n");
      return false;
    }
    kill_child_hard(process);
    int code = 0;
    if (!wait_child_timeout(process, 5000, &code) || code == 0) {
      std::fprintf(stderr, "ERROR: child was not terminated abnormally\n");
      return false;
    }
    return true;
  }
};

// RAII cleanup after every test, even when assertion fails.
struct Cleanup {
  std::string name;
  explicit Cleanup(const std::string& n) : name(n) {}
  ~Cleanup() { Channel::destroy(name); }
};

int child_main(const std::string& name, const std::string& point,
               const std::string& marker, const std::string& ready,
               const std::string& go) {
  stop_point = point;
  reached_file = marker;
  if (point == "init_before_ready" || point == "init_object_created" || point == "init_data_handle_created") {
    Channel admin;
    REQUIRE(admin.open(name, shm_ipc::ChannelOptions(pool_size, sizeof(Msg), depth)));
  } else if (point == "repair_publish_rebuilt" || point == "reclaim_reader_cleared") {
    Channel admin;
    REQUIRE(admin.open(name));
    admin.reclaim_dead_peers();
  } else if (point.compare(0, 4, "pub_") == 0) {
    ipc::Publisher<Msg> pub;
    REQUIRE(pub.open(name, depth));
    REQUIRE(pub.publish(message(1)).accepted);
  } else {
    ipc::Subscriber<Msg> sub;
    REQUIRE(sub.open(name, depth));
    write_marker(ready);
    REQUIRE(wait_for_marker(go, 10000));
    if (point == "sub_close_unadvertised") {
      sub.close();
    } else {
      auto sample = sub.take();
      REQUIRE(sample);
      REQUIRE(same(*sample, 1));
      sample.reset();
    }
  }
  std::fprintf(stderr, "ERROR: expected fault point was skipped\n");
  return 2;
}

bool receive_exact(ipc::Subscriber<Msg>& sub, uint64_t seq, const char* who) {
  Msg out = {0, 0};
  if (!sub.receive(out) || !same(out, seq)) {
    std::fprintf(stderr, "FAIL: %s did not receive intact message %llu\n",
                 who, static_cast<unsigned long long>(seq));
    return false;
  }
  return true;
}

void verify_pool(Channel& admin) {
  const Channel::Stats st = admin.stats();
  std::printf("pool: free=%u loaned=%u published=%u (expected %u/0/0)\n",
              st.free_chunks, st.loaned_chunks, st.published_chunks, pool_size);
  CHECK(st.free_chunks == pool_size);
  CHECK(st.loaned_chunks == 0);
  CHECK(st.published_chunks == 0);
}

// Already-open endpoints must remain usable; restarting a channel to hide a
// stuck queue is not accepted. Incomplete in-flight messages may be lost.
int run_case(const std::string& exe, const std::string& point) {
  const std::string name = unique_channel("fault_" + point);
  Cleanup cleanup(name);

  if (point == "init_before_ready" || point == "init_object_created" || point == "init_data_handle_created") {
    Child child(exe, name, point);
    REQUIRE(child.kill_at_point());
  }

  Channel admin;
  REQUIRE(admin.open(name, shm_ipc::ChannelOptions(pool_size, sizeof(Msg), depth)));
  ipc::Subscriber<Msg> first, second;
  ipc::Publisher<Msg> survivor;
#ifdef NMIPC_CAPACITY_OPTIONS
  if (point == "logical_fifo_crash") {
    const ipc::TopicOptions options(pool_size / shm_ipc::kMaxPublishers, depth);
    REQUIRE(first.open(name, options, 3));
    REQUIRE(second.open(name, options, 2));
    REQUIRE(survivor.open(name, options));
    REQUIRE(survivor.publish(message(10)).delivered == 2);
    REQUIRE(survivor.publish(message(11)).delivered == 2);
    Child child(exe, name, "pub_ring_reserved");
    REQUIRE(child.kill_at_point());
    REQUIRE(admin.reclaim_dead_peers().dead_publishers == 1);
    REQUIRE(survivor.publish(message(12)).delivered == 1);
    REQUIRE(survivor.publish(message(13)).delivered == 0);
    REQUIRE(receive_exact(first, 10, "first"));
    REQUIRE(receive_exact(first, 11, "first"));
    REQUIRE(receive_exact(first, 12, "first"));
    REQUIRE(!first.take());
    REQUIRE(receive_exact(second, 10, "second"));
    REQUIRE(receive_exact(second, 11, "second"));
    REQUIRE(!second.take());
    verify_pool(admin);
    return g_failures ? 1 : 0;
  }
#endif
  REQUIRE(first.open(name, depth));
  REQUIRE(second.open(name, depth));
  REQUIRE(survivor.open(name, depth));

#ifdef NMIPC_LAZY_SEGMENTS
  if (point == "repeated_data_create_crash") {
    // Overrun the 64-slot cycle so incomplete objects must be unlinked and
    // recreated by a new owner, not merely abandoned in untouched slots.
    for (int i = 0; i < 66; ++i) {
      #if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
      Child child(exe, name, "pub_data_mapped");
#else
      Child child(exe, name, "pub_data_object_created");
#endif
      REQUIRE(child.kill_at_point());
      REQUIRE(admin.reclaim_dead_peers().dead_publishers == 1);
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
      REQUIRE(admin.stats().data_segments == 64);
#else
      REQUIRE(admin.stats().data_segments == 1);
#endif
      REQUIRE(survivor.publish(message(100+i)).delivered == 2);
      REQUIRE(receive_exact(first,100+i,"first"));
      REQUIRE(receive_exact(second,100+i,"second"));
    }
    ipc::Publisher<Msg> replacement;
    REQUIRE(replacement.open(name, depth));
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
    REQUIRE(admin.stats().data_segments == 64);
#else
    REQUIRE(admin.stats().data_segments == 2);
#endif
    REQUIRE(replacement.publish(message(200)).delivered == 2);
    REQUIRE(receive_exact(first,200,"first"));
    REQUIRE(receive_exact(second,200,"second"));
    verify_pool(admin);
    return g_failures ? 1 : 0;
  }
#endif
#ifdef NMIPC_RESERVE_SEGMENTS
  if (point == "repeated_commit_crash") {
    for (int i = 0; i < 66; ++i) {
      Child child(exe, name, "pub_after_commit");
      REQUIRE(child.kill_at_point());
      REQUIRE(admin.reclaim_dead_peers().dead_publishers == 1);
      REQUIRE(survivor.publish(message(100+i)).delivered == 2);
      REQUIRE(receive_exact(first,100+i,"first"));
      REQUIRE(receive_exact(second,100+i,"second"));
    }
    ipc::Publisher<Msg> replacement;
    REQUIRE(replacement.open(name, depth));
    REQUIRE(replacement.publish(message(200)).delivered == 2);
    REQUIRE(receive_exact(first,200,"first"));
    REQUIRE(receive_exact(second,200,"second"));
    verify_pool(admin);
    return g_failures ? 1 : 0;
  }
#endif
  if (point == "repeated_restart") {
    // More than 64 crashes forces publisher slot/epoch recycling.
    for (int i = 0; i < 66; ++i) {
      Child child(exe, name, "pub_mask_set");
      REQUIRE(child.kill_at_point());
      const auto report = admin.reclaim_dead_peers();
      REQUIRE(report.dead_publishers == 1);
      REQUIRE(report.reclaimed_loaned_chunks == 1);
      REQUIRE(survivor.publish(message(100 + i)).delivered == 2);
      REQUIRE(receive_exact(first, 100 + i, "first"));
      REQUIRE(receive_exact(second, 100 + i, "second"));
      REQUIRE(admin.stats().free_chunks == pool_size);
    }
    verify_pool(admin);
    return g_failures ? 1 : 0;
  }

  if (point == "repeated_sub_restart") {
    // More than 64 crashes forces subscriber slot/epoch recycling.
    for (int i = 0; i < 66; ++i) {
      Child child(exe, name, "sub_dequeue_reserved");
      REQUIRE(wait_for_marker(child.ready, 10000));
      REQUIRE(survivor.publish(message(1)).delivered == 3);
      REQUIRE(receive_exact(first, 1, "first"));
      REQUIRE(receive_exact(second, 1, "second"));
      write_marker(child.go);
      REQUIRE(child.kill_at_point());
      auto report = admin.reclaim_dead_peers();
      REQUIRE(report.dead_subscribers == 1);
      REQUIRE(admin.stats().free_chunks == pool_size);
      REQUIRE(survivor.publish(message(100 + i)).delivered == 2);
      REQUIRE(receive_exact(first, 100 + i, "first"));
      REQUIRE(receive_exact(second, 100 + i, "second"));
      REQUIRE(admin.stats().free_chunks == pool_size);
    }
    verify_pool(admin);
    return g_failures ? 1 : 0;
  }
  if (point == "repeated_publish_crash_exhaustion") {
    // Check that multiple interrupted fanouts cannot permanently consume the
    // pool. Continue through every crash even after detecting a leak.
    for (uint32_t i = 0; i < depth * 2; ++i) {
      Child child(exe, name, "pub_marked_published");
      REQUIRE(child.kill_at_point());
      const auto report = admin.reclaim_dead_peers();
      REQUIRE(report.dead_publishers == 1);
      std::printf("after crash %u: free=%u/%u\n", i + 1,
                  admin.stats().free_chunks, pool_size);
    }
    const auto sent = survivor.publish(message(2));
    CHECK(sent.accepted && sent.delivered == 2);
    if (sent.accepted) {
      CHECK(receive_exact(first, 2, "first"));
      CHECK(receive_exact(second, 2, "second"));
    }
    verify_pool(admin);
    return g_failures ? 1 : 0;
  }

  if (point == "recovery_crash") {
    // Existing committed entries must not be lost when repair itself dies.
    REQUIRE(survivor.publish(message(0)).delivered == 2);
    {
      Child child(exe, name, "pub_first_enqueued");
      REQUIRE(child.kill_at_point());
    }
    {
      Child reclaimer(exe, name, "repair_publish_rebuilt");
      REQUIRE(reclaimer.kill_at_point());
    }
    REQUIRE(admin.reclaim_dead_peers().dead_publishers == 1);
    REQUIRE(receive_exact(first, 0, "first earlier"));
    REQUIRE(receive_exact(first, 1, "first committed"));
    REQUIRE(receive_exact(second, 0, "second earlier"));
    REQUIRE(survivor.publish(message(2)).delivered == 2);
    REQUIRE(receive_exact(first, 2, "first survivor"));
    REQUIRE(receive_exact(second, 2, "second survivor"));
    verify_pool(admin);
    return g_failures ? 1 : 0;
  }
  if (point == "reclaim_crash") {
    {
      Child child(exe, name, "sub_dequeue_reserved");
      REQUIRE(wait_for_marker(child.ready, 10000));
      REQUIRE(survivor.publish(message(1)).delivered == 3);
      REQUIRE(receive_exact(first, 1, "first"));
      REQUIRE(receive_exact(second, 1, "second"));
      write_marker(child.go);
      REQUIRE(child.kill_at_point());
    }
    {
      Child reclaimer(exe, name, "reclaim_reader_cleared");
      REQUIRE(reclaimer.kill_at_point());
    }
    REQUIRE(admin.reclaim_dead_peers().dead_subscribers == 1);
    REQUIRE(survivor.publish(message(2)).delivered == 2);
    REQUIRE(receive_exact(first, 2, "first survivor"));
    REQUIRE(receive_exact(second, 2, "second survivor"));
    verify_pool(admin);
    return g_failures ? 1 : 0;
  }
  if (point == "automatic_repair" || point == "automatic_pool_reclaim") {
    if (point == "automatic_repair") {
      Child child(exe, name, "pub_ring_reserved");
      REQUIRE(child.kill_at_point());
    } else {
      // No explicit reclaim: saturate the pool with dead LOANED chunks.
      for (uint32_t i = 0; i < pool_size; ++i) {
        Child child(exe, name, "pub_mask_set");
        REQUIRE(child.kill_at_point());
      }
      REQUIRE(admin.stats().free_chunks == 0);
    }
    REQUIRE(survivor.publish(message(2)).delivered == 2);
    REQUIRE(receive_exact(first, 2, "first survivor"));
    REQUIRE(receive_exact(second, 2, "second survivor"));
    verify_pool(admin);
    if (point == "automatic_pool_reclaim")
      CHECK(admin.stats().active_publishers == 1);
    return g_failures ? 1 : 0;
  }

  if (point != "init_before_ready" && point != "init_object_created" && point != "init_data_handle_created") {
    Child child(exe, name, point);
    const bool subscriber = point.compare(0, 4, "sub_") == 0;
    if (subscriber && point != "sub_slot_claimed") {
      REQUIRE(wait_for_marker(child.ready, 10000));
      REQUIRE(survivor.publish(message(1)).delivered == 3);
      // Remove the survivor's references before the victim releases its bit.
      REQUIRE(receive_exact(first, 1, "first"));
      REQUIRE(receive_exact(second, 1, "second"));
      write_marker(child.go);
    }
#ifdef NMIPC_LAZY_SEGMENTS
    // These faults pause outside MetadataGuard, proving a slow first map
    // or data creation does not block an unrelated live sender.
    if (point == "pub_data_object_created" || point == "pub_data_mapped" ||
        point == "sub_data_mapping" || point == "pub_before_commit" ||
        point == "pub_after_commit" || point == "pub_commit_advertised") {
      REQUIRE(wait_for_marker(child.marker, 10000));
      REQUIRE(survivor.publish(message(77)).delivered == (subscriber ? 3u : 2u));
      REQUIRE(receive_exact(first, 77, "first while mapping paused"));
      REQUIRE(receive_exact(second, 77, "second while mapping paused"));
    }
#endif
    REQUIRE(child.kill_at_point());
    auto report = admin.reclaim_dead_peers();
    std::printf("reclaim: pub=%u sub=%u loan=%u freed=%u bits=%u\n",
                report.dead_publishers, report.dead_subscribers,
                report.reclaimed_loaned_chunks, report.freed_published_chunks,
                report.cleared_reader_bits);
    CHECK(subscriber ? report.dead_subscribers == 1 : report.dead_publishers == 1);
    // Messages completely committed to a live receiver must survive.
    if (point == "pub_first_enqueued" || point == "pub_fanout_complete")
      CHECK(receive_exact(first, 1, "first committed"));
    if (point == "pub_fanout_complete")
      CHECK(receive_exact(second, 1, "second committed"));
  }

  // Recovery must not require closing either surviving subscriber.
  ipc::Publisher<Msg> restarted_pub;
  ipc::Subscriber<Msg> restarted_sub;
  REQUIRE(restarted_pub.open(name, depth));
  REQUIRE(restarted_sub.open(name, depth));
  const auto sent = restarted_pub.publish(message(2));
  CHECK(sent.accepted && sent.delivered == 3);
  CHECK(receive_exact(first, 2, "first survivor"));
  CHECK(receive_exact(second, 2, "second survivor"));
  CHECK(receive_exact(restarted_sub, 2, "new subscriber"));
  // No orphaned references or outstanding chunks before closing endpoints.
  verify_pool(admin);
  // A crash between descriptor and quota updates must not permanently
  // reduce/increase the capacity of an existing sender.
  std::vector<ipc::Loan<Msg>> quota_loans;
  const unsigned limit = admin.effective_options().publisher_chunk_limit;
  for (unsigned i = 0; i < limit; ++i) {
    quota_loans.push_back(survivor.loan());
    REQUIRE(quota_loans.back());
  }
  CHECK(!survivor.loan());
  quota_loans.clear();
  verify_pool(admin);
  const auto repeated = admin.reclaim_dead_peers();
  CHECK(repeated.dead_publishers == 0 && repeated.dead_subscribers == 0);
  return g_failures ? 1 : 0;
}
} // namespace

void nmipc_test_fault(const char* point) {
  if (stop_point != point) return;
  write_marker(reached_file);
  for (;;) sleep_ms(100);
}

int main(int argc, char** argv) {
  if (argc == 7 && std::string(argv[1]) == "--child")
    return child_main(argv[2], argv[3], argv[4], argv[5], argv[6]);
  if (argc != 2) return 2;
  std::printf("Fault injection: %s\n", argv[1]);
  std::fflush(stdout);
  const int result = run_case(current_executable_path(argv[0]), argv[1]);
  std::printf("Fault injection %s: %s\n", argv[1], result ? "FAIL" : "PASS");
  return result;
}
