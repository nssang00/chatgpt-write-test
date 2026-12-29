#include "../src/b9_ownership.hpp"
#include "../src/os_layer.hpp"
#include "../src/name_util.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <chrono>
#include <cstring>
#include <new>
#include <thread>

using namespace shm_ipc;
using namespace shm_ipc::b9;
struct Payload { uint64_t seq, checksum, words[6]; };
using Pool = Ownership<Payload,9,2,4>;
struct Area { Pool pool[3]; };
static std::string fault_point, marker;
void nmipc_test_fault(const char* p) {
  if(fault_point==p) { write_marker(marker); for(;;) sleep_ms(20); }
}
static void fill(Payload& p,uint64_t n) {
  p.seq=n; p.checksum=n^0x12345678abcdef01ull;
  for(uint32_t i=0;i<6;++i) p.words[i]=p.checksum+i;
}
static bool intact(const Payload& p,uint64_t n) {
  if(p.seq!=n || p.checksum!=(n^0x12345678abcdef01ull)) return false;
  for(uint32_t i=0;i<6;++i) if(p.words[i]!=p.checksum+i) return false;
  return true;
}
struct Fixture {
  std::string name=detail::shm_name_for_channel(unique_channel("b9_owner"));
  std::string flag=unique_flag_file("b9_owner"), error;
  os::SharedMemory map; Area* a=nullptr;
  bool init() {
    remove_marker(flag);
    if(!map.create(name,sizeof(Area),&error)) return false;
    a=::new(map.base()) Area;
    for(uint32_t i=0;i<3;++i) a->pool[i].init(i+1,10+i*2);
    return true;
  }
  ~Fixture(){ remove_marker(flag); map.close(); os::SharedMemory::unlink(name); }
};
struct Child {
  ChildProcess p;
  ~Child(){ if(p.valid&&!p.finished){kill_child_hard(p);wait_child(p);} close_child(p); }
};
static bool send(Pool& p,uint64_t n,uint32_t& delivered) {
  Token t; Payload* x=p.borrow(t); if(!x) return false;
  fill(*x,n); return p.publish(t,delivered);
}
static bool receive(Pool& p,uint32_t s,uint64_t n) {
  Token t; const Payload* x=p.take(s,t);
  return x && intact(*x,n) && p.release(s,t);
}
static int worker(int argc,char** argv) {
  REQUIRE(argc==7);
  os::SharedMemory map; std::string err;
  REQUIRE(map.open_existing(argv[2],&err)); REQUIRE(map.size()>=sizeof(Area));
  Area* a=static_cast<Area*>(map.base());
  const uint32_t i=uint32_t(parse_int(argv[3])); REQUIRE(i<3);
  auto& p=a->pool[i];
  REQUIRE(p.matches(i+1,0,10+i*2));
  fault_point=argv[5]; marker=argv[6]; std::string role=argv[4];
  if(role=="pub") {
    uint32_t n; REQUIRE(send(p,1,n)); REQUIRE(n==2);
  } else if(role=="sub") {
    Token t; const Payload* x=p.take(0,t);
    REQUIRE(x && intact(*x,1)); REQUIRE(p.release(0,t));
  } else if(role=="recover_pub") p.reclaim_publisher_after_exit();
  else if(role=="recover_sub") p.reclaim_subscriber_after_exit(0);
  else return 2;
  return 0;
}
static bool pause_child(Child& c,Fixture& f,const std::string& exe,
                        const char* role,const std::string& point,uint32_t i=0) {
  remove_marker(f.flag);
  c.p=spawn_child(exe,{"child",f.name,std::to_string(i),role,point,f.flag});
  if(!c.p.valid || !wait_for_marker(f.flag,10000)) return false;
  int code; return !wait_child_timeout(c.p,20,&code);
}
static bool kill_confirm(Child& c) {
  kill_child_hard(c.p); int code=0;
  return wait_child_timeout(c.p,10000,&code) && code!=0;
}
static bool traffic(Pool& p,uint64_t count) {
  for(uint64_t n=1;n<=count;++n) {
    uint32_t d; if(!send(p,n,d)||d!=2||!receive(p,0,n)||!receive(p,1,n)) return false;
  }
  p.free_sealed(); return p.free_count()==9;
}
// Healthy subscriber retains its old message while the other reaches its
// credit limit. Publisher must still make progress on the healthy connection.
static int slow() {
  Fixture f; REQUIRE(f.init()); auto& p=f.a->pool[0];
  uint32_t d; REQUIRE(send(p,1,d)); REQUIRE(d==2);
  Token held; const Payload* x=p.take(0,held); REQUIRE(x && intact(*x,1));
  REQUIRE(receive(p,1,1));
  for(uint64_t n=2;n<=20000;++n) {
    REQUIRE(send(p,n,d)); CHECK(d==(n<=4?2u:1u));
    REQUIRE(receive(p,1,n)); REQUIRE(intact(*x,1)); CHECK(p.outstanding(0)<=4);
  }
  REQUIRE(p.release(0,held)); CHECK(!p.release(0,held));
  for(uint64_t n=2;n<=4;++n) REQUIRE(receive(p,0,n));
  p.drain_returns(); p.free_sealed();
  CHECK(p.free_count()==9); CHECK(p.outstanding(0)==0); CHECK(p.outstanding(1)==0);
  return g_failures?1:0;
}
// Kill publisher before/after each key publication commit. Consumer 0 may
// have a committed sample; consumer 1 must not get a half-published sample.
static int pub_fault(const std::string& exe,const std::string& point) {
  Fixture f; REQUIRE(f.init()); auto& p=f.a->pool[0];
  Child c; REQUIRE(pause_child(c,f,exe,"pub",point));
  REQUIRE(traffic(f.a->pool[1],2000));
  REQUIRE(kill_confirm(c)); // only now invoke the recovery authority
  p.reclaim_publisher_after_exit();
  p.reclaim_publisher_after_exit();
  Token t; const Payload* x=p.take(0,t);
  const bool committed=point=="data_after_commit";
  CHECK((x!=nullptr)==committed);
  if(x) {
    REQUIRE(intact(*x,1));
    // A new publisher generation cannot touch old retained payload.
    REQUIRE(traffic(f.a->pool[2],2000)); REQUIRE(intact(*x,1));
    p.reclaim_publisher_after_exit(); REQUIRE(intact(*x,1));
    REQUIRE(p.release(0,t)); CHECK(!p.release(0,t));
  }
  Token unused; CHECK(!p.take(1,unused)); p.reclaim_publisher_after_exit();
  CHECK(p.references_drained()); CHECK(p.free_count()==9);
  return g_failures?1:0;
}
// Receiver death before/after dequeuing and returning. While still alive
// and frozen, no death-based reclamation is allowed; healthy link progresses.
static int sub_fault(const std::string& exe,const std::string& point) {
  Fixture f; REQUIRE(f.init()); auto& p=f.a->pool[0];
  uint32_t d; REQUIRE(send(p,1,d)); REQUIRE(d==2);
  Child c; REQUIRE(pause_child(c,f,exe,"sub",point));
  REQUIRE(receive(p,1,1));
  for(uint64_t n=2;n<=2000;++n) { REQUIRE(send(p,n,d)); REQUIRE(receive(p,1,n)); }
  CHECK(p.links[0].closed.load()==0);
  REQUIRE(kill_confirm(c)); p.reclaim_subscriber_after_exit(0);
  p.reclaim_subscriber_after_exit(0); p.free_sealed();
  CHECK(p.outstanding(0)==0); CHECK(p.free_count()==9);
  for(uint64_t n=2001;n<=4000;++n) {
    REQUIRE(send(p,n,d)); CHECK(d==1); REQUIRE(receive(p,1,n));
  }
  p.free_sealed(); CHECK(p.free_count()==9);
  return g_failures?1:0;
}
static int recovery(const std::string& exe,bool pub) {
  Fixture f; REQUIRE(f.init()); auto& p=f.a->pool[0];
  Child victim;
  if(pub) {
    REQUIRE(pause_child(victim,f,exe,"pub","owner_pin_reserved"));
    REQUIRE(kill_confirm(victim));
  } else {
    uint32_t d; REQUIRE(send(p,1,d)); REQUIRE(d==2);
    REQUIRE(pause_child(victim,f,exe,"sub","owner_held_after_dequeue"));
    REQUIRE(kill_confirm(victim)); REQUIRE(receive(p,1,1));
  }
  Child repair;
  REQUIRE(pause_child(repair,f,exe,pub?"recover_pub":"recover_sub",
                      pub?"owner_pub_orphan_cleared":"owner_sub_pin_cleared"));
  REQUIRE(traffic(f.a->pool[1],2000));
  REQUIRE(kill_confirm(repair));
  if(pub) { p.reclaim_publisher_after_exit(); CHECK(p.references_drained()); }
  else { p.reclaim_subscriber_after_exit(0); p.free_sealed(); }
  CHECK(p.free_count()==9); CHECK(p.outstanding(0)==0);
  return g_failures?1:0;
}
// A committed message is held by a still-live subscriber paused BEFORE
// dequeue commit. Publisher dies, recovery must not invalidate that sample.
// After the subscriber also exits, both recoveries can be replayed.
static int dual_fault(const std::string& exe) {
  Fixture f; REQUIRE(f.init()); auto& p=f.a->pool[0];
  Child pub,sub;
  REQUIRE(pause_child(pub,f,exe,"pub","data_after_commit"));
  REQUIRE(pause_child(sub,f,exe,"sub","owner_held_before_dequeue"));
  REQUIRE(kill_confirm(pub));
  p.reclaim_publisher_after_exit();
  CHECK(!p.references_drained()); CHECK(p.outstanding(0)==1);
  CHECK(intact(p.chunks[0].payload,1));
  REQUIRE(traffic(f.a->pool[1],2000)); CHECK(intact(p.chunks[0].payload,1));
  REQUIRE(kill_confirm(sub));
  p.reclaim_subscriber_after_exit(0); p.reclaim_publisher_after_exit();
  p.reclaim_subscriber_after_exit(0); p.reclaim_publisher_after_exit();
  CHECK(p.references_drained()); CHECK(p.free_count()==9);
  return g_failures?1:0;
}
static int generation() {
  Fixture f; REQUIRE(f.init()); auto& p=f.a->pool[0]; auto& q=f.a->pool[1];
  REQUIRE(p.matches(1,0,10)); CHECK(!p.matches(2,0,10)); CHECK(!p.matches(1,0,11));
  uint32_t d; REQUIRE(send(p,1,d)); REQUIRE(d==2);
  Token old; const Payload* x=p.take(0,old); REQUIRE(x && intact(*x,1));
  REQUIRE(receive(p,1,1));
  // Cooperative end of publisher generation; never reuse its backing.
  p.reclaim_publisher_after_exit(); CHECK(!p.references_drained());
  REQUIRE(traffic(q,20000)); REQUIRE(intact(*x,1));
  REQUIRE(p.release(0,old)); p.reclaim_publisher_after_exit();
  CHECK(p.references_drained()); CHECK(p.free_count()==9);
  return g_failures?1:0;
}

