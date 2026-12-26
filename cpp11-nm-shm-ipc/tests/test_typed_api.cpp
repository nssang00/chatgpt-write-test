#include "shm_ipc/ipc.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"
#include <type_traits>
#include <vector>

namespace ipc = shm_ipc::typed;
struct Msg { uint64_t seq; uint64_t value; };
struct WrongSize { uint64_t data[5]; };

int main() {
  static_assert(!std::is_copy_constructible<ipc::Loan<Msg> >::value, "no copying");
  static_assert(!std::is_copy_constructible<ipc::Sample<Msg> >::value, "no copying");
  const std::string name = unique_channel("typed_api");
  ipc::Publisher<Msg> pub;
  ipc::Subscriber<Msg> fast, slow;
  Msg msg = {0, 123}, out = {0, 0};
  CHECK(!pub.publish(msg));
  CHECK(!fast.receive(out));
  CHECK(!pub.open(""));
  CHECK(!pub.open(name, 0));
  REQUIRE(pub.open(name, 3)); // rounded to 4, pool has 8
  CHECK(!pub.open(name));
  REQUIRE(fast.open(name));  // adopts creator's sizing
  REQUIRE(slow.open(name, 128));
  ipc::Subscriber<WrongSize> wrong;
  CHECK(!wrong.open(name));
  CHECK(!wrong.last_error().empty());
  shm_ipc::Channel admin;
  REQUIRE(admin.open(name));
  CHECK(admin.effective_options().ring_capacity == 4);
  CHECK(admin.effective_options().num_chunks == 8);
  CHECK(admin.effective_options().chunk_size == sizeof(Msg));
  CHECK(!fast.take());

  // Unpublished loans are cancelled on destruction, including moves.
  {
    auto first = pub.loan();
    REQUIRE(first);
    first->seq = 9;
    auto moved = std::move(first);
    CHECK(!first);
    REQUIRE(moved);
    CHECK(moved->seq == 9);
  }
  CHECK(admin.stats().free_chunks == 8);

  // A sample stays pinned until the final subscriber releases it.
  {
    auto loan = pub.loan();
    REQUIRE(loan);
    loan->seq = 7;
    loan->value = 88;
    const auto result = loan.publish();
    CHECK(result.accepted && result.delivered == 2);
    CHECK(!loan);
    CHECK(!loan.publish());
    auto sample = fast.take();
    REQUIRE(sample);
    auto moved = std::move(sample);
    CHECK(!sample);
    CHECK(moved->seq == 7 && moved->value == 88);
    REQUIRE(slow.receive(out));
    CHECK(out.seq == 7 && out.value == 88);
    CHECK(admin.stats().published_chunks == 1);
  }
  CHECK(admin.stats().free_chunks == 8);

  // Slow reader drops only for itself; fast reader continues.
  for (uint64_t i = 0; i < 10; ++i) {
    msg.seq = i;
    const auto result = pub.publish(msg);
    CHECK(result.accepted && result.delivered == (i < 4 ? 2u : 1u));
    REQUIRE(fast.receive(out));
    CHECK(out.seq == i && out.value == msg.value);
  }
  CHECK(slow.dropped_count() == 6);
  for (uint64_t i = 0; i < 4; ++i) {
    REQUIRE(slow.receive(out));
    CHECK(out.seq == i);
  }
  CHECK(!slow.take());

  // Pool exhaustion and automatic reclamation.
  {
    std::vector<ipc::Loan<Msg> > loans;
    for (int i = 0; i < 5; ++i) {
      loans.push_back(pub.loan());
      REQUIRE(loans.back());
    }
    CHECK(!pub.loan());
    CHECK(!pub.publish(msg));
    loans.pop_back();
    REQUIRE(pub.publish(msg));
    REQUIRE(fast.receive(out));
    REQUIRE(slow.receive(out));
  }
  CHECK(admin.stats().free_chunks == 8);

  // Close with a live sample/loan: endpoint stays alive until guard is reset.
  slow.close();
  {
    auto loan = pub.loan();
    REQUIRE(loan);
    loan->seq = 99;
    loan->value = 1;
    pub.close();
    CHECK(!pub.is_open());
    CHECK(admin.stats().active_publishers == 1);
    CHECK(loan.publish().delivered == 1);
    CHECK(admin.stats().active_publishers == 0);
  }
  {
    auto sample = fast.take();
    REQUIRE(sample);
    fast.close();
    CHECK(!fast.is_open());
    CHECK(sample->seq == 99);
    CHECK(admin.stats().active_subscribers == 1);
    sample.reset();
    CHECK(admin.stats().active_subscribers == 0);
  }
  CHECK(admin.stats().free_chunks == 8);
  REQUIRE(pub.open(name));
  CHECK(pub.publish(msg).accepted);
  CHECK(admin.stats().free_chunks == 8);
  pub.close();
  admin.close();
  shm_ipc::Channel::destroy(name);
  std::printf("test_typed_api: %s\n", g_failures ? "FAIL" : "PASS");
  return g_failures ? 1 : 0;
}
