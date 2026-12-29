// Same-topic read views are shared (B7), writers and reader lifetimes remain
// independent. Measure actual OS resource deltas as well as pointer identity.
#include "shm_ipc/shm_ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <memory>
#include <vector>
#include <thread>
#include <atomic>
#include <set>
#ifndef _WIN32
#include <dirent.h>
#endif
using namespace shm_ipc;
struct Msg { uint64_t value,check; };
unsigned resources() {
#ifdef _WIN32
  DWORD count=0; return GetProcessHandleCount(GetCurrentProcess(),&count)?count:0;
#else
  DIR* d=opendir("/proc/self/fd"); if(!d)return 0;
  unsigned n=0; while(readdir(d)) ++n; closedir(d); return n;
#endif
}
struct Cleanup {std::string name; Cleanup():name(unique_channel("ctx")){} ~Cleanup(){Channel::destroy(name);}};
int run() {
  Cleanup c;
  const ChannelOptions opt(256,sizeof(Msg),16,4);
  unsigned baseline=resources();
  unsigned opened=0, mapped=0;
  {
    Publisher p; REQUIRE(p.open(c.name,opt));
    std::vector<std::unique_ptr<Subscriber>> subs;
    for(unsigned i=0;i<16;++i) {
      subs.emplace_back(new Subscriber);
      REQUIRE(subs.back()->open(c.name,opt));
    }
    opened=resources();
    auto idx=p.borrow<Msg>(); REQUIRE(idx!=kInvalidChunk);
    *p.payload<Msg>(idx)=Msg{73,1234};
    uint32_t delivered=0;
    REQUIRE(p.publish<Msg>(idx,&delivered)&&delivered==16);
    std::set<const Msg*> addresses;
    for(auto& sub:subs){
      uint32_t got; REQUIRE(sub->dequeue(&got)&&got==idx);
      auto ptr=sub->payload<Msg>(got);
      REQUIRE(ptr&&ptr->value==73&&ptr->check==1234);
      addresses.insert(ptr);
    }
    mapped=resources();
#ifdef NMIPC_SHARED_CONTEXT
    REQUIRE(addresses.size()==1);
#else
    REQUIRE(addresses.size()==16);
#endif
    // Close publisher and every reader except one: last sample remains valid.
    p.close();
    for(unsigned i=0;i<15;++i) subs[i]->close();
    REQUIRE(subs[15]->payload<Msg>(idx)->check==1234);
    subs[15]->release(idx);
    subs[15]->close();
    std::printf("context subscribers=16 unique_read_views=%u baseline=%u open=%u mapped=%u\n",unsigned(addresses.size()),baseline,opened,mapped);
  }
  REQUIRE(resources()==baseline);
  REQUIRE(Channel::destroy(c.name));
  // Recreate with different payload size: no weak cache may pin a prior topic.
  Channel admin; REQUIRE(admin.open(c.name,ChannelOptions(256,4096,16,4)));
  admin.close();
  REQUIRE(resources()==baseline);
  return 0;
}
int threaded() {
  Cleanup c; const ChannelOptions opt(256,sizeof(Msg),16,4);
  Publisher pub; REQUIRE(pub.open(c.name,opt));
  const unsigned n=8; std::atomic<unsigned> ready(0),done(0),errors(0);
  std::atomic<bool> go(false); const Msg* ptrs[n]={}; std::vector<std::thread> threads;
  for(unsigned i=0;i<n;++i) threads.emplace_back([&,i]{
    Subscriber sub;
    if(!sub.open(c.name,opt)){++errors; ++ready; ++done; return;}
    ++ready; while(!go.load()) sleep_ms(1);
    uint32_t idx;
    if(!sub.dequeue(&idx)){++errors; ++done; return;}
    ptrs[i]=sub.payload<Msg>(idx);
    if(!ptrs[i]||ptrs[i]->check!=99) ++errors;
    // Keep all mappings/samples simultaneously alive until parent observes.
    ++done;
    while(go.load()) sleep_ms(1);
    sub.release(idx);
  });
  while(ready.load()!=n) sleep_ms(1);
  auto idx=pub.borrow<Msg>(); bool ok=idx!=kInvalidChunk;
  if(ok){*pub.payload<Msg>(idx)=Msg{1,99};uint32_t delivered=0;ok=pub.publish<Msg>(idx,&delivered)&&delivered==n;}
  go=true; while(done.load()!=n) sleep_ms(1);
  std::set<const Msg*> addresses(ptrs,ptrs+n);
  go=false; for(auto& t:threads)t.join();
  REQUIRE(ok&&errors==0);
#ifdef NMIPC_SHARED_CONTEXT
  REQUIRE(addresses.size()==1);
#else
  REQUIRE(addresses.size()==n);
#endif
  std::printf("concurrent subscriber mappings=%u PASS\n",unsigned(addresses.size()));
  return 0;
}
int main(){REQUIRE(run()==0);REQUIRE(threaded()==0);return g_failures?1:0;}
