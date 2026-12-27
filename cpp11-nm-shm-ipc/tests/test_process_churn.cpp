// Max-size independent process test with reproducible randomized hard kills.
// Phase 1 tolerates documented DropNewest / interrupted publish loss.
// Phase 2 stops all producers, drains live readers, checks the full pool,
// then requires exact no-loss delivery from every restarted/live endpoint.
#include "shm_ipc/ipc.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"
#include <chrono>
#include <random>
#include <set>
#include <vector>

namespace ipc = shm_ipc::typed;
using Clock = std::chrono::steady_clock;
const unsigned ports = 64, rounds = 3, victims_per_role = 2;
const uint32_t pool = 4096, ring = 256;
const unsigned final_count = 2;

struct Msg {
  uint32_t source, generation, phase, probe;
  uint64_t seq, checksum;
};
uint64_t digest(const Msg& m) {
  return (uint64_t(m.source) << 48) ^ (uint64_t(m.generation) << 32) ^
         (uint64_t(m.phase) << 24) ^ (uint64_t(m.probe) << 16) ^
         (m.seq * 0x9e3779b97f4a7c15ULL) ^ 0x7acb5730ULL;
}
Msg message(unsigned source, unsigned generation, unsigned phase,
            unsigned probe, uint64_t seq) {
  Msg m = {source, generation, phase, probe, seq, 0};
  m.checksum = digest(m);
  return m;
}
std::string probe_path(const std::string& base, unsigned r) {
  return base + ".probe" + std::to_string(r);
}
std::string ack_path(const std::string& base, unsigned r) {
  return base + ".ack" + std::to_string(r);
}
bool wait_marker(const std::string& path, int seconds = 90) {
  const auto deadline = Clock::now() + std::chrono::seconds(seconds);
  do {
    if (marker_exists(path)) return true;
    sleep_ms(5);
  } while (Clock::now() < deadline);
  return marker_exists(path);
}

int publisher(const std::string& name, unsigned id, unsigned generation,
              const std::string& own, const std::string& base) {
  ipc::Publisher<Msg> pub;
  REQUIRE(pub.open(name));
  write_marker(own + ".ready");
  REQUIRE(wait_marker(base + ".go"));
  const int delays[] = {2, 5, 9, 15};
  uint64_t seq = 0;
  unsigned probe = 0;
  bool active = false;
  const auto deadline = Clock::now() + std::chrono::seconds(150);
  while (!marker_exists(base + ".pause")) {
    REQUIRE(Clock::now() < deadline);
    if (id == 0 && probe < rounds &&
        marker_exists(probe_path(base, probe + 1))) ++probe;
    auto loan = pub.loan();
    if (loan) {
      *loan = message(id, generation, 0, probe, seq);
      // Some publishers hold a live loan across scheduling intervals.
      if (id % 4 == 3 && seq % 8 == 0) sleep_ms(2);
      const auto sent = loan.publish();
      REQUIRE(sent.accepted);
      ++seq;
      if (!active && sent.delivered > 0) {
        write_marker(own + ".active");
        active = true;
      }
    }
    sleep_ms(delays[id % 4]);
  }
  REQUIRE(active);
  write_marker(own + ".paused");
  REQUIRE(wait_marker(base + ".final"));
  // All regular traffic has drained; all 64 live subscribers must receive
  // both final messages. No retries that could hide duplicate delivery.
  for (unsigned i = 0; i < final_count; ++i) {
    const auto result = pub.publish(message(id, generation, 1, 0, i));
    REQUIRE(result.accepted && result.delivered == ports);
  }
  write_marker(own + ".finalsent");
  REQUIRE(wait_marker(base + ".finish"));
  return 0;
}

