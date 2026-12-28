// Windows-only: verify pins really are named kernel sections, no backing
// data files are required, and repeated complete channel shutdown releases them.
#include "shm_ipc/shm_ipc.hpp"
#include "../src/name_util.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <windows.h>
using namespace shm_ipc;
struct Msg { uint64_t seq; };
bool sections(const std::string& name, bool expected) {
  for (unsigned i=0;i<kMaxPublishers;++i) {
    const std::string key=detail::shm_name_for_channel(name)+"_data_"+std::to_string(i);
    HANDLE h=::OpenFileMappingA(FILE_MAP_READ,FALSE,key.c_str());
    DWORD code=h ? ERROR_SUCCESS : ::GetLastError();
    if(h) ::CloseHandle(h);
    if(expected ? h==nullptr : (h!=nullptr || code!=ERROR_FILE_NOT_FOUND)) return false;
    char temp[MAX_PATH+1]={};
    DWORD n=::GetTempPathA(MAX_PATH,temp),session=0;
    if(n>0&&n<MAX_PATH&&::ProcessIdToSessionId(::GetCurrentProcessId(),&session)){
      for(const char* prefix: {"shm_ipc_v6b_","shm_ipc_v7b_","shm_ipc_v8b_","shm_ipc_v9b_"}) {
        const std::string path=std::string(temp)+prefix+std::to_string(session)+"_"+detail::hex64(detail::fnv1a64(key))+".dat";
        if(::GetFileAttributesA(path.c_str())!=INVALID_FILE_ATTRIBUTES) return false;
      }
    }
  }
  return true;
}
int main() {
  const auto name=unique_channel("handles_lifecycle");
  DWORD baseline=0,after=0;
  REQUIRE(::GetProcessHandleCount(::GetCurrentProcess(),&baseline));
  for(unsigned cycle=0;cycle<32;++cycle) {
    REQUIRE(sections(name,false));
    const ChannelOptions opts(256,cycle%2?4096:sizeof(Msg),16,4);
    Subscriber sub; Publisher pub;
    REQUIRE(sub.open(name,opts));
    REQUIRE(sections(name,true));
    REQUIRE(sub.stats().local_data_handles==64 && sub.stats().local_data_mappings==0);
    REQUIRE(pub.open(name,opts));
    auto idx=pub.borrow<Msg>(); REQUIRE(idx!=kInvalidChunk);
    *pub.payload<Msg>(idx)=Msg{cycle};
    REQUIRE(pub.publish<Msg>(idx));
    pub.close();
    REQUIRE(sections(name,true)); // only subscriber remains, unmapped
    REQUIRE(sub.dequeue(&idx) && sub.payload<Msg>(idx)->seq==cycle);
    sub.release(idx);
    sub.close();
    REQUIRE(sections(name,false));
    REQUIRE(Channel::destroy(name));
  }
  REQUIRE(::GetProcessHandleCount(::GetCurrentProcess(),&after));
  CHECK(after<=baseline);
  std::printf("32 lifetimes, 64 named pagefile sections each, no data files, handle count before=%lu after=%lu\n",
    static_cast<unsigned long>(baseline),static_cast<unsigned long>(after));
  return g_failures?1:0;
}
