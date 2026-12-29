// Cross-process B9 primitive qualification. No B8 endpoint API is exercised.
#include "../src/b9_connection.hpp"
#include "../src/os_layer.hpp"
#include "../src/name_util.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <new>
#include <cstring>
#include <limits>
#include <thread>
#include <chrono>
#include <vector>

using namespace shm_ipc;
using namespace shm_ipc::b9;
static const uint32_t Depth = 8;
static const uint32_t Links = 16;
using Link = Connection<Depth>;
struct Payload { uint64_t serial; uint64_t checksum; uint64_t words[6]; };
struct Area {
  Link links[Links];
  Payload payload[Links][Depth];
};
static void write_payload(Payload& p, uint64_t n) {
  p.serial=n; p.checksum=n ^ 0x9e3779b97f4a7c15ull;
  for(uint32_t k=0;k<6;++k) p.words[k]=p.checksum+k;
}
static bool valid_payload(const Payload& p, uint64_t n) {
  if(p.serial!=n || p.checksum!=(n ^ 0x9e3779b97f4a7c15ull)) return false;
  for(uint32_t k=0;k<6;++k) if(p.words[k]!=p.checksum+k) return false;
  return true;
}
static std::string fault_point, marker;
void nmipc_test_fault(const char* point) {
  if (fault_point == point) {
    write_marker(marker);
    for (;;) sleep_ms(20);
  }
}
static Token token(uint64_t n) { return Token{n, uint32_t(n % 13), uint32_t(n % 31 + 1)}; }
static bool equal(const Token& a, const Token& b) {
  return a.serial == b.serial && a.chunk == b.chunk && a.bytes == b.bytes;
}
struct Fixture {
  std::string name, flag, error;
  os::SharedMemory map;
  Area* area;
  Fixture() : name(detail::shm_name_for_channel(unique_channel("b9_pair"))),
              flag(unique_flag_file("b9_pair")), area(nullptr) {}
  bool init(uint64_t start = 0) {
    remove_marker(flag);
    if (!map.create(name, sizeof(Area), &error)) { std::fprintf(stderr,"%s\n",error.c_str()); return false; }
    area = ::new (map.base()) Area;
    for (uint32_t i=0; i<Links; ++i) area->links[i].init(i+1, i+10, start);
    return true;
  }
  ~Fixture() { remove_marker(flag); map.close(); os::SharedMemory::unlink(name); }
};
struct ChildGuard {
  ChildProcess child;
  ~ChildGuard() { if (child.valid && !child.finished) { kill_child_hard(child); wait_child(child); } close_child(child); }
};

static int worker(int argc, char** argv) {
  REQUIRE(argc == 7);
  os::SharedMemory map; std::string error;
  REQUIRE(map.open_existing(argv[2], &error));
  REQUIRE(map.size() >= sizeof(Area));
  Area* a = static_cast<Area*>(map.base());
  uint32_t i = uint32_t(parse_int(argv[3]));
  REQUIRE(i < Links);
  Link& l = a->links[i];
  REQUIRE(l.matches(i+1, i+10));
  const std::string mode = argv[4];
  fault_point = argv[5]; marker = argv[6];
  Token t;
  if (mode == "send") { REQUIRE(l.send(token(1))); }
  else if (mode == "take") { REQUIRE(l.take(t)); REQUIRE(equal(t,token(1))); }
  else if (mode == "return") { REQUIRE(l.take(t)); REQUIRE(l.release(t)); }
  else if (mode == "collect") { REQUIRE(l.collect(t)); REQUIRE(equal(t,token(1))); }
  else if (mode == "traffic") {
    for (uint64_t n=1; n<=20000; ++n) {
      while (!l.take(t)) std::this_thread::yield();
      REQUIRE(equal(t,token(n)));
      while (!l.release(t)) std::this_thread::yield();
    }
  } else if (mode == "payload_consumer") {
    for (uint64_t n=1; n<=10000; ++n) {
      while (!l.take(t)) std::this_thread::yield();
      REQUIRE(t.serial==n && t.chunk<Depth && t.bytes==sizeof(Payload));
      REQUIRE(valid_payload(a->payload[i][t.chunk],n));
      if(n%97==0 && i%4==0) sleep_ms(1);
      REQUIRE(valid_payload(a->payload[i][t.chunk],n));
      REQUIRE(l.release(t)); // credits guarantee return capacity
    }
  } else if (mode == "payload_producer") {
    Credits<Depth> credits;
    bool busy[Depth]={};
    uint64_t sent=0, returned=0;
    while(returned<10000) {
      while(l.collect(t)) {
        REQUIRE(t.chunk<Depth && busy[t.chunk]);
        REQUIRE(t.serial==++returned); REQUIRE(credits.retire(t));
        busy[t.chunk]=false;
      }
      if(sent<10000) for(uint32_t k=0;k<Depth;++k) {
        if(busy[k]) continue;
        REQUIRE(credits.reserve(k,sizeof(Payload),t));
        REQUIRE(t.serial==sent+1); busy[k]=true;
        write_payload(a->payload[i][k],++sent);
        REQUIRE(l.send(t)); break;
      }
      std::this_thread::yield();
    }
    REQUIRE(credits.outstanding()==0);
  } else return 2;
  return 0;
}