int subscriber(const std::string& name, unsigned id,
               const std::string& own, const std::string& base) {
  ipc::Subscriber<Msg> sub;
  REQUIRE(sub.open(name));
  write_marker(own + ".ready");
  REQUIRE(wait_marker(base + ".go"));
  uint32_t generation[ports] = {};
  uint64_t last[ports] = {};
  unsigned ack = 0;
  uint64_t received = 0;
  const auto traffic_deadline = Clock::now() + std::chrono::seconds(150);
  for (;;) {
    // Observe drain before attempting take; after the marker no producer
    // can append regular messages, so an empty queue is a valid barrier.
    const bool draining = marker_exists(base + ".drain");
    auto m = sub.take();
    if (!m) {
      if (draining) break;
      REQUIRE(Clock::now() < traffic_deadline);
      sleep_ms(1);
      continue;
    }
    REQUIRE(m->phase == 0 && m->source < ports && m->generation > 0);
    REQUIRE(m->checksum == digest(*m));
    const unsigned s = m->source;
    REQUIRE(m->generation >= generation[s]);
    if (m->generation == generation[s]) REQUIRE(m->seq > last[s]);
    generation[s] = m->generation;
    last[s] = m->seq;
    if (id == 0 && s == 0 && m->probe > ack) {
      REQUIRE(m->probe == ack + 1 && m->probe <= rounds);
      ack = m->probe;
      write_marker(ack_path(base, ack));
    }
    if (++received == 1) write_marker(own + ".active");
    // Some readers retain a sample while the sender continues.
    if (id % 4 == 3 && received % 16 == 0) sleep_ms(2);
    m.reset();
    if (received % 32 == 0 && id % 4 != 0) sleep_ms(1);
    REQUIRE(Clock::now() < traffic_deadline);
  }
  REQUIRE(received > 0);
  if (id == 0) REQUIRE(ack == rounds);
  const uint64_t regular_dropped = sub.dropped_count();
  write_marker(own + ".drained");
  REQUIRE(wait_marker(base + ".final"));
  unsigned expected[ports] = {};
  uint32_t final_generation[ports] = {};
  const auto final_deadline = Clock::now() + std::chrono::seconds(90);
  for (unsigned n = 0; n < ports * final_count;) {
    auto m = sub.take();
    if (!m) {
      REQUIRE(Clock::now() < final_deadline);
      sleep_ms(1);
      continue;
    }
    REQUIRE(m->phase == 1 && m->source < ports && m->generation > 0);
    REQUIRE(m->checksum == digest(*m));
    const unsigned s = m->source;
    REQUIRE(m->seq == expected[s] && expected[s] < final_count);
    REQUIRE(m->generation >= generation[s]);
    if (expected[s] == 0) final_generation[s] = m->generation;
    REQUIRE(m->generation == final_generation[s]);
    ++expected[s];
    ++n;
    REQUIRE(Clock::now() < final_deadline);
  }
  for (unsigned n : expected) CHECK(n == final_count);
  CHECK(sub.dropped_count() == regular_dropped);
  write_marker(own + ".finalreceived");
  REQUIRE(wait_marker(base + ".finish"));
  CHECK(!sub.take());
  return g_failures ? 1 : 0;
}

struct Endpoint {
  ChildProcess process;
  unsigned generation = 0;
  std::string marker;
};
struct Harness {
  std::string name, base, exe;
  Endpoint pub[ports], sub[ports];
  std::vector<std::string> markers;
  explicit Harness(const std::string& path)
      : name(unique_channel("process_churn")), base(unique_flag_file("churn")), exe(path) {
    for (const char* suffix : {".go", ".pause", ".drain", ".final", ".finish"})
      remember(base + suffix);
    for (unsigned r = 1; r <= rounds; ++r) {
      remember(probe_path(base, r));
      remember(ack_path(base, r));
    }
  }
  void remember(const std::string& path) { remove_marker(path); markers.push_back(path); }
  ~Harness() {
    for (unsigned i=0;i<ports;++i) {
      kill_child_hard(pub[i].process);
      kill_child_hard(sub[i].process);
    }
    for (unsigned i=0;i<ports;++i) {
      cleanup(pub[i].process);
      cleanup(sub[i].process);
    }
    for (const auto& m : markers) remove_marker(m);
    shm_ipc::Channel::destroy(name);
  }
  static void cleanup(ChildProcess& p) {
    if (p.valid && !p.finished) wait_child_timeout(p, 5000, 0);
    close_child(p);
  }
  bool spawn(bool sender, unsigned id) {
    Endpoint& ep = sender ? pub[id] : sub[id];
    ++ep.generation;
    ep.marker = base + (sender ? ".p" : ".s") + std::to_string(id) +
                "." + std::to_string(ep.generation);
    for (const char* suffix : {".ready", ".active", ".paused", ".drained",
                               ".finalsent", ".finalreceived"})
      remember(ep.marker + suffix);
    ep.process = spawn_child(exe, {sender?"pub":"sub",name,std::to_string(id),
        std::to_string(ep.generation),ep.marker,base});
    return ep.process.valid;
  }
  bool wait_all(const char* ps, const char* ss, int seconds=90) {
    const auto deadline = Clock::now() + std::chrono::seconds(seconds);
    do {
      bool done = true;
      for (unsigned i=0;i<ports;++i) {
        for (auto ep : {&pub[i], &sub[i]}) {
          int code = -1;
          if (!ep->process.valid || wait_child_timeout(ep->process, 0, &code)) {
            std::fprintf(stderr,"endpoint exited before barrier: %s code=%d\n",ep->marker.c_str(),code);
            return false;
          }
        }
        if (ps && !marker_exists(pub[i].marker+ps)) done = false;
        if (ss && !marker_exists(sub[i].marker+ss)) done = false;
      }
      if (done) return true;
      sleep_ms(5);
    } while (Clock::now() < deadline);
    return false;
  }
  bool reap_killed(Endpoint& ep) {
    int code = 0;
    if (!wait_child_timeout(ep.process, 10000, &code) || code != 137) {
      std::fprintf(stderr,"victim not hard-killed: %s code=%d\n",ep.marker.c_str(),code);
      return false;
    }
    close_child(ep.process);
    return true;
  }
  bool finish_all() {
    const auto deadline = Clock::now() + std::chrono::seconds(90);
    for (unsigned i=0;i<ports;++i) for (auto ep : {&pub[i], &sub[i]}) {
      const auto ms=std::chrono::duration_cast<std::chrono::milliseconds>(deadline-Clock::now()).count();
      int code=-1;
      if (ms<0 || !wait_child_timeout(ep->process,static_cast<int>(ms),&code) || code!=0) {
        std::fprintf(stderr,"endpoint failed: %s code=%d\n",ep->marker.c_str(),code);
        return false;
      }
    }
    return true;
  }
};

