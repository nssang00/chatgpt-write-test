// Single-process functional test:
//   * basic pub/sub with two subscribers
//   * zero-copy payload read/write
//   * reader_mask reference counting (chunk freed only after last subscriber)
//   * publish with no subscribers frees chunk immediately
//   * graceful close cancels loaned chunks / frees unread chunks

#include "shm_ipc/shm_ipc.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"

#include <cstring>
#include <type_traits>

using namespace shm_ipc;

struct BasicMsg {
  uint32_t a;
  uint32_t b;
  uint64_t sum;
};

static_assert(std::is_trivially_copyable<BasicMsg>::value,
              "BasicMsg must be trivially copyable");

int main() {
  const std::string channel = unique_channel("single");
  ChannelOptions opts(16, 256, 64, 16);

  {
    Channel admin;
    REQUIRE(admin.open(channel, opts));
    CHECK(admin.is_open());
    CHECK(admin.effective_options().num_chunks == 16);
    CHECK(admin.effective_options().chunk_size == 256);
    CHECK(admin.effective_options().ring_capacity == 64);

    Publisher pub;
    REQUIRE(pub.open(channel, opts));
    Subscriber s1, s2;
    REQUIRE(s1.open(channel, opts));
    REQUIRE(s2.open(channel, opts));
    CHECK(pub.slot() != kInvalidSlot);
    CHECK(s1.slot() != s2.slot());

    Channel::Stats st = admin.stats();
    CHECK(st.active_publishers == 1);
    CHECK(st.active_subscribers == 2);
    CHECK(st.free_chunks == 16);
    CHECK(st.loaned_chunks == 0);
    CHECK(st.published_chunks == 0);

    // --- borrow / write / publish / receive ---
    uint32_t idx = pub.borrow<BasicMsg>();
    REQUIRE(idx != kInvalidChunk);
    BasicMsg* w = pub.payload<BasicMsg>(idx);
    REQUIRE(w != 0);
    w->a = 7;
    w->b = 11;
    w->sum = 18;

    st = admin.stats();
    CHECK(st.loaned_chunks == 1);
    CHECK(st.free_chunks == 15);

    uint32_t delivered = 0;
    CHECK(pub.publish<BasicMsg>(idx, &delivered));
    CHECK(delivered == 2);

    st = admin.stats();
    CHECK(st.loaned_chunks == 0);
    CHECK(st.published_chunks == 1);
    CHECK(st.free_chunks == 15);

    uint32_t r1 = kInvalidChunk, r2 = kInvalidChunk;
    REQUIRE(s1.dequeue(&r1));
    REQUIRE(s2.dequeue(&r2));
    CHECK(r1 == idx);
    CHECK(r2 == idx);
    const BasicMsg* m1 = s1.payload<BasicMsg>(r1);
    const BasicMsg* m2 = s2.payload<BasicMsg>(r2);
    REQUIRE(m1 != 0 && m2 != 0);
    CHECK(m1->a == 7 && m1->sum == 18);
    CHECK(m2->b == 11 && m2->sum == 18);
    CHECK(s1.payload_size(r1) == sizeof(BasicMsg));
    CHECK(s1.received_count() == 1);
    CHECK(s2.received_count() == 1);

    // No more messages.
    uint32_t extra = kInvalidChunk;
    CHECK(!s1.dequeue(&extra));

    // First release: chunk stays PUBLISHED because s2 still holds a bit.
    s1.release(r1);
    st = admin.stats();
    CHECK(st.published_chunks == 1);
    CHECK(st.free_chunks == 15);

    // Second release: last reader frees the chunk.
    s2.release(r2);
    st = admin.stats();
    CHECK(st.published_chunks == 0);
    CHECK(st.free_chunks == 16);

    // --- exhaustive borrow / cancel ---
    uint32_t chunks[16];
    for (int i = 0; i < 16; ++i) {
      chunks[i] = pub.borrow<BasicMsg>();
      CHECK(chunks[i] != kInvalidChunk);
    }
    CHECK(pub.borrow<BasicMsg>() == kInvalidChunk);
    st = admin.stats();
    CHECK(st.loaned_chunks == 16);
    CHECK(st.free_chunks == 0);
    for (int i = 0; i < 8; ++i) pub.cancel(chunks[i]);
    st = admin.stats();
    CHECK(st.loaned_chunks == 8);
    CHECK(st.free_chunks == 8);
    for (int i = 8; i < 16; ++i) pub.cancel(chunks[i]);
    st = admin.stats();
    CHECK(st.free_chunks == 16);

    // --- close both subscribers; publish with zero subscribers frees chunk ---
    s1.close();
    s2.close();
    st = admin.stats();
    CHECK(st.active_subscribers == 0);

    idx = pub.borrow<BasicMsg>();
    REQUIRE(idx != kInvalidChunk);
    delivered = 99;
    CHECK(pub.publish<BasicMsg>(idx, &delivered));
    CHECK(delivered == 0);
    st = admin.stats();
    CHECK(st.free_chunks == 16);
    CHECK(st.published_chunks == 0);

    // --- late subscriber only sees new messages ---
    Subscriber s3;
    REQUIRE(s3.open(channel, opts));
    idx = pub.borrow<BasicMsg>();
    REQUIRE(idx != kInvalidChunk);
    pub.payload<BasicMsg>(idx)->a = 42;
    delivered = 0;
    CHECK(pub.publish<BasicMsg>(idx, &delivered));
    CHECK(delivered == 1);
    uint32_t r3 = kInvalidChunk;
    REQUIRE(s3.dequeue(&r3));
    CHECK(s3.payload<BasicMsg>(r3)->a == 42);
    s3.release(r3);

    // --- publisher close cancels loaned chunks ---
    uint32_t loaned = pub.borrow<BasicMsg>();
    REQUIRE(loaned != kInvalidChunk);
    pub.close();
    st = admin.stats();
    CHECK(st.loaned_chunks == 0);
    CHECK(st.free_chunks == 16);
    CHECK(st.active_publishers == 0);
    s3.close();

    // --- subscriber close frees chunks with unread messages ---
    Publisher pub2;
    REQUIRE(pub2.open(channel, opts));
    Subscriber s4;
    REQUIRE(s4.open(channel, opts));
    idx = pub2.borrow<BasicMsg>();
    REQUIRE(idx != kInvalidChunk);
    delivered = 0;
    CHECK(pub2.publish<BasicMsg>(idx, &delivered));
    CHECK(delivered == 1);
    st = admin.stats();
    CHECK(st.published_chunks == 1);
    s4.close(); // never dequeued/released the message
    st = admin.stats();
    CHECK(st.published_chunks == 0);
    CHECK(st.free_chunks == 16);
    pub2.close();
  }

  REQUIRE(Channel::destroy(channel));

  if (g_failures != 0) {
    std::fprintf(stderr, "test_single_process: %d failure(s)\n", g_failures);
    return 1;
  }
  std::printf("test_single_process: PASS\n");
  return 0;
}
