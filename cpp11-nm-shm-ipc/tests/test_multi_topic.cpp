// Multiple independent applications, each owning four publisher/subscriber
// pairs. Exact fanout, FIFO, orphan recovery and surviving-peer continuity.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <chrono>
#include <memory>
#include <vector>
#include <set>
namespace ipc = shm_ipc::typed;
using shm_ipc::Channel;
using shm_ipc::ChannelOptions;
struct Msg { uint32_t app, lane, phase, seq; uint64_t check; };
const unsigned lanes=4, batch=4, timeout=60000;
uint64_t digest(unsigned a,unsigned l,unsigned p,unsigned s) {
  return (uint64_t(a)<<40) ^ (uint64_t(l)<<32) ^ (uint64_t(p)<<8) ^ s ^ 0x82736abcULL;
}
std::string topic(const std::string& root,unsigned t) {return root+"_t"+std::to_string(t);}
std::string mark(const std::string& base,unsigned p,const std::string& kind,unsigned a=0) {
  return base+"_"+std::to_string(p)+"_"+kind+"_"+std::to_string(a);
}
bool victim(unsigned a) {return a==0 || a==1;}
unsigned topic_of(unsigned a,unsigned lane,unsigned topics) {return (a+lane)%topics;}
unsigned peers(unsigned n,unsigned topics,unsigned t,bool removed) {
  unsigned count=0;
  for(unsigned a=0;a<n;++a) if(!removed||!victim(a))
    for(unsigned l=0;l<lanes;++l) if(topic_of(a,l,topics)==t) ++count;
  return count;
}
int worker(const std::string& root,const std::string& base,unsigned id,unsigned n,
           unsigned topics,unsigned start,unsigned rounds) {
  ipc::Publisher<Msg> pub[lanes];
  ipc::Subscriber<Msg> sub[lanes];
  for(unsigned l=0;l<lanes;++l) {
    const auto name=topic(root,topic_of(id,l,topics));
    REQUIRE(pub[l].open(name,ipc::TopicOptions(32,64)));
    REQUIRE(sub[l].open(name,ipc::TopicOptions(32,64)));
  }
  write_marker(mark(base,start,"ready",id));
  for(unsigned p=start;p<rounds;++p) {
    REQUIRE(wait_for_marker(mark(base,p,"go"),timeout));
    for(unsigned s=0;s<batch;++s) {
      for(unsigned l=0;l<lanes;++l) {
        Msg m={id,l,p,s,digest(id,l,p,s)};
        auto r=pub[l].publish(m);
        REQUIRE(r.accepted && r.delivered==peers(n,topics,topic_of(id,l,topics),p==2));
      }
      sleep_ms(int((id%3)+1)); // deliberately different sender rates
    }
    write_marker(mark(base,p,"sent",id));
    if(p==1 && victim(id)) {
      REQUIRE(wait_for_marker(mark(base,p,"hold"),timeout));
      ipc::Loan<Msg> loans[lanes]; ipc::Sample<Msg> samples[lanes];
      for(unsigned l=0;l<lanes;++l) {
        loans[l]=pub[l].loan(); REQUIRE(loans[l]);
        samples[l]=sub[l].take(); REQUIRE(samples[l]);
      }
      write_marker(mark(base,p,"held",id));
      for(;;) sleep_ms(100); // parent must kill, never normal close
    }
    REQUIRE(wait_for_marker(mark(base,p,"drain"),timeout));
    for(unsigned l=0;l<lanes;++l) {
      const unsigned t=topic_of(id,l,topics);
      std::vector<unsigned> next(n*lanes,0);
      const unsigned expected=peers(n,topics,t,p==2)*batch;
      for(unsigned j=0;j<expected;++j) {
        Msg m={}; REQUIRE(sub[l].receive(m));
        REQUIRE(m.app<n && m.lane<lanes && m.phase==p && m.seq<batch);
        REQUIRE(topic_of(m.app,m.lane,topics)==t && (p!=2||!victim(m.app)));
        REQUIRE(m.check==digest(m.app,m.lane,p,m.seq));
        REQUIRE(m.seq==next[m.app*lanes+m.lane]++);
      }
      Msg extra={}; REQUIRE(!sub[l].receive(extra));
      REQUIRE(sub[l].dropped_count()==0);
      for(unsigned a=0;a<n;++a) for(unsigned k=0;k<lanes;++k)
        REQUIRE(next[a*lanes+k]==((topic_of(a,k,topics)==t && (p!=2||!victim(a)))?batch:0));
      sleep_ms(int((id%4)+1)); // different receiver rates
    }
    write_marker(mark(base,p,"done",id));
  }
  return 0;
}
struct Run {
  std::string root,base;
  unsigned topics,rounds,n;
  std::vector<ChildProcess> children;
  std::vector<std::unique_ptr<Channel>> admin;
  Run(unsigned a,unsigned t,unsigned r):root(unique_channel("multi_topic")),base(unique_flag_file("multi_topic")),topics(t),rounds(r),n(a),children(a) {}
  ~Run() {
    for(auto& c:children) {
      if(c.valid&&!c.finished){kill_child_hard(c);wait_child_timeout(c,5000,0);}
      close_child(c);
    }
    admin.clear();
    for(unsigned t=0;t<topics;++t) Channel::destroy(topic(root,t));
    for(unsigned p=0;p<rounds;++p) {
      for(const char* kind:{"go","hold","drain"}) remove_marker(mark(base,p,kind));
      for(unsigned a=0;a<n;++a) for(const char* kind:{"ready","sent","held","done"}) remove_marker(mark(base,p,kind,a));
    }
  }
};
int run(const std::string& exe,unsigned n,unsigned topics,unsigned rounds,const std::string& alternate = "") {
  REQUIRE(n>=4&&n<=64&&topics>=4&&topics<=32&&rounds>=4&&rounds<=1000);
  Run r(n,topics,rounds);
  auto begin=std::chrono::steady_clock::now();
  for(unsigned t=0;t<topics;++t) {
    r.admin.emplace_back(new Channel);
    REQUIRE(r.admin.back()->open(topic(r.root,t),ChannelOptions(32*shm_ipc::kMaxPublishers,sizeof(Msg),64,32,64)));
  }
  auto spawn=[&](unsigned a,unsigned start) {
    r.children[a]=spawn_child(!alternate.empty() && a%2 ? alternate : exe,{"child",r.root,r.base,std::to_string(a),std::to_string(n),std::to_string(topics),std::to_string(start),std::to_string(rounds)});
    return r.children[a].valid;
  };
  for(unsigned a=0;a<n;++a) REQUIRE(spawn(a,0));
  for(unsigned a=0;a<n;++a) REQUIRE(wait_for_marker(mark(r.base,0,"ready",a),timeout));
  uint64_t expected_deliveries=0;
  for(unsigned p=0;p<rounds;++p) {
    if(p==3) {
      for(unsigned a=0;a<2;++a) REQUIRE(spawn(a,p));
      for(unsigned a=0;a<2;++a) REQUIRE(wait_for_marker(mark(r.base,p,"ready",a),timeout));
    }
    write_marker(mark(r.base,p,"go"));
    for(unsigned a=0;a<n;++a) if(p!=2||!victim(a)) REQUIRE(wait_for_marker(mark(r.base,p,"sent",a),timeout));
    if(p==1) {
      write_marker(mark(r.base,p,"hold"));
      for(unsigned a=0;a<2;++a) REQUIRE(wait_for_marker(mark(r.base,p,"held",a),timeout));
      for(unsigned a=0;a<2;++a) {
        kill_child_hard(r.children[a]); int code=0;
        REQUIRE(wait_child_timeout(r.children[a],timeout,&code)&&code!=0);
        close_child(r.children[a]);
      }
      unsigned deadp=0,deads=0,loans=0;
      for(auto& admin:r.admin) {
        auto report=admin->reclaim_dead_peers();
        deadp+=report.dead_publishers; deads+=report.dead_subscribers; loans+=report.reclaimed_loaned_chunks;
      }
      REQUIRE(deadp==2*lanes&&deads==2*lanes&&loans==2*lanes);
    }
    for(unsigned t=0;t<topics;++t)
      expected_deliveries+=uint64_t(peers(n,topics,t,p==2))*peers(n,topics,t,p==1||p==2)*batch;
    write_marker(mark(r.base,p,"drain"));
    for(unsigned a=0;a<n;++a) if((p!=1&&p!=2)||!victim(a)) REQUIRE(wait_for_marker(mark(r.base,p,"done",a),timeout));
    for(auto& admin:r.admin) {
      auto s=admin->stats(); REQUIRE(s.free_chunks==32*shm_ipc::kMaxPublishers && s.loaned_chunks==0 && s.published_chunks==0);
    }
  }
  for(auto& c:r.children){int code=-1; REQUIRE(wait_child_timeout(c,timeout,&code)&&code==0);}
  for(auto& admin:r.admin) {
    auto s=admin->stats(); REQUIRE(s.active_publishers==0&&s.active_subscribers==0);
  }
  auto ms=std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now()-begin).count();
  std::printf("multi_topic apps=%u topics=%u publishers=%u subscribers=%u rounds=%u killed_apps=2 reclaimed_pub=8 reclaimed_sub=8 reclaimed_loans=8 exact_survivor_deliveries=%llu elapsed_ms=%lld PASS\n",n,topics,n*lanes,n*lanes,rounds,(unsigned long long)expected_deliveries,(long long)ms);
  return g_failures?1:0;
}
int main(int argc,char** argv) {
  if(argc==9&&std::string(argv[1])=="child")
    return worker(argv[2],argv[3],parse_int(argv[4]),parse_int(argv[5]),parse_int(argv[6]),parse_int(argv[7]),parse_int(argv[8]));
  if(argc==4||argc==5) return run(current_executable_path(argv[0]),parse_int(argv[1]),parse_int(argv[2]),parse_int(argv[3]),argc==5?argv[4]:"");
  return 2;
}