static int basic() {
  Fixture f; REQUIRE(f.init(std::numeric_limits<uint64_t>::max()-3));
  Link& l=f.area->links[0]; Credits<Depth> credits;
  CHECK(l.matches(1,10)); CHECK(!l.matches(2,10)); CHECK(!l.matches(1,11));
  Token t;
  CHECK(!l.take(t)); CHECK(!l.collect(t));
  for (uint32_t n=0;n<Depth;++n) { REQUIRE(credits.reserve(n,4,t)); REQUIRE(l.send(t)); }
  CHECK(!credits.reserve(99,4,t)); CHECK(!l.send(token(99)));
  for (uint32_t n=0;n<Depth;++n) { REQUIRE(l.take(t)); CHECK(t.serial==n+1 && t.chunk==n); REQUIRE(l.release(t)); }
  CHECK(!l.take(t)); CHECK(!l.release(token(99)));
  for (uint32_t n=0;n<Depth;++n) {
    REQUIRE(l.collect(t)); Token wrong=t; ++wrong.chunk; CHECK(!credits.retire(wrong));
    REQUIRE(credits.retire(t)); CHECK(!credits.retire(t));
  }
  CHECK(credits.outstanding()==0); CHECK(!l.collect(t));
  REQUIRE(credits.reserve(42,8,t)); CHECK(t.serial==Depth+1);
  REQUIRE(l.send(t)); REQUIRE(l.take(t)); REQUIRE(l.release(t)); REQUIRE(l.collect(t)); REQUIRE(credits.retire(t));
  return g_failures ? 1 : 0;
}

// Faulted link 0 is deliberately left unchanged while independent link 1
// exchanges data/returns. Then kill and inspect exact commit visibility.
static int fault(const std::string& exe, const std::string& point) {
  Fixture f; REQUIRE(f.init());
  Link& victim=f.area->links[0]; Link& healthy=f.area->links[1];
  std::string mode=point.substr(0,point.find('_'));
  if (mode=="data") mode="send";
  if (mode=="take" || mode=="return") REQUIRE(victim.send(token(1)));
  if (mode=="collect") { REQUIRE(victim.send(token(1))); Token t; REQUIRE(victim.take(t)); REQUIRE(victim.release(t)); }
  ChildGuard c; c.child=spawn_child(exe,{"child",f.name,"0",mode,point,f.flag});
  REQUIRE(c.child.valid); REQUIRE(wait_for_marker(f.flag,10000));
  int code=0; CHECK(!wait_child_timeout(c.child,20,&code));
  // Peer hangs at the instruction boundary throughout independent traffic.
  ChildGuard live; live.child=spawn_child(exe,{"child",f.name,"1","traffic","none","none"});
  REQUIRE(live.child.valid);
  for(uint64_t n=1;n<=20000;++n) {
    REQUIRE(healthy.send(token(n)));
    Token t; const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(5);
    while (!healthy.collect(t)) { REQUIRE(std::chrono::steady_clock::now()<deadline); std::this_thread::yield(); } REQUIRE(equal(t,token(n)));
  }
  REQUIRE(wait_child_timeout(live.child,10000,&code)); REQUIRE(code==0);
  kill_child_hard(c.child); REQUIRE(wait_child_timeout(c.child,10000,&code)); CHECK(code!=0);
  // After OS-confirmed death, parent acts only as the surviving endpoint.
  Token t; bool after=point.find("after")!=std::string::npos;
  if(mode=="send") { CHECK(victim.take(t)==after); if(after) CHECK(equal(t,token(1))); }
  if(mode=="take") { // observe visibility without replacing the dead consumer
    CHECK(victim.data.read.load()==(after?1u:0u)); CHECK(victim.data.write.load()==1);
  }
  if(mode=="return") { CHECK(victim.collect(t)==after); if(after) CHECK(equal(t,token(1))); }
  if(mode=="collect") { CHECK(victim.returns.read.load()==(after?1u:0u)); CHECK(victim.returns.write.load()==1); }
  // Unrelated transport remains usable after the termination as well.
  REQUIRE(healthy.send(token(42))); REQUIRE(healthy.take(t)); CHECK(equal(t,token(42)));
  REQUIRE(healthy.release(t)); REQUIRE(healthy.collect(t));
  // Fresh generation is a different link (no in-place reset of old generation).
  Link& replacement=f.area->links[2]; CHECK(!replacement.matches(1,10));
  REQUIRE(replacement.send(token(8))); REQUIRE(replacement.take(t)); CHECK(equal(t,token(8)));
  REQUIRE(replacement.release(t)); REQUIRE(replacement.collect(t));
  return g_failures ? 1 : 0;
}

