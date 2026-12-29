#ifndef NMIPC_B9_CONNECTION_HPP
#define NMIPC_B9_CONNECTION_HPP

// B9 experimental transport primitive. One thread-affine producer and one
// thread-affine consumer, in potentially distinct processes. No shared lock,
// no owner-dependent spin loop. A connection is immutable for its lifetime:
// NEVER reset a live connection or reuse its generation's payload storage.
#include <atomic>
#include <cstdint>
#include <limits>
#include <type_traits>
#include "fault_hook.hpp"

namespace shm_ipc { namespace b9 {
static_assert(ATOMIC_LLONG_LOCK_FREE == 2 && ATOMIC_INT_LOCK_FREE == 2,
              "B9 requires native lock-free shared atomics");

struct Token {
  uint64_t serial; // nonzero, monotonically increasing for this producer
  uint32_t chunk;
  uint32_t bytes;
};
static_assert(std::is_trivially_copyable<Token>::value, "wire token must be POD");

// Counter subtraction is unsigned, so wrap at UINT64_MAX is well defined.
// Capacity must be a power of two for index wrap to remain correct.
template<uint32_t Capacity>
struct Ring {
  static_assert(Capacity > 0 && !(Capacity & (Capacity - 1)), "power of two capacity");
  alignas(64) std::atomic<uint64_t> write;
  alignas(64) std::atomic<uint64_t> read;
  Token cells[Capacity];

  void init(uint64_t start = 0) {
    write.store(start, std::memory_order_relaxed);
    read.store(start, std::memory_order_relaxed);
  }
  // Exactly one writer. A death before commit leaves the cell invisible.
  bool push(const Token& token, const char* before_commit, const char* after_commit) {
    const uint64_t w = write.load(std::memory_order_relaxed);
    const uint64_t r = read.load(std::memory_order_acquire);
    if (w - r >= Capacity) return false;
    cells[w & (Capacity - 1)] = token;
#ifdef NMIPC_TEST_FAULTS
    NMIPC_FAULT(before_commit);
#else
    (void)before_commit;
#endif
    write.store(w + 1, std::memory_order_release);
#ifdef NMIPC_TEST_FAULTS
    NMIPC_FAULT(after_commit);
#else
    (void)after_commit;
#endif
    return true;
  }
  // Two-phase consumer: pin the payload in a shared ledger BEFORE
  // committing the dequeue. Only this ring's consumer may call either.
  bool peek(Token& token) const {
    const uint64_t r = read.load(std::memory_order_relaxed);
    if (r == write.load(std::memory_order_acquire)) return false;
    token = cells[r & (Capacity - 1)];
    return true;
  }
  void consume() {
    const uint64_t r = read.load(std::memory_order_relaxed);
    read.store(r + 1, std::memory_order_release);
  }
  // Only AFTER the single writer has irreversibly exited. Cells cannot be
  // overwritten then, even while the live reader advances its read index.
  bool contains_after_writer_exit(const Token& t) const {
    const uint64_t r = read.load(std::memory_order_acquire);
    const uint64_t w = write.load(std::memory_order_acquire);
    const uint64_t n = w-r;
    if (n > Capacity) return false;
    for (uint64_t i=0; i<n; ++i) {
      const Token& x = cells[(r+i)&(Capacity-1)];
      if (x.serial==t.serial && x.chunk==t.chunk && x.bytes==t.bytes) return true;
    }
    return false;
  }
  // Exactly one reader. A death before advancing read leaves the entry
  // committed; after advancing it the entry is consumed. No reserved hole.
  bool pop(Token& token, const char* before_commit, const char* after_commit) {
    const uint64_t r = read.load(std::memory_order_relaxed);
    if (r == write.load(std::memory_order_acquire)) return false;
    token = cells[r & (Capacity - 1)];
#ifdef NMIPC_TEST_FAULTS
    NMIPC_FAULT(before_commit);
#else
    (void)before_commit;
#endif
    read.store(r + 1, std::memory_order_release);
#ifdef NMIPC_TEST_FAULTS
    NMIPC_FAULT(after_commit);
#else
    (void)after_commit;
#endif
    return true;
  }
};

// Shared data/return queues belong exclusively to this endpoint pair. This
// primitive deliberately does not own the payload or perform OS death probes.
// The caller must pin each sent payload before publishing and retain that pin
// until its matching return or confirmed receiver death. A paused receiver
// is not a dead receiver. Restart uses a NEW generation, not a queue reset.
template<uint32_t Capacity>
struct Connection {
  uint64_t publisher_generation;
  uint64_t subscriber_generation;
  Ring<Capacity> data;
  Ring<Capacity> returns;
  alignas(64) std::atomic<uint32_t> ready;

  void init(uint64_t pub, uint64_t sub, uint64_t start = 0) {
    ready.store(0, std::memory_order_relaxed);
    publisher_generation = pub;
    subscriber_generation = sub;
    data.init(start);
    returns.init(start);
    ready.store(1, std::memory_order_release);
  }
  bool matches(uint64_t pub, uint64_t sub) const {
    return ready.load(std::memory_order_acquire) == 1 &&
           publisher_generation == pub && subscriber_generation == sub;
  }
  bool send(const Token& t) { return data.push(t, "data_before_commit", "data_after_commit"); }
  bool take(Token& t) { return data.pop(t, "take_before_commit", "take_after_commit"); }
  bool release(const Token& t) { return returns.push(t, "return_before_commit", "return_after_commit"); }
  bool collect(Token& t) { return returns.pop(t, "collect_before_commit", "collect_after_commit"); }
};

// Publisher-local bounded per-connection credits. A stalled subscriber can
// retain at most Capacity pins. Reserve before send; a failed send rolls it
// back. The owning publisher validates matching returned serial AND chunk.
// This ledger is NOT persistent across publisher death; old-generation
// backing must remain pinned until all old subscribers detach.
template<uint32_t Capacity>
class Credits {
 public:
  Credits() : next_(1) { for (auto& t : pins_) t = Token{0,0,0}; }
  bool reserve(uint32_t chunk, uint32_t bytes, Token& t) {
    if (next_ == 0) return false; // prohibit serial ABA on wrap
    for (auto& pin : pins_) {
      if (pin.serial) continue;
      t = Token{next_++, chunk, bytes};
      pin = t;
      return true;
    }
    return false;
  }
  bool retire(const Token& t) {
    if (!t.serial) return false;
    for (auto& pin : pins_) {
      if (pin.serial == t.serial && pin.chunk == t.chunk && pin.bytes == t.bytes) {
        pin.serial = 0;
        return true;
      }
    }
    return false;
  }
  uint32_t outstanding() const {
    uint32_t n = 0;
    for (const auto& pin : pins_) if (pin.serial) ++n;
    return n;
  }
 private:
  Credits(const Credits&) = delete;
  Credits& operator=(const Credits&) = delete;
  Token pins_[Capacity];
  uint64_t next_;
};
}} // namespace shm_ipc::b9
#endif
