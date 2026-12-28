// Test-only failure is injected before the OS allocation call.
// Existing messages and another publisher must survive the failed growth.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <cstring>
#ifndef _WIN32
#include <cerrno>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/statvfs.h>
#include <unistd.h>
#endif
using namespace shm_ipc;
struct Msg { uint64_t seq; char data[65528]; };
void nmipc_test_fault(const char*) {}
void inject(bool enabled) {
#ifdef _WIN32
  _putenv_s("NMIPC_FAIL_DATA_COMMIT",enabled?"1":"");
#else
  if(enabled) ::setenv("NMIPC_FAIL_DATA_COMMIT","1",1);
  else ::unsetenv("NMIPC_FAIL_DATA_COMMIT");
#endif
}
struct Cleanup {
  std::string name;
  Cleanup():name(unique_channel("commit_failure")){}
  ~Cleanup(){inject(false);Channel::destroy(name);}
};
#ifndef _WIN32
struct Filler {
  std::string name = "/" + unique_channel("reserve_test_filler");
  int fd = -1;
  bool fill() {
    struct statvfs st;
    if (::statvfs("/dev/shm",&st)!=0) return false;
    const uint64_t capacity=uint64_t(st.f_blocks)*st.f_frsize;
    const uint64_t free=uint64_t(st.f_bavail)*st.f_frsize;
    // Refuse to fill any ordinary /dev/shm. Run explicitly in an isolated
    // small tmpfs mounted in a private mount namespace.
    if (capacity > 16*1024*1024 || free < 65536) return false;
    fd=::shm_open(name.c_str(),O_CREAT|O_EXCL|O_RDWR,0600);
    if(fd<0)return false;
    return ::posix_fallocate(fd,0,static_cast<off_t>(free))==0;
  }
  void release() {
    if(fd>=0){::shm_unlink(name.c_str());::close(fd);fd=-1;}
  }
  ~Filler(){release();}
};
#endif
int main(int argc,char** argv){
  const bool real=argc==2 && std::string(argv[1])=="--real-enospc";
#ifdef _WIN32
  REQUIRE(!real);
#else
  Filler filler;
#endif
  Cleanup c;
  Channel admin;
  const ChannelOptions opt(256,sizeof(Msg),16,4);
  REQUIRE(admin.open(c.name,opt));
  typed::Publisher<Msg> p,other; typed::Subscriber<Msg> s;
  REQUIRE(p.open(c.name)&&other.open(c.name)&&s.open(c.name));
  Msg m={1,{}};
  REQUIRE(p.publish(m).delivered==1);
  {auto l=other.loan();REQUIRE(l);l.reset();}
  const auto before=admin.stats();
#ifndef _WIN32
  if(real) REQUIRE(filler.fill());
  else
#endif
    inject(true);
  m.seq=2;
  REQUIRE(!p.publish(m).accepted && !p.last_error().empty());
  std::printf("allocation failure: %s\n",p.last_error().c_str());
#ifndef _WIN32
  if(real) REQUIRE(p.last_error().find("errno "+std::to_string(ENOSPC))!=std::string::npos);
#endif
  REQUIRE(admin.stats().activated_chunks==before.activated_chunks);
  REQUIRE(admin.stats().loaned_chunks==0);
  m.seq=3; REQUIRE(other.publish(m).delivered==1);
  inject(false);
#ifndef _WIN32
  filler.release();
#endif
  m.seq=4; REQUIRE(p.publish(m).delivered==1);
  for(uint64_t expected: {1ull,3ull,4ull}){
    Msg got; REQUIRE(s.receive(got)&&got.seq==expected);
  }
  REQUIRE(admin.stats().free_chunks==opt.num_chunks);
  std::printf("%s commit failure: published sample intact, other publisher continued, retry successful, pool recovered: PASS\n",real?"real ENOSPC":"injected");
  return g_failures?1:0;
}
