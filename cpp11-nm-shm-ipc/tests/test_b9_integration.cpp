// B9 public backend: actual automatic registration, OS-death reclamation,
// variable payload sizes/structures, and paused instruction boundaries.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include "../src/os_layer.hpp"
#include "../src/fault_hook.hpp"
#include <chrono>
#include <cstring>
#include <vector>
#include <thread>

using namespace shm_ipc;
namespace ipc=shm_ipc::typed;
static const uint32_t sizes[]={8,64,256,1024,4096,65536,262144,1048576};
static std::string fault_point, fault_marker;
void nmipc_test_fault(const char* p) {
  if(fault_point==p){write_marker(fault_marker);for(;;)sleep_ms(20);}
}
struct Header {uint16_t source,type;uint32_t seq;};
static_assert(sizeof(Header)==8,"wire header");
static uint16_t type_for(uint32_t n){
  for(uint16_t i=0;i<8;++i)if(sizes[i]==n)return uint16_t(i+1);
  return 0;
}
static uint8_t pattern(uint32_t id,uint32_t seq,uint32_t pos){
  return uint8_t((id*17+seq*31+pos*13+(pos>>8))&255u);
}
static void fill(void* buf,uint32_t bytes,uint32_t id,uint32_t seq){
  Header h{static_cast<uint16_t>(id),type_for(bytes),seq};std::memcpy(buf,&h,sizeof h);
  auto* b=static_cast<uint8_t*>(buf);
  for(uint32_t i=sizeof h;i<bytes;++i)b[i]=pattern(id,seq,i);
}
static bool check(const void* buf,uint32_t bytes,uint32_t id,uint32_t seq){
  if(!buf||bytes<sizeof(Header))return false;
  Header h;std::memcpy(&h,buf,sizeof h);
  if(h.source!=id||h.seq!=seq||h.type!=type_for(bytes))return false;
  auto* b=static_cast<const uint8_t*>(buf);
  for(uint32_t i=sizeof h;i<bytes;++i)if(b[i]!=pattern(id,seq,i))return false;
  return true;
}
static ChannelOptions opt(uint32_t bytes=1048576,uint32_t cap=16,uint32_t depth=64){
  return ChannelOptions(cap*kMaxPublishers,bytes,depth,cap,depth);
}
struct Fixture{
  std::string name=unique_channel("b9_api"), flag=unique_flag_file("b9_api_fault");
  Channel admin;
  ~Fixture(){admin.close();remove_marker(flag);Channel::destroy(name);}
};
struct Child{
  ChildProcess p;
  ~Child(){if(p.valid&&!p.finished){kill_child_hard(p);wait_child(p);}close_child(p);}
};
static bool send(Publisher& p,uint32_t n,uint32_t id,uint32_t seq,uint32_t& d){
  const auto idx=p.borrow_sized(n);if(idx==kInvalidChunk)return false;
  auto* x=p.payload_raw(idx);if(!x)return false;fill(x,n,id,seq);
  return p.publish(idx,n,&d);
}
static bool take(Subscriber& s,uint32_t bytes,uint32_t id,uint32_t seq){
  uint32_t idx;if(!s.dequeue(&idx))return false;
  const bool ok=s.payload_size(idx)==bytes&&check(s.payload_raw(idx),bytes,id,seq);
  s.release(idx);return ok;
}
static int mixed_worker(int argc,char** argv){
  REQUIRE(argc==7);
  const std::string name=argv[2], ready=argv[4],go=argv[5];
  const uint32_t nproc=uint32_t(parse_int(argv[6])),id=uint32_t(parse_int(argv[3]));REQUIRE(id<nproc&&nproc<=16);
  Publisher p;Subscriber s;
  REQUIRE(p.open(name,opt(1048576,16,128))&&s.open(name,opt(1048576,16,128)));
  write_marker(ready);REQUIRE(wait_for_marker(go,15000));
  uint32_t sent=0,received=0,next[16]={};
  const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(45);
  while(sent<8||received<nproc*8){
    if(sent<8){
      uint32_t d=0,n=sizes[(sent+id)%8];
      if(send(p,n,id,sent,d)){REQUIRE(d==nproc);++sent;}
    }
    uint32_t idx;
    while(s.dequeue(&idx)){
      Header h;const void* data=s.payload_raw(idx);REQUIRE(data);
      std::memcpy(&h,data,sizeof h);
      REQUIRE(h.source<nproc&&h.seq==next[h.source]&&h.seq<8);
      const uint32_t n=sizes[(h.seq+h.source)%8];
      REQUIRE(s.payload_size(idx)==n&&check(data,n,h.source,h.seq));
      ++next[h.source];++received;s.release(idx);
    }
    REQUIRE(std::chrono::steady_clock::now()<deadline);sleep_ms(int(id+1));
  }
  return 0;
}
static int mixed(const std::string& exe,uint32_t nproc){
  Fixture f;const auto options=opt(1048576,16,128);REQUIRE(f.admin.open(f.name,options));
  Child ch[16];std::string ready[16];
  struct Markers{std::string* r;~Markers(){for(uint32_t i=0;i<16;++i)if(!r[i].empty())remove_marker(r[i]);}} cleanup{ready};
  for(uint32_t i=0;i<nproc;++i){
    ready[i]=unique_flag_file("b9_mix_ready");remove_marker(ready[i]);
    ch[i].p=spawn_child(exe,{"mixed_child",f.name,std::to_string(i),ready[i],f.flag,std::to_string(nproc)});REQUIRE(ch[i].p.valid);
  }
  for(uint32_t i=0;i<nproc;++i){REQUIRE(wait_for_marker(ready[i],15000));}
  write_marker(f.flag);
  for(uint32_t i=0;i<nproc;++i){int code;REQUIRE(wait_child_timeout(ch[i].p,60000,&code)&&code==0);}
  f.admin.reclaim_dead_peers();auto st=f.admin.stats();
  CHECK(st.active_publishers==0&&st.active_subscribers==0&&st.free_chunks==options.num_chunks);
  std::printf("variable message 8B..1MiB: %u processes each pub+sub, %u sends, %u validated deliveries\n",nproc,nproc*8,nproc*nproc*8);
  return g_failures?1:0;
}
template<size_t N> struct Blob{uint8_t bytes[N];};
struct Status{uint32_t value,flag;};
struct Command{uint64_t seq;uint8_t args[56];};
static int typed_multi(){
  Fixture f;const std::string a=f.name+"_status",b=f.name+"_cmd",c=f.name+"_blob";
  struct Clean{std::string a,b,c;~Clean(){Channel::destroy(a);Channel::destroy(b);Channel::destroy(c);}} clean{a,b,c};
  // Keep all endpoints open at the same time inside one application.
  ipc::Publisher<Status> pa;ipc::Subscriber<Status> sa;
  ipc::Publisher<Command> pb;ipc::Subscriber<Command> sb;
  ipc::Publisher<Blob<4096>> pc;ipc::Subscriber<Blob<4096>> sc;
  const ipc::TopicOptions o(4,8);
  REQUIRE(pa.open(a,o)&&sa.open(a)&&pb.open(b,o)&&sb.open(b)&&pc.open(c,o)&&sc.open(c));
  for(uint32_t i=0;i<100;++i){
    Status x{i,42};Command y{};y.seq=i;std::memset(y.args,int(i),sizeof y.args);
    Blob<4096> z{};std::memset(z.bytes,int(i),sizeof z.bytes);
    REQUIRE(pa.publish(x).delivered==1&&pb.publish(y).delivered==1&&pc.publish(z).delivered==1);
    Status xx{};Command yy{};Blob<4096> zz{};
    REQUIRE(sa.receive(xx)&&sb.receive(yy)&&sc.receive(zz));
    REQUIRE(std::memcmp(&x,&xx,sizeof x)==0&&std::memcmp(&y,&yy,sizeof y)==0&&std::memcmp(&z,&zz,sizeof z)==0);
  }
  return 0;
}
static int fault_worker(int argc,char** argv){
  REQUIRE(argc==6);
  const std::string name=argv[2],role=argv[3];fault_point=argv[4];fault_marker=argv[5];
  if(role=="pub"){
    Publisher p;REQUIRE(p.open(name,opt()));
    uint32_t idx=p.borrow_sized(1048576);REQUIRE(idx!=kInvalidChunk);
    auto* x=p.payload_raw(idx);REQUIRE(x);
    // Simulate a process dying half-way through writing a large message.
    fill(x,524288,7,1);NMIPC_FAULT("b9_payload_half");
    fill(x,1048576,7,1);REQUIRE(p.publish(idx,1048576));
    p.close();
  } else if(role=="sub"){
    Subscriber s;REQUIRE(s.open(name,opt()));
    if(fault_point=="b9_sub_unadvertised"){s.close();return 0;}
    write_marker(fault_marker+".ready");
    const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(20);
    uint32_t idx;
    while(!s.dequeue(&idx)){REQUIRE(std::chrono::steady_clock::now()<deadline);sleep_ms(1);}
    REQUIRE(check(s.payload_raw(idx),s.payload_size(idx),8,1));
    s.release(idx);s.close();
  } else if(role=="init"){
    os::InitLock l;std::string err;REQUIRE(l.lock(name,&err));
    NMIPC_FAULT("b9_init_held");
  } else if(role=="recover"){
    Channel c;REQUIRE(c.open(name,opt()));c.reclaim_dead_peers();
  } else return 2;
  return 0;
}
static bool pause(Child& c,Fixture& f,const std::string& exe,const std::string& role,const std::string& point){
  remove_marker(f.flag);remove_marker(f.flag+".ready");
  c.p=spawn_child(exe,{"fault_child",f.name,role,point,f.flag});return c.p.valid;
}
static bool kill_confirm(Child& c){
  kill_child_hard(c.p);int code;return wait_child_timeout(c.p,10000,&code)&&code!=0;
}
static bool progress(Publisher& p,Subscriber& s,uint32_t loops){
  for(uint32_t i=0;i<loops;++i){
    uint32_t d,n=sizes[i%8];if(!send(p,n,99,i,d)||!d||!take(s,n,99,i))return false;
  }return true;
}
static int fault_case(const std::string& exe,const std::string& role,const std::string& point){
  Fixture f;REQUIRE(f.admin.open(f.name,opt()));
  struct ExtraMarker{std::string n;~ExtraMarker(){remove_marker(n+".ready");}} extra{f.flag};
  Publisher healthy;Subscriber sub;REQUIRE(healthy.open(f.name,opt())&&sub.open(f.name,opt()));
  Child victim;REQUIRE(pause(victim,f,exe,role,point));
  if(role=="sub"&&point!="b9_sub_claimed"&&point!="b9_sub_unadvertised"){
    REQUIRE(wait_for_marker(f.flag+".ready",10000));
    uint32_t d;REQUIRE(send(healthy,1048576,8,1,d)&&d==2);
    REQUIRE(take(sub,1048576,8,1));
  }
  REQUIRE(wait_for_marker(f.flag,10000));
  // Only the exact commit boundary exposes the old publisher's payload.
  if(role=="pub"&&(point=="b9_after_ticket"||point=="b9_pub_retired"))
    REQUIRE(take(sub,1048576,7,1));
  REQUIRE(progress(healthy,sub,32)); // paused live peer must not block
  REQUIRE(kill_confirm(victim));f.admin.reclaim_dead_peers();
  REQUIRE(progress(healthy,sub,32));
  // Slot generations and new registration must not require topic destruction.
  Publisher replacement;Subscriber second;
  REQUIRE(replacement.open(f.name,opt())&&second.open(f.name,opt()));
  uint32_t d;REQUIRE(send(replacement,1048576,12,1,d)&&d==2);
  REQUIRE(take(sub,1048576,12,1)&&take(second,1048576,12,1));
  replacement.close();second.close();healthy.close();sub.close();
  f.admin.reclaim_dead_peers();auto st=f.admin.stats();
  CHECK(st.active_publishers==0&&st.active_subscribers==0&&st.free_chunks==opt().num_chunks);
  return g_failures?1:0;
}
static int hung_init(const std::string& exe){
  Fixture f;REQUIRE(f.admin.open(f.name,opt(4096)));
  Publisher p;Subscriber s;REQUIRE(p.open(f.name,opt(4096))&&s.open(f.name,opt(4096)));
  Child c;REQUIRE(pause(c,f,exe,"init","b9_init_held"));REQUIRE(wait_for_marker(f.flag,10000));
  uint32_t d;
  for(uint32_t i=0;i<100;++i){REQUIRE(send(p,4096,99,i,d)&&d==1);REQUIRE(take(s,4096,99,i));}
  Publisher next;REQUIRE(!next.open(f.name,opt(4096)));REQUIRE(!next.last_error().empty());
  REQUIRE(kill_confirm(c));REQUIRE(next.open(f.name,opt(4096)));
  REQUIRE(send(next,4096,99,100,d)&&d==1);REQUIRE(take(s,4096,99,100));
  return 0;
}
static int repair_fault(const std::string& exe,const std::string& point){
  Fixture f;REQUIRE(f.admin.open(f.name,opt()));
  Publisher healthy;Subscriber s;REQUIRE(healthy.open(f.name,opt())&&s.open(f.name,opt()));
  Child victim;
  if(point=="b9_reclaim_pin"){
    REQUIRE(pause(victim,f,exe,"sub","b9_held_after_dequeue"));
    REQUIRE(wait_for_marker(f.flag+".ready",10000));
    uint32_t d;REQUIRE(send(healthy,64,8,1,d)&&d==2);REQUIRE(take(s,64,8,1));
  } else REQUIRE(pause(victim,f,exe,"pub","b9_pin_reserved"));
  REQUIRE(wait_for_marker(f.flag,10000));REQUIRE(kill_confirm(victim));
  Child repair;REQUIRE(pause(repair,f,exe,"recover",point));
  REQUIRE(wait_for_marker(f.flag,10000));REQUIRE(progress(healthy,s,16));
  REQUIRE(kill_confirm(repair));f.admin.reclaim_dead_peers();
  REQUIRE(progress(healthy,s,16));healthy.close();s.close();f.admin.reclaim_dead_peers();
  CHECK(f.admin.stats().free_chunks==opt().num_chunks);
  remove_marker(f.flag+".ready");
  return g_failures?1:0;
}

