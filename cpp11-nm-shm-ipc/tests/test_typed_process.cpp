#include "shm_ipc/ipc.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"
#include <vector>

namespace ipc = shm_ipc::typed;
struct Msg { uint64_t seq; uint64_t checksum; };

int main(int argc, char** argv) {
  if (argc == 4) {
    ipc::Publisher<Msg> pub;
    REQUIRE(pub.open(argv[1]));
    if (std::string(argv[2]) == "crash") {
      auto loan = pub.loan();
      REQUIRE(loan);
      loan->seq = 42;
      write_marker(argv[3]);
      for (;;) sleep_ms(100);
    }
    for (uint64_t i = 0; i < 100; ++i) {
      auto loan = pub.loan();
      REQUIRE(loan);
      loan->seq = i;
      loan->checksum = i ^ 0x12345678u;
      REQUIRE(loan.publish().delivered == 1);
    }
    return 0;
  }

  const std::string name = unique_channel("typed_process");
  const std::string marker = unique_flag_file("typed_crash");
  const std::string exe = current_executable_path(argv[0]);
  ipc::Subscriber<Msg> sub;
  REQUIRE(sub.open(name));
  shm_ipc::Channel admin;
  REQUIRE(admin.open(name));
  std::vector<std::string> args;
  args.push_back(name);
  args.push_back("publish");
  args.push_back(marker);
  ChildProcess child = spawn_child(exe, args);
  REQUIRE(child.valid);
  int exit_code = -1;
  REQUIRE(wait_child_timeout(child, 20000, &exit_code));
  close_child(child);
  REQUIRE(exit_code == 0);
  for (uint64_t i = 0; i < 100; ++i) {
    auto sample = sub.take();
    REQUIRE(sample);
    CHECK(sample->seq == i);
    CHECK(sample->checksum == (i ^ 0x12345678u));
  }
  CHECK(!sub.take());
  CHECK(admin.stats().free_chunks == 512);

  args[1] = "crash";
  child = spawn_child(exe, args);
  REQUIRE(child.valid);
  REQUIRE(wait_for_marker(marker, 20000));
  CHECK(admin.stats().loaned_chunks == 1);
  kill_child_hard(child);
  REQUIRE(wait_child_timeout(child, 10000, &exit_code));
  close_child(child);
  const auto report = admin.reclaim_dead_peers();
  CHECK(report.dead_publishers == 1);
  CHECK(report.reclaimed_loaned_chunks == 1);
  CHECK(admin.stats().free_chunks == 512);
  remove_marker(marker);
  sub.close();
  admin.close();
  shm_ipc::Channel::destroy(name);
  std::printf("test_typed_process: %s\n", g_failures ? "FAIL" : "PASS");
  return g_failures ? 1 : 0;
}
