// Compare actual data section commitment/allocation, not logical capacity.
#include "shm_ipc/shm_ipc.hpp"
#include "../src/name_util.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <cstring>
#include <vector>
#ifndef _WIN32
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif
using namespace shm_ipc;
static const uint32_t bytes=65536, cap=32;
struct Cleanup {
  std::string name;
  Cleanup() : name(unique_channel("reserve_growth")) {}
  ~Cleanup() { Channel::destroy(name); }
};
uint64_t backed(const std::string& name, uint32_t slot, uint64_t size) {
  const auto key=detail::shm_name_for_channel(name)+"_data_"+std::to_string(slot);
#ifdef _WIN32
  HANDLE h=::OpenFileMappingA(FILE_MAP_READ,FALSE,key.c_str());
  if(!h) return UINT64_MAX;
  auto* p=static_cast<uint8_t*>(::MapViewOfFile(h,FILE_MAP_READ,0,0,static_cast<SIZE_T>(size)));
  if(!p){::CloseHandle(h);return UINT64_MAX;}
  uint64_t total=0,off=0;
  while(off<size){
    MEMORY_BASIC_INFORMATION info;
    if(!::VirtualQuery(p+off,&info,sizeof(info))||!info.RegionSize){total=UINT64_MAX;break;}
    const uint64_t n=uint64_t(info.RegionSize)<size-off?uint64_t(info.RegionSize):size-off;
    if(info.State==MEM_COMMIT)total+=n;
    off+=n;
  }
  ::UnmapViewOfFile(p);::CloseHandle(h);return total;
#else
  (void)size;
  int fd=::shm_open(key.c_str(),O_RDONLY,0);
  if(fd<0)return UINT64_MAX;
  struct stat st;
  int rc=::fstat(fd,&st);
  ::close(fd);
  return rc==0?uint64_t(st.st_blocks)*512:UINT64_MAX;
#endif
}
int main(){
  Cleanup c;
  const ChannelOptions opt(cap*kMaxPublishers,bytes,64,cap);
  Channel admin; Publisher pub; Subscriber sub;
  REQUIRE(admin.open(c.name,opt)&&sub.open(c.name,opt)&&pub.open(c.name,opt));
  const auto slot=pub.slot();
  const auto initial=backed(c.name,slot,uint64_t(cap)*bytes);
  REQUIRE(initial!=UINT64_MAX);
#ifdef NMIPC_RESERVE_SEGMENTS
  REQUIRE(initial==0 && admin.stats().activated_chunks==0);
#else
#ifdef _WIN32
  REQUIRE(initial==uint64_t(cap)*bytes);
#else
  REQUIRE(initial==0);
#endif
#endif
  uint64_t first_before_write=0,first_after_write=0,peak=0;
  for(uint32_t i=0;i<cap;++i){
    auto idx=pub.borrow_sized(bytes); REQUIRE(idx!=kInvalidChunk);
#ifdef NMIPC_RESERVE_SEGMENTS
    REQUIRE(admin.stats().activated_chunks==i+1);
#endif
    if(i==0) first_before_write=backed(c.name,slot,uint64_t(cap)*bytes);
    auto* p=static_cast<uint8_t*>(pub.payload_raw(idx)); REQUIRE(p);
    std::memset(p,int(i+1),bytes);
    if(i==0) first_after_write=backed(c.name,slot,uint64_t(cap)*bytes);
    uint32_t sent=0; REQUIRE(pub.publish(idx,bytes,&sent)&&sent==1);
  }
  peak=backed(c.name,slot,uint64_t(cap)*bytes);
  REQUIRE(pub.borrow_sized(bytes)==kInvalidChunk);
  uint32_t idx;
  REQUIRE(sub.dequeue(&idx));
  auto* old=static_cast<const uint8_t*>(sub.payload_raw(idx)); REQUIRE(old&&old[0]==1&&old[bytes-1]==1);
  sub.release(idx);
  auto reused=pub.borrow_sized(bytes); REQUIRE(reused!=kInvalidChunk);
  REQUIRE(reused==idx);
  pub.cancel(reused);
  for(uint32_t i=1;i<cap;++i){
    REQUIRE(sub.dequeue(&idx));
    auto* p=static_cast<const uint8_t*>(sub.payload_raw(idx));
    REQUIRE(p && p[0]==i+1 && p[bytes-1]==i+1);
    sub.release(idx);
  }
  REQUIRE(admin.stats().free_chunks==opt.num_chunks);
#ifdef NMIPC_RESERVE_SEGMENTS
  REQUIRE(first_before_write==bytes && first_after_write==bytes);
  REQUIRE(admin.stats().activated_chunks==cap);
#endif
  REQUIRE(peak==uint64_t(cap)*bytes);
  REQUIRE(backed(c.name,slot,uint64_t(cap)*bytes)==peak);
  std::printf("reserve growth: initial_backed=%llu first_loan_backed=%llu first_write_backed=%llu max_backed=%llu activated=%u physical_segments=%u; cap/reuse/FIFO: PASS\n",
      (unsigned long long)initial,(unsigned long long)first_before_write,
      (unsigned long long)first_after_write,(unsigned long long)peak,
      admin.stats().activated_chunks,admin.stats().data_segments);
  return g_failures?1:0;
}