static int multi(const std::string& exe) {
  Fixture f; REQUIRE(f.init());
  ChildGuard children[Links];
  Credits<Depth> credits[Links];
  uint64_t sent[Links]={}, returned[Links]={};
  for(uint32_t i=0;i<Links;++i) {
    children[i].child=spawn_child(exe,{"child",f.name,std::to_string(i),"traffic","none","none"});
    REQUIRE(children[i].child.valid);
  }
  const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(30);
  for(;;) {
    bool done=true;
    for(uint32_t i=0;i<Links;++i) {
      Token t;
      while(f.area->links[i].collect(t)) { REQUIRE(equal(t,token(++returned[i]))); REQUIRE(credits[i].retire(t)); }
      if(sent[i]<20000) {
        const Token next=token(sent[i]+1);
        if(credits[i].reserve(next.chunk,next.bytes,t)) { REQUIRE(equal(t,next)); REQUIRE(f.area->links[i].send(t)); ++sent[i]; }
      }
      if(returned[i]<20000) done=false;
    }
    if(done) break;
    REQUIRE(std::chrono::steady_clock::now()<deadline);
    std::this_thread::yield();
  }
  for(uint32_t i=0;i<Links;++i) { int code; REQUIRE(wait_child_timeout(children[i].child,10000,&code)); REQUIRE(code==0); CHECK(credits[i].outstanding()==0); }
  return g_failures?1:0;
}
// 16 independent publisher processes and 16 independent subscriber processes.
// Verify in-place payload integrity with differently paced readers, including
// readers that hold a sample while the producer continues other outstanding IO.
static int process_payload(const std::string& exe) {
  Fixture f; REQUIRE(f.init());
  ChildGuard pubs[Links], subs[Links];
  for(uint32_t i=0;i<Links;++i) {
    subs[i].child=spawn_child(exe,{"child",f.name,std::to_string(i),"payload_consumer","none","none"});
    REQUIRE(subs[i].child.valid);
    pubs[i].child=spawn_child(exe,{"child",f.name,std::to_string(i),"payload_producer","none","none"});
    REQUIRE(pubs[i].child.valid);
  }
  for(uint32_t i=0;i<Links;++i) {
    int code; REQUIRE(wait_child_timeout(pubs[i].child,30000,&code)); REQUIRE(code==0);
    REQUIRE(wait_child_timeout(subs[i].child,30000,&code)); REQUIRE(code==0);
    CHECK(f.area->links[i].data.read.load()==10000);
    CHECK(f.area->links[i].returns.read.load()==10000);
  }
  return g_failures?1:0;
}

// One full connection cannot consume the credits of another connection.
static int slow() {
  Fixture f; REQUIRE(f.init());
  Link& slow=f.area->links[0]; Link& fast=f.area->links[1];
  Credits<Depth> slow_credits, fast_credits;
  Token t;
  for(uint32_t k=0;k<Depth;++k) {
    REQUIRE(slow_credits.reserve(k,sizeof(Payload),t));
    write_payload(f.area->payload[0][k],t.serial); REQUIRE(slow.send(t));
  }
  REQUIRE(slow.take(t)); const Token pinned=t;
  for(uint64_t n=1;n<=20000;++n) {
    CHECK(!slow_credits.reserve(0,sizeof(Payload),t));
    REQUIRE(fast_credits.reserve(0,sizeof(Payload),t));
    write_payload(f.area->payload[1][0],n); REQUIRE(fast.send(t));
    REQUIRE(fast.take(t)); REQUIRE(valid_payload(f.area->payload[1][0],n));
    REQUIRE(fast.release(t)); REQUIRE(fast.collect(t)); REQUIRE(fast_credits.retire(t));
    REQUIRE(valid_payload(f.area->payload[0][pinned.chunk],pinned.serial));
  }
  REQUIRE(slow.release(pinned));
  while(slow.take(t)) { REQUIRE(valid_payload(f.area->payload[0][t.chunk],t.serial)); REQUIRE(slow.release(t)); }
  while(slow.collect(t)) REQUIRE(slow_credits.retire(t));
  CHECK(slow_credits.outstanding()==0 && fast_credits.outstanding()==0);
  return g_failures?1:0;
}
int main(int argc,char** argv) {
  if(argc>1 && std::strcmp(argv[1],"child")==0) return worker(argc,argv);
  REQUIRE(argc==2);
  const std::string mode=argv[1], exe=current_executable_path(argv[0]);
  if(mode=="basic") return basic();
  if(mode=="multi") return multi(exe);
  if(mode=="process_payload") return process_payload(exe);
  if(mode=="slow") return slow();
  return fault(exe,mode);
}
