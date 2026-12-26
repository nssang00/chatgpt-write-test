// Bounded resource test:
//   * chunk pool exhaustion -> borrow returns kInvalidChunk, cancel frees
//   * oversized payload rejected
//   * bounded subscriber ring overflow -> publisher drops for that slow
//     subscriber only and clears its reader bit (no chunk leak)
//   * subscriber close with unread messages frees those chunks
//   * publisher close cancels loaned chunks
//   * zero leak at the end

#include "shm_ipc/shm_ipc.hpp"
#include "test_macros.hpp"
#include "test_util.hpp"

using namespace shm_ipc;

struct PoolMsg {
  uint32_t magic;
  uint32_t value;
  uint64_t pad;
};

static const uint32_t kPoolMagic = 0x504F4F4Cu;

int main() {
  const std::string channel = unique_channel("bounded");
  const ChannelOptions opts(8, 128, 4, 8); // 8 chunks, 128B each, ring cap 4

  Channel admin;
  REQUIRE(admin.open(channel, opts));
  Publisher pub;
  REQUIRE(pub.open(channel, opts));
  Subscriber sub;
  REQUIRE(sub.open(channel, opts));

  // ---- chunk pool exhaustion ----
  uint32_t chunks[8];
  for (int i = 0; i < 8; ++i) {
    chunks[i] = pub.borrow<PoolMsg>();
    CHECK(chunks[i] != kInvalidChunk);
  }
  CHECK(pub.borrow<PoolMsg>() == kInvalidChunk);
  Channel::Stats st = admin.stats();
  CHECK(st.loaned_chunks == 8);
  CHECK(st.free_chunks == 0);
  for (int i = 0; i < 8; ++i) pub.cancel(chunks[i]);
  st = admin.stats();
  CHECK(st.loaned_chunks == 0);
  CHECK(st.free_chunks == 8);

  // ---- oversized payload rejected ----
  CHECK(pub.borrow_sized(129) == kInvalidChunk);
  uint32_t big = pub.borrow_sized(128);
  CHECK(big != kInvalidChunk);
  pub.cancel(big);

  // ---- ring overflow (capacity 4, publish 6 while subscriber is not reading) ----
  for (uint32_t i = 0; i < 6; ++i) {
    uint32_t idx = pub.borrow<PoolMsg>();
    REQUIRE(idx != kInvalidChunk);
    PoolMsg* m = pub.payload<PoolMsg>(idx);
    REQUIRE(m != 0);
    m->magic = kPoolMagic;
    m->value = i;
    m->pad = 0;
    uint32_t delivered = 99;
    REQUIRE(pub.publish<PoolMsg>(idx, &delivered));
    if (i < 4) CHECK(delivered == 1);
    else CHECK(delivered == 0); // dropped for the full ring, chunk freed

    st = admin.stats();
    if (i < 4) {
      CHECK(st.published_chunks == i + 1);
      CHECK(st.free_chunks == 8 - (i + 1));
    } else {
      CHECK(st.published_chunks == 4);
      CHECK(st.free_chunks == 4);
    }
  }
  CHECK(sub.dropped_count() == 2);

  // Drain the 4 queued messages; each release frees its chunk.
  for (uint32_t i = 0; i < 4; ++i) {
    uint32_t idx = kInvalidChunk;
    REQUIRE(sub.dequeue(&idx));
    const PoolMsg* m = sub.payload<PoolMsg>(idx);
    REQUIRE(m != 0);
    CHECK(m->magic == kPoolMagic);
    CHECK(m->value == i);
    sub.release(idx);
  }
  uint32_t extra = kInvalidChunk;
  CHECK(!sub.dequeue(&extra));
  CHECK(sub.received_count() == 4);
  st = admin.stats();
  CHECK(st.published_chunks == 0);
  CHECK(st.free_chunks == 8);

  // Publishing works again after the overflow/drop.
  {
    uint32_t idx = pub.borrow<PoolMsg>();
    REQUIRE(idx != kInvalidChunk);
    pub.payload<PoolMsg>(idx)->value = 99;
    uint32_t delivered = 0;
    REQUIRE(pub.publish<PoolMsg>(idx, &delivered));
    CHECK(delivered == 1);
    uint32_t ridx = kInvalidChunk;
    REQUIRE(sub.dequeue(&ridx));
    CHECK(sub.payload<PoolMsg>(ridx)->value == 99);
    sub.release(ridx);
    st = admin.stats();
    CHECK(st.free_chunks == 8);
  }

  // ---- subscriber close with unread messages frees the chunks ----
  for (uint32_t i = 0; i < 2; ++i) {
    uint32_t idx = pub.borrow<PoolMsg>();
    REQUIRE(idx != kInvalidChunk);
    uint32_t delivered = 0;
    REQUIRE(pub.publish<PoolMsg>(idx, &delivered));
    CHECK(delivered == 1);
  }
  st = admin.stats();
  CHECK(st.published_chunks == 2);
  CHECK(st.free_chunks == 6);
  sub.close();
  st = admin.stats();
  CHECK(st.published_chunks == 0);
  CHECK(st.free_chunks == 8);
  CHECK(st.active_subscribers == 0);

  // ---- publisher close cancels loaned chunks ----
  for (int i = 0; i < 2; ++i) {
    CHECK(pub.borrow<PoolMsg>() != kInvalidChunk);
  }
  pub.close();
  st = admin.stats();
  CHECK(st.loaned_chunks == 0);
  CHECK(st.free_chunks == 8);
  CHECK(st.active_publishers == 0);

  admin.close();
  Channel::destroy(channel);

  if (g_failures != 0) {
    std::fprintf(stderr, "test_bounded_resources: %d failure(s)\n", g_failures);
    return 1;
  }
  std::printf("test_bounded_resources: PASS\n");
  return 0;
}