int run(const std::string& exe, unsigned seed) {
  Harness h(exe);
  shm_ipc::Channel admin;
  REQUIRE(admin.open(h.name, shm_ipc::ChannelOptions(pool,sizeof(Msg),ring)));
  // The anchor remains open for all process generations on both OSes.
  for (unsigned i=0;i<ports;++i) {
    REQUIRE(h.spawn(true,i));
    REQUIRE(h.spawn(false,i));
  }
  REQUIRE(h.wait_all(".ready",".ready"));
  REQUIRE(admin.stats().active_publishers == ports && admin.stats().active_subscribers == ports);
  std::set<uint32_t> initial_pids;
  for (unsigned i=0;i<ports;++i) {
    REQUIRE(initial_pids.insert(static_cast<uint32_t>(h.pub[i].process.pid)).second);
    REQUIRE(initial_pids.insert(static_cast<uint32_t>(h.sub[i].process.pid)).second);
  }
  write_marker(h.base+".go");
  REQUIRE(h.wait_all(".active",".active"));
  std::mt19937 rng(seed);
  for (unsigned r=1;r<=rounds;++r) {
    // Endpoint 0 on each side is a permanent witness. Random selection is
    // reproducible, and victims are unique within each round.
    std::set<unsigned> p, s;
    while (p.size()<victims_per_role) p.insert(1+rng()%(ports-1));
    while (s.size()<victims_per_role) s.insert(1+rng()%(ports-1));
    sleep_ms(5+static_cast<int>(rng()%20));
    for (unsigned i:p) kill_child_hard(h.pub[i].process);
    for (unsigned i:s) kill_child_hard(h.sub[i].process);
    for (unsigned i:p) REQUIRE(h.reap_killed(h.pub[i]));
    for (unsigned i:s) REQUIRE(h.reap_killed(h.sub[i]));
    // Surviving pub0/sub0 must exchange a fresh message AFTER the kills and
    // BEFORE replacements are started. No administrator reclaim call.
    write_marker(probe_path(h.base,r));
    REQUIRE(wait_marker(ack_path(h.base,r),60));
    for (unsigned i:p) REQUIRE(h.spawn(true,i));
    for (unsigned i:s) REQUIRE(h.spawn(false,i));
    REQUIRE(h.wait_all(".active",".active"));
    const auto st=admin.stats();
    REQUIRE(st.active_publishers==ports && st.active_subscribers==ports);
    std::printf("seed=%u round=%u: killed %u PUB + %u SUB, survivor probe ACK, "
                "restarted 64:64\n",seed,r,victims_per_role,victims_per_role);
    std::fflush(stdout);
  }
  write_marker(h.base+".pause");
  REQUIRE(h.wait_all(".paused",nullptr));
  write_marker(h.base+".drain");
  REQUIRE(h.wait_all(".paused",".drained"));
  const auto drained=admin.stats();
  REQUIRE(drained.free_chunks==pool && drained.loaned_chunks==0 && drained.published_chunks==0);
  REQUIRE(drained.active_publishers==ports && drained.active_subscribers==ports);
  write_marker(h.base+".final");
  REQUIRE(h.wait_all(".finalsent",".finalreceived"));
  const auto final=admin.stats();
  REQUIRE(final.free_chunks==pool && final.loaned_chunks==0 && final.published_chunks==0);
  write_marker(h.base+".finish");
  REQUIRE(h.finish_all());
  const auto done=admin.stats();
  CHECK(done.active_publishers==0 && done.active_subscribers==0 && done.free_chunks==pool);
  std::printf("seed=%u: 128 initial PIDs, %u hard kills/restarts, %u exact final deliveries, "
              "pool=%u/%u: %s\n", seed, rounds*victims_per_role*2,
              ports*ports*final_count,done.free_chunks,pool,g_failures?"FAIL":"PASS");
  return g_failures?1:0;
}
int main(int argc,char** argv) {
  if (argc == 7) {
    const unsigned id=static_cast<unsigned>(parse_int(argv[3]));
    const unsigned gen=static_cast<unsigned>(parse_int(argv[4]));
    REQUIRE(id<ports && gen>0);
    if (std::string(argv[1])=="pub") return publisher(argv[2],id,gen,argv[5],argv[6]);
    REQUIRE(std::string(argv[1])=="sub");
    return subscriber(argv[2],id,argv[5],argv[6]);
  }
  REQUIRE(argc==2);
  return run(current_executable_path(argv[0]),static_cast<unsigned>(parse_int(argv[1])));
}
