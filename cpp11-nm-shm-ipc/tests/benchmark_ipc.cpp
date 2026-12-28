// Informational benchmark, no timing assertions on shared CI machines.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include <chrono>
#include <cstdio>
#include <algorithm>
#include <thread>
#include <vector>

namespace ipc = shm_ipc::typed;
template<unsigned N> struct Message { uint64_t sequence; unsigned char payload[N - 8]; };
template<unsigned N> bool bench(unsigned count) {
  const auto name = unique_channel("bench");
  ipc::Publisher<Message<N>> pub;
  ipc::Subscriber<Message<N>> sub;
  if (!pub.open(name, 32) || !sub.open(name, 32)) return false;
  double rates[3];
  for (unsigned r = 0; r < 3; ++r) {
    const auto start = std::chrono::steady_clock::now();
    for (unsigned i = 0; i < count; ++i) {
      auto l = pub.loan();
      if (!l) return false;
      l->sequence = i;
      l->payload[0] = static_cast<unsigned char>(i);
      l->payload[N - 9] = static_cast<unsigned char>(i);
      if (l.publish().delivered != 1) return false;
      auto s = sub.take();
      if (!s || s->sequence != i || s->payload[0] != static_cast<unsigned char>(i)
          || s->payload[N - 9] != static_cast<unsigned char>(i)) return false;
    }
    const double seconds = std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count();
    rates[r] = count / seconds;
  }
  std::sort(rates, rates + 3);
  std::printf("payload=%u bytes, median=%.0f msg/s, %.3f us/message (same-process, zero-copy, 3 runs)\n",
              N, rates[1], 1000000.0 / rates[1]);
  pub.close(); sub.close();
  shm_ipc::Channel::destroy(name);
  return true;
}
template<class F> bool wait_until(F f) {
  const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(10);
  do {
    if (f()) return true;
    std::this_thread::yield();
  } while (std::chrono::steady_clock::now() < deadline);
  return false;
}
template<unsigned N> bool send(ipc::Publisher<Message<N>>& pub, unsigned i) {
  auto l = pub.loan();
  if (!l) return false;
  l->sequence = i;
  l->payload[0] = static_cast<unsigned char>(i);
  l->payload[N - 9] = static_cast<unsigned char>(i);
  return l.publish().delivered == 1;
}
template<unsigned N> bool receive(ipc::Subscriber<Message<N>>& sub, unsigned i) {
  ipc::Sample<Message<N>> s;
  if (!wait_until([&] { s = sub.take(); return bool(s); })) return false;
  return s->sequence == i && s->payload[0] == static_cast<unsigned char>(i)
      && s->payload[N - 9] == static_cast<unsigned char>(i);
}
template<unsigned N> bool responder(const std::string& name, const std::string& marker) {
  ipc::Subscriber<Message<N>> requests;
  ipc::Publisher<Message<N>> replies;
  if (!requests.open(name + "_req", 8) || !replies.open(name + "_res", 8)) return false;
  write_marker(marker);
  for (unsigned i = 0; i < 30000; ++i) {
    if (!receive(requests, i) || !send(replies, i)) return false;
  }
  return true;
}
template<unsigned N> bool roundtrip(const std::string& exe) {
  const auto name = unique_channel("bench_rt");
  const auto marker = unique_flag_file("bench_rt");
  remove_marker(marker);
  shm_ipc::Channel req_anchor, res_anchor;
  shm_ipc::ChannelOptions options(64, N, 8);
  if (!req_anchor.open(name + "_req", options) ||
      !res_anchor.open(name + "_res", options)) return false;
  ipc::Publisher<Message<N>> requests;
  ipc::Subscriber<Message<N>> replies;
  if (!requests.open(name + "_req", 8) || !replies.open(name + "_res", 8)) return false;
  ChildProcess p = spawn_child(exe, {std::to_string(N), name, marker});
  bool ok = p.valid && wait_for_marker(marker, 10000);
  double rates[3] = {};
  std::vector<double> latencies;
  latencies.reserve(30000);
  for (unsigned r = 0; ok && r < 3; ++r) {
    const auto start = std::chrono::steady_clock::now();
    for (unsigned i = r * 10000; i < (r + 1) * 10000; ++i) {
      const auto before = std::chrono::steady_clock::now();
      if (!send(requests, i) || !receive(replies, i)) { ok = false; break; }
      latencies.push_back(std::chrono::duration<double, std::micro>(
          std::chrono::steady_clock::now() - before).count());
    }
    rates[r] = 10000 / std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count();
  }
  int code = -1;
  if (ok) ok = wait_child_timeout(p, 10000, &code) && code == 0;
  if (!ok && p.valid && !p.finished) { kill_child_hard(p); wait_child_timeout(p, 5000, 0); }
  close_child(p);
  remove_marker(marker);
  requests.close(); replies.close();
  req_anchor.close(); res_anchor.close();
  shm_ipc::Channel::destroy(name + "_req");
  shm_ipc::Channel::destroy(name + "_res");
  if (ok) {
    std::sort(rates, rates + 3);
    std::printf("payload=%u bytes, median=%.0f roundtrips/s, %.3f us/roundtrip (two processes, 3 runs)\n",
                N, rates[1], 1000000.0 / rates[1]);
    std::sort(latencies.begin(), latencies.end());
    std::printf("payload=%u bytes, RTT P50=%.3f P99=%.3f P99.9=%.3f us (30000 samples)\n",
                N, latencies[14999], latencies[29699], latencies[29969]);
  }
  return ok;
}
int main(int argc, char** argv) {
  if (argc == 4) {
    const int n = parse_int(argv[1]);
    return (n == 16 ? responder<16>(argv[2], argv[3]) :
            n == 4096 ? responder<4096>(argv[2], argv[3]) :
            n == 65536 ? responder<65536>(argv[2], argv[3]) : false) ? 0 : 1;
  }
  const auto exe = current_executable_path(argv[0]);
  return bench<16>(100000) && bench<4096>(100000) && bench<65536>(100000)
      && roundtrip<16>(exe) && roundtrip<4096>(exe) && roundtrip<65536>(exe) ? 0 : 1;
}