// One real process per endpoint, all share the same pre-created test topic.
// Every publisher fans out to EVERY subscriber, not independent 1:1 pairs.
template<uint32_t N>
struct Topic {
  using P=Ownership<Payload,N*4+1,N,4>;
  P pubs[N];
  std::atomic<uint32_t> start;
  std::atomic<uint32_t> reader_ready[N];
  std::atomic<uint32_t> writer_ready[N];
};
template<uint32_t N>
static int scale_worker(int argc,char** argv) {
  REQUIRE(argc==5);
  os::SharedMemory map; std::string err;
  REQUIRE(map.open_existing(argv[2],&err)); REQUIRE(map.size()>=sizeof(Topic<N>));
  auto* topic=static_cast<Topic<N>*>(map.base());
  const uint32_t id=uint32_t(parse_int(argv[3])); REQUIRE(id<N);
  const bool pub=std::string(argv[4])=="pub";
  if(pub) topic->writer_ready[id].store(1,std::memory_order_release);
  else topic->reader_ready[id].store(1,std::memory_order_release);
  const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(60);
  while(!topic->start.load(std::memory_order_acquire)) {
    REQUIRE(std::chrono::steady_clock::now()<deadline); sleep_ms(1);
  }
  if(pub) {
    auto& p=topic->pubs[id];
    for(uint64_t n=1;n<=16;++n) {
      // Harness only: allow a 4-item burst, then wait for all receipts so
      // this lossless scale test does not depend on host scheduler speed.
      if(n%4==1) for(uint32_t s=0;s<N;++s)
        while(p.outstanding(s)) {
          REQUIRE(std::chrono::steady_clock::now()<deadline); sleep_ms(1);
        }
      Token t; auto* x=p.borrow(t); REQUIRE(x);
      fill(*x,(uint64_t(id)<<32)|n);
      uint32_t d; REQUIRE(p.publish(t,d)); REQUIRE(d==N);
      if(id%4) sleep_ms(int(id%4));
    }
    for(uint32_t s=0;s<N;++s)
      while(p.outstanding(s)) {
        REQUIRE(std::chrono::steady_clock::now()<deadline); sleep_ms(1);
      }
    p.free_sealed(); REQUIRE(p.free_count()==N*4+1);
  } else {
    uint32_t got[N]={}; uint32_t total=0;
    while(total<N*16) {
      bool progress=false;
      for(uint32_t i=0;i<N;++i) {
        Token t; const auto* x=topic->pubs[i].take(id,t);
        if(!x) continue;
        REQUIRE(got[i]<16); REQUIRE(intact(*x,(uint64_t(i)<<32)|uint64_t(++got[i])));
        REQUIRE(topic->pubs[i].release(id,t)); ++total; progress=true;
      }
      REQUIRE(std::chrono::steady_clock::now()<deadline);
      if(!progress) sleep_ms(1);
      else if(id%4==3) sleep_ms(2);
    }
  }
  return 0;
}
template<uint32_t N>
static int scale(const std::string& exe) {
  const std::string name=detail::shm_name_for_channel(unique_channel("b9_owner_scale"));
  struct Cleanup {
    std::string name; os::SharedMemory map; explicit Cleanup(const std::string& n):name(n){}
    ~Cleanup(){map.close();os::SharedMemory::unlink(name);}
  } f(name);
  std::string error; REQUIRE(f.map.create(name,sizeof(Topic<N>),&error));
  auto* topic=::new(f.map.base()) Topic<N>;
  topic->start.store(0,std::memory_order_relaxed);
  for(uint32_t i=0;i<N;++i) {
    topic->writer_ready[i].store(0,std::memory_order_relaxed);
    topic->reader_ready[i].store(0,std::memory_order_relaxed);
    topic->pubs[i].init(i+1,100);
  }
  Child pubs[N],subs[N];
  const std::string mode=N==16?"scale_child16":"scale_child64";
  for(uint32_t i=0;i<N;++i) {
    subs[i].p=spawn_child(exe,{mode,name,std::to_string(i),"sub"}); REQUIRE(subs[i].p.valid);
    pubs[i].p=spawn_child(exe,{mode,name,std::to_string(i),"pub"}); REQUIRE(pubs[i].p.valid);
  }
  const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(60);
  for(uint32_t i=0;i<N;++i)
    while(!topic->writer_ready[i].load(std::memory_order_acquire) ||
          !topic->reader_ready[i].load(std::memory_order_acquire)) {
      REQUIRE(std::chrono::steady_clock::now()<deadline); sleep_ms(1);
    }
  topic->start.store(1,std::memory_order_release);
  for(uint32_t i=0;i<N;++i) {
    int code; REQUIRE(wait_child_timeout(pubs[i].p,65000,&code)); REQUIRE(code==0);
    REQUIRE(wait_child_timeout(subs[i].p,65000,&code)); REQUIRE(code==0);
    CHECK(topic->pubs[i].free_count()==N*4+1);
    CHECK(topic->pubs[i].outstanding(i)==0);
  }
  return g_failures?1:0;
}
int main(int argc,char** argv) {
  if(argc>1&&std::strcmp(argv[1],"child")==0) return worker(argc,argv);
  if(argc>1&&std::strcmp(argv[1],"scale_child16")==0) return scale_worker<16>(argc,argv);
  if(argc>1&&std::strcmp(argv[1],"scale_child64")==0) return scale_worker<64>(argc,argv);
  REQUIRE(argc==2); std::string mode=argv[1],exe=current_executable_path(argv[0]);
  if(mode=="slow") return slow();
  if(mode=="scale16") return scale<16>(exe);
  if(mode=="scale64") return scale<64>(exe);
  if(mode=="generation") return generation();
  if(mode=="dual_fault") return dual_fault(exe);
  if(mode=="recover_pub") return recovery(exe,true);
  if(mode=="recover_sub") return recovery(exe,false);
  if(mode.find("pub:")==0) return pub_fault(exe,mode.substr(4));
  if(mode.find("sub:")==0) return sub_fault(exe,mode.substr(4));
  return 2;
}
