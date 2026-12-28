// Test-only failure is injected before the OS allocation call.
// Existing messages and another publisher must survive the failed growth.
#include "shm_ipc/ipc.hpp"
#include "test_util.hpp"
#include "test_macros.hpp"
#include <cstring>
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
int main(){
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
  inject(true);
  m.seq=2;
  REQUIRE(!p.publish(m).accepted && !p.last_error().empty());
  REQUIRE(admin.stats().activated_chunks==before.activated_chunks);
  REQUIRE(admin.stats().loaned_chunks==0);
  m.seq=3; REQUIRE(other.publish(m).delivered==1);
  inject(false);
  m.seq=4; REQUIRE(p.publish(m).delivered==1);
  for(uint64_t expected: {1ull,3ull,4ull}){
    Msg got; REQUIRE(s.receive(got)&&got.seq==expected);
  }
  REQUIRE(admin.stats().free_chunks==opt.num_chunks);
  std::printf("injected commit failure: published sample intact, other publisher continued, retry successful, pool recovered: PASS\n");
  return g_failures?1:0;
}
