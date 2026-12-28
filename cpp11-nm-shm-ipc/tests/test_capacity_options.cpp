// B5: independent topic capacities, exact logical FIFO depth, and reuse.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
using namespace shm_ipc;
namespace typed = shm_ipc::typed;
struct Cleanup {
  std::string name;
  Cleanup() : name(unique_channel("capacity")) {}
  ~Cleanup() { Channel::destroy(name); }
};
int independent() {
  Cleanup c;
  typed::Publisher<uint64_t> pub;
  typed::Subscriber<uint64_t> slow, fast, invalid;
  typed::Publisher<uint64_t> mismatch;
  const typed::TopicOptions options(8, 7);
  REQUIRE(slow.open(c.name, options, 3)); // subscriber first
  REQUIRE(pub.open(c.name, options));
  REQUIRE(fast.open(c.name)); // adopt configuration
  REQUIRE(!invalid.open(c.name, options, 8));
  REQUIRE(!mismatch.open(c.name, typed::TopicOptions(9, 7)));
  REQUIRE(!mismatch.open(c.name, typed::TopicOptions(8, 8)));
  REQUIRE(!mismatch.open(c.name, typed::TopicOptions(8, 6)));
  Channel admin; REQUIRE(admin.open(c.name));
  REQUIRE(admin.effective_options().publisher_chunk_limit == 8);
  REQUIRE(admin.effective_options().subscriber_queue_limit == 7);
  REQUIRE(admin.effective_options().ring_capacity == 8);
  for (uint64_t i=0;i<7;++i) {
    auto r=pub.publish(i);
    REQUIRE(r.accepted && r.delivered == (i<3 ? 2u : 1u));
  }
  auto r=pub.publish(7);
  REQUIRE(r.accepted && r.delivered==0);
  REQUIRE(slow.dropped_count()==5 && fast.dropped_count()==1);
  uint64_t v=99;
  for (uint64_t i=0;i<3;++i) { REQUIRE(slow.receive(v) && v==i); }
  REQUIRE(!slow.receive(v));
  for (uint64_t i=0;i<7;++i) { REQUIRE(fast.receive(v) && v==i); }
  REQUIRE(!fast.receive(v));
  // Multiple wraparounds at an exact, non-power-of-two depth.
  for (uint64_t j=0;j<100;++j) {
    for (uint64_t i=0;i<3;++i) REQUIRE(pub.publish(j*3+i).delivered==2);
    for (uint64_t i=0;i<3;++i) {
      REQUIRE(slow.receive(v)&&v==j*3+i);
      REQUIRE(fast.receive(v)&&v==j*3+i);
    }
  }
  REQUIRE(admin.stats().free_chunks==8*kMaxPublishers);
  slow.close(); REQUIRE(slow.open(c.name, options, 1));
  REQUIRE(pub.publish(1).delivered==2);
  REQUIRE(pub.publish(2).delivered==1);
  REQUIRE(slow.receive(v)&&v==1);
  REQUIRE(!slow.receive(v));
  REQUIRE(fast.receive(v)&&v==1);
  REQUIRE(fast.receive(v)&&v==2);
  REQUIRE(admin.stats().free_chunks==8*kMaxPublishers);
  return 0;
}
int publisher_bound(uint32_t capacity, uint32_t depth, bool defaults) {
  Cleanup c;
  typed::Publisher<uint64_t> pub, other;
  typed::Subscriber<uint64_t> sub;
  REQUIRE(defaults ? pub.open(c.name) : pub.open(c.name, typed::TopicOptions(capacity, depth)));
  REQUIRE(sub.open(c.name));
  REQUIRE(other.open(c.name));
  for(uint64_t i=0;i<capacity;++i) {
    auto r=pub.publish(i); REQUIRE(r.accepted&&r.delivered==1);
  }
  REQUIRE(!pub.loan());
  // A second publisher has its own pool even while the first is exhausted.
  auto loan=other.loan(); REQUIRE(loan); loan.reset();
  auto held=sub.take(); REQUIRE(held&&*held==0);
  REQUIRE(!pub.loan()); // queued + taken samples count against capacity
  held.reset();
  auto r=pub.publish(capacity); REQUIRE(r.accepted&&r.delivered==1);
  for(uint64_t i=1;i<=capacity;++i) {
    uint64_t v=0; REQUIRE(sub.receive(v)&&v==i);
  }
  Channel admin; REQUIRE(admin.open(c.name));
  REQUIRE(admin.stats().free_chunks==capacity*kMaxPublishers);
  return 0;
}
int main() {
  REQUIRE(independent()==0);
  REQUIRE(publisher_bound(3,7,false)==0);
  REQUIRE(publisher_bound(32,32,true)==0);
  Cleanup c;
  typed::Publisher<uint64_t> p;
  REQUIRE(!p.open(c.name,typed::TopicOptions(0,7)));
  REQUIRE(!p.open(c.name,typed::TopicOptions(8,0)));
  REQUIRE(!p.open(c.name,typed::TopicOptions(16385,7)));
  REQUIRE(!p.open(c.name,typed::TopicOptions(8,524289)));
  std::printf("B5 independent capacity / exact FIFO 1, 3, 7 / defaults 32,32 / mismatch / wrap / held sample / separate publishers: PASS\n");
  return g_failures?1:0;
}