static int partial(const std::string& exe){
  Fixture f;REQUIRE(f.admin.open(f.name,opt()));
  Subscriber first,second;Publisher p;
  REQUIRE(first.open(f.name,opt())&&second.open(f.name,opt())&&p.open(f.name,opt()));
  Child victim;REQUIRE(pause(victim,f,exe,"pub","b9_after_ticket"));
  REQUIRE(wait_for_marker(f.flag,10000));REQUIRE(kill_confirm(victim));
  f.admin.reclaim_dead_peers();
  REQUIRE(first.slot()<second.slot());REQUIRE(take(first,1048576,7,1));
  uint32_t idx;CHECK(!second.dequeue(&idx));
  uint32_t d;REQUIRE(send(p,1048576,99,2,d)&&d==2);
  REQUIRE(take(first,1048576,99,2)&&take(second,1048576,99,2));
  f.admin.reclaim_dead_peers();CHECK(f.admin.stats().free_chunks==opt().num_chunks);
  return g_failures?1:0;
}
static int automatic(const std::string& exe){
  Fixture f;REQUIRE(f.admin.open(f.name,opt()));
  Publisher p;Subscriber s;REQUIRE(p.open(f.name,opt())&&s.open(f.name,opt()));
  Child victim;REQUIRE(pause(victim,f,exe,"pub","b9_loaned"));
  REQUIRE(wait_for_marker(f.flag,10000));REQUIRE(kill_confirm(victim));
  REQUIRE(f.admin.stats().loaned_chunks==1);
  REQUIRE(progress(p,s,300)); // no administrator reclaim call
  auto st=f.admin.stats();CHECK(st.active_publishers==1&&st.loaned_chunks==0&&st.free_chunks==opt().num_chunks);
  return g_failures?1:0;
}
int main(int argc,char** argv){
  if(argc>1&&std::strcmp(argv[1],"mixed_child")==0)return mixed_worker(argc,argv);
  if(argc>1&&std::strcmp(argv[1],"fault_child")==0)return fault_worker(argc,argv);
  REQUIRE(argc==2);const std::string mode=argv[1],exe=current_executable_path(argv[0]);
  if(mode=="mixed")return mixed(exe,4);
  if(mode=="mixed16")return mixed(exe,16);
  if(mode=="typed")return typed_multi();
  if(mode=="hung_init")return hung_init(exe);
  if(mode=="partial")return partial(exe);
  if(mode=="automatic")return automatic(exe);
  if(mode.find("repair:")==0)return repair_fault(exe,mode.substr(7));
  if(mode.find("pub:")==0)return fault_case(exe,"pub",mode.substr(4));
  if(mode.find("sub:")==0)return fault_case(exe,"sub",mode.substr(4));
  return 2;
}
