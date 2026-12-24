// Executable application workflows with independent processes and bounded waits.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <chrono>
#include <thread>

namespace ipc = shm_ipc::typed;
using Clock = std::chrono::steady_clock;
template<class F> bool until(F f) {
  const auto deadline = Clock::now() + std::chrono::seconds(10);
  do {
    if (f()) return true;
    std::this_thread::yield();
  } while (Clock::now() < deadline);
  return false;
}
struct Child {
  ChildProcess p;
  Child(const std::string& exe, const std::vector<std::string>& args)
      : p(spawn_child(exe, args)) {}
  ~Child() {
    if (p.valid && !p.finished) {
      kill_child_hard(p);
      wait_child_timeout(p, 5000, 0);
    }
    close_child(p);
  }
  bool finish(bool killed = false) {
    if (killed) kill_child_hard(p);
    int code = -1;
    return wait_child_timeout(p, 10000, &code) && (killed ? code != 0 : code == 0);
  }
};
struct Cleanup {
  std::string name;
  explicit Cleanup(const std::string& n) : name(n) {}
  ~Cleanup() { shm_ipc::Channel::destroy(name); }
};
struct Marker {
  std::string path;
  Marker() : path(unique_flag_file("app")) { remove_marker(path); }
  ~Marker() { remove_marker(path); }
};
struct Reading { uint64_t seq; uint64_t value; };
struct Request { uint64_t id; uint64_t argument; };
struct Response { uint64_t id; uint64_t result; };
struct Frame { uint32_t seq; uint32_t pixels[16383]; };
uint32_t pixel(uint32_t seq, uint32_t i) { return (seq * 7919u) ^ (i * 2654435761u); }
bool valid(const Frame& f, uint32_t seq) {
  if (f.seq != seq) return false;
  for (uint32_t i = 0; i < 16383; ++i) if (f.pixels[i] != pixel(seq, i)) return false;
  return true;
}
bool send_frame(ipc::Publisher<Frame>& pub, uint32_t seq, uint32_t readers) {
  auto l = pub.loan();
  if (!l) return false;
  l->seq = seq;
  for (uint32_t i = 0; i < 16383; ++i) l->pixels[i] = pixel(seq, i);
  return l.publish().delivered == readers;
}
int worker(const std::string& role, const std::string& name, const std::string& marker) {
  if (role == "slow") {
    ipc::Subscriber<Reading> slow;
    REQUIRE(slow.open(name, 8));
    write_marker(marker);
    for (;;) sleep_ms(100);
  }
  if (role == "service") {
    ipc::Subscriber<Request> requests;
    ipc::Publisher<Response> responses;
    REQUIRE(requests.open(name + "_req", 8));
    REQUIRE(responses.open(name + "_res", 8));
    write_marker(marker);
    for (uint64_t count = 0; count < 100; ++count) {
      Request r;
      REQUIRE(until([&] { return requests.receive(r); }));
      Response response = {r.id, r.argument * 3u + 1u};
      REQUIRE(responses.publish(response).delivered == 1);
    }
    return 0;
  }
  if (role == "service_crash") {
    ipc::Subscriber<Request> requests;
    ipc::Publisher<Response> responses;
    REQUIRE(requests.open(name + "_req", 8));
    REQUIRE(responses.open(name + "_res", 8));
    write_marker(marker);
    ipc::Sample<Request> r;
    REQUIRE(until([&] { r = requests.take(); return bool(r); }));
    write_marker(marker + ".taken");
    for (;;) sleep_ms(100);
  }
  if (role == "frame_crash") {
    ipc::Subscriber<Frame> sub;
    REQUIRE(sub.open(name, 4));
    write_marker(marker);
    ipc::Sample<Frame> frame;
    REQUIRE(until([&] { frame = sub.take(); return bool(frame); }));
    REQUIRE(valid(*frame, 0));
    write_marker(marker + ".taken");
    for (;;) sleep_ms(100);
  }
  return 1;
}
int telemetry(const std::string& exe) {
  const std::string name = unique_channel("telemetry");
  Cleanup cleanup(name);
  ipc::Publisher<Reading> pub;
  ipc::Subscriber<Reading> fast;
  REQUIRE(pub.open(name, 8) && fast.open(name, 8));
  Marker marker;
  Child slow(exe, {"slow", name, marker.path});
  REQUIRE(slow.p.valid && wait_for_marker(marker.path, 10000));
  for (uint64_t i = 0; i < 100; ++i) {
    Reading r = {i, i * 17u};
    const auto sent = pub.publish(r);
    REQUIRE(sent && sent.delivered == (i < 8 ? 2u : 1u));
    Reading received;
    REQUIRE(fast.receive(received));
    CHECK(received.seq == i && received.value == i * 17u);
  }
  REQUIRE(slow.finish(true));
  shm_ipc::Channel admin;
  REQUIRE(admin.open(name));
  CHECK(admin.reclaim_dead_peers().dead_subscribers == 1);
  CHECK(admin.stats().free_chunks == 16);
  ipc::Subscriber<Reading> restarted;
  REQUIRE(restarted.open(name, 8));
  REQUIRE(!restarted.take());
  Reading next = {100, 1700};
  REQUIRE(pub.publish(next).delivered == 2);
  REQUIRE(fast.receive(next) && next.seq == 100);
  REQUIRE(restarted.receive(next) && next.seq == 100);
  CHECK(admin.stats().free_chunks == 16);
  return g_failures ? 1 : 0;
}
int service(const std::string& exe) {
  const std::string name = unique_channel("service");
  Cleanup req(name + "_req"), res(name + "_res");
  ipc::Publisher<Request> client;
  ipc::Subscriber<Response> replies;
  REQUIRE(client.open(req.name, 8) && replies.open(res.name, 8));
  Marker marker;
  const std::string taken = marker.path + ".taken";
  remove_marker(taken);
  {
    Child crash(exe, {"service_crash", name, marker.path});
    REQUIRE(crash.p.valid && wait_for_marker(marker.path, 10000));
    Request r = {1, 42};
    REQUIRE(client.publish(r).delivered == 1);
    REQUIRE(wait_for_marker(taken, 10000));
    REQUIRE(crash.finish(true));
  }
  remove_marker(taken);
  remove_marker(marker.path);
  REQUIRE(!replies.take());
  shm_ipc::Channel admin;
  REQUIRE(admin.open(req.name));
  CHECK(admin.reclaim_dead_peers().dead_subscribers == 1);
  CHECK(admin.stats().free_chunks == 16);
  shm_ipc::Channel response_admin;
  REQUIRE(response_admin.open(res.name));
  CHECK(response_admin.reclaim_dead_peers().dead_publishers == 1);
  Child restarted(exe, {"service", name, marker.path});
  REQUIRE(restarted.p.valid && wait_for_marker(marker.path, 10000));
  for (uint64_t i = 1; i <= 100; ++i) {
    Request r = {i, i == 1 ? 42u : i};
    REQUIRE(client.publish(r).delivered == 1);
    Response response;
    REQUIRE(until([&] { return replies.receive(response); }));
    CHECK(response.id == r.id && response.result == r.argument * 3u + 1u);
  }
  REQUIRE(restarted.finish());
  CHECK(admin.stats().free_chunks == 16);
  CHECK(response_admin.stats().free_chunks == 16);
  return g_failures ? 1 : 0;
}
int frames(const std::string& exe) {
  const std::string name = unique_channel("frames");
  Cleanup cleanup(name);
  ipc::Publisher<Frame> pub;
  ipc::Subscriber<Frame> reader;
  REQUIRE(pub.open(name, 4) && reader.open(name, 4));
  Marker marker;
  const std::string taken = marker.path + ".taken";
  remove_marker(taken);
  Child crash(exe, {"frame_crash", name, marker.path});
  REQUIRE(crash.p.valid && wait_for_marker(marker.path, 10000));
  REQUIRE(send_frame(pub, 0, 2));
  auto pinned = reader.take();
  REQUIRE(pinned && valid(*pinned, 0));
  REQUIRE(wait_for_marker(taken, 10000));
  REQUIRE(crash.finish(true));
  remove_marker(taken);
  shm_ipc::Channel admin;
  REQUIRE(admin.open(name));
  CHECK(admin.reclaim_dead_peers().dead_subscribers == 1);
  CHECK(admin.stats().free_chunks == 7);
  for (uint32_t i = 1; i <= 200; ++i) {
    REQUIRE(send_frame(pub, i, 1));
    auto f = reader.take();
    REQUIRE(f && valid(*f, i));
    REQUIRE(valid(*pinned, 0));
  }
  pinned.reset();
  CHECK(admin.stats().free_chunks == 8);
  return g_failures ? 1 : 0;
}
int main(int argc, char** argv) {
  if (argc == 4) return worker(argv[1], argv[2], argv[3]);
  if (argc != 2) return 1;
  const std::string exe = current_executable_path(argv[0]);
  const std::string which = argv[1];
  int result = 1;
  if (which == "telemetry") result = telemetry(exe);
  if (which == "service") result = service(exe);
  if (which == "frames") result = frames(exe);
  std::printf("application %s: %s\n", which.c_str(), result ? "FAIL" : "PASS");
  return result;
}
