#include <shm_ipc/ipc.hpp>
#include <chrono>
#include <cstdio>
#include <string>
#define REQUIRE(c) do {if(!(c)){std::fprintf(stderr,"line %d: %s\n",__LINE__,#c);return 1;}}while(0)
namespace ipc=shm_ipc::typed;
struct Msg { uint64_t seq; };
struct Cleanup {
  std::string topic;
  Cleanup():topic("installed_"+std::to_string(std::chrono::steady_clock::now().time_since_epoch().count())){}
  ~Cleanup(){shm_ipc::Channel::destroy(topic);}
};
int main() {
  Cleanup c;
  ipc::Publisher<Msg> pub;
  ipc::Subscriber<Msg> sub, next;
  auto closed=pub.publish(Msg{0});
  REQUIRE(!closed.accepted&&pub.last_error()=="publisher not open");
  REQUIRE(!sub.take()&&sub.last_error()=="subscriber not open");
  REQUIRE(pub.open(c.topic,ipc::TopicOptions(2,3)));
  REQUIRE(sub.open(c.topic));
  REQUIRE(!next.open(c.topic,ipc::TopicOptions(4,3)));
  REQUIRE(!next.last_error().empty());
  REQUIRE(!sub.take()&&sub.last_error().empty());
  REQUIRE(pub.publish(Msg{1}).delivered==1);
  REQUIRE(pub.publish(Msg{2}).delivered==1);
  REQUIRE(!pub.publish(Msg{3}).accepted&&pub.last_error()=="publisher capacity exhausted");
  auto held=sub.take(); REQUIRE(held&&held->seq==1);
  REQUIRE(!pub.loan()&&pub.last_error()=="publisher capacity exhausted");
  held.reset();
  REQUIRE(pub.publish(Msg{3}).delivered==1&&pub.last_error().empty());
  Msg m={}; REQUIRE(sub.receive(m)&&m.seq==2);
  REQUIRE(sub.receive(m)&&m.seq==3);
  REQUIRE(!sub.receive(m)&&sub.last_error().empty());
  sub.close();
  auto no_peer=pub.publish(Msg{4});
  REQUIRE(no_peer.accepted&&no_peer.delivered==0&&pub.last_error().empty());
  std::puts("installed C++11 API: config conflict, closed, exhaustion, empty, reuse, no-peer PASS");
  return 0;
}
