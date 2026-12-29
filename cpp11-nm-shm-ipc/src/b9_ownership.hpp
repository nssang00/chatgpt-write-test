#ifndef NMIPC_B9_OWNERSHIP_HPP
#define NMIPC_B9_OWNERSHIP_HPP
#include "b9_connection.hpp"

namespace shm_ipc { namespace b9 {

// Generation-scoped publisher-owned pool and shared reference ledger.
// Exactly one writer, one consumer per link; a retired generation is never
// reinitialized while any reader or reclaimer can access it. OS lifetime /
// discovery must retain the mapping and authorize *_after_exit calls.
// No shared owner-dependent lock, including the recovery operations.
template<class Payload, uint32_t Chunks, uint32_t Readers, uint32_t Depth>
struct Ownership {
  static_assert(std::is_trivially_copyable<Payload>::value, "shared payload");
  static_assert(Readers > 0 && Chunks > uint64_t(Readers)*Depth,
                "reserve at least one writer chunk beyond all reader credits");
  static_assert(sizeof(Payload) <= UINT32_MAX, "payload too large");
  enum : uint64_t { Loaned=1, Sealed=2, Queued=1, Held=2, Returned=3 };
  static const uint64_t MaxSerial = UINT64_MAX >> 2;
  struct Chunk {
    std::atomic<uint64_t> phase; // serial + state; zero means free
    std::atomic<uint64_t> pins[Readers]; // serial + reference state
    Payload payload;
  };
  struct Link {
    Connection<Depth> connection;
    std::atomic<uint32_t> closed;
  };
  Chunk chunks[Chunks];
  Link links[Readers];
  std::atomic<uint32_t> publisher_retired;
  std::atomic<uint32_t> ready;
  uint64_t generation; // immutable after ready
  uint64_t next_serial; // publisher only
  static uint64_t pack(uint64_t serial, uint64_t state) { return (serial<<2)|state; }
  static uint64_t serial_of(uint64_t x) { return x>>2; }
  static uint64_t state_of(uint64_t x) { return x&3; }
  static bool pinned(uint64_t x) { return state_of(x)==Queued || state_of(x)==Held; }
  static bool valid(const Token& t) {
    return t.serial && t.serial<=MaxSerial && t.chunk<Chunks && t.bytes==sizeof(Payload);
  }
  void init(uint64_t pub, uint64_t sub_base) {
    ready.store(0,std::memory_order_relaxed);
    generation=pub; next_serial=1;
    publisher_retired.store(0,std::memory_order_relaxed);
    for(auto& c:chunks) {
      c.phase.store(0,std::memory_order_relaxed);
      for(auto& pin:c.pins) pin.store(0,std::memory_order_relaxed);
    }
    for(uint32_t s=0;s<Readers;++s) {
      links[s].connection.init(pub,sub_base+s);
      links[s].closed.store(0,std::memory_order_relaxed);
    }
    ready.store(1,std::memory_order_release);
  }
  bool matches(uint64_t pub,uint32_t s,uint64_t sub) const {
    return s<Readers && ready.load(std::memory_order_acquire)==1 &&
      generation==pub && links[s].connection.matches(pub,sub);
  }
  uint32_t outstanding(uint32_t s) const {
    if(s>=Readers) return 0;
    uint32_t count=0;
    for(const auto& c:chunks) if(pinned(c.pins[s].load(std::memory_order_acquire))) ++count;
    return count;
  }
  bool has_pins(const Chunk& c) const {
    for(const auto& pin:c.pins) if(pinned(pin.load(std::memory_order_acquire))) return true;
    return false;
  }
  // Publisher only, or a reclaimer only after irreversible publisher exit.
  // Ref state, not the lossy return notification, is authoritative.
  void free_sealed() {
    for(auto& c:chunks) {
      uint64_t p=c.phase.load(std::memory_order_acquire);
      if(state_of(p)==Sealed && !has_pins(c))
        c.phase.compare_exchange_strong(p,0,std::memory_order_acq_rel);
    }
  }
  void drain_returns() {
    for(auto& l:links) {
      Token t;
      // Bounded even against a continuously releasing consumer.
      for(uint32_t i=0;i<Depth && l.connection.collect(t);++i) {}
    }
  }
  // Publisher allows one outstanding unpublished loan, preserving headroom.
  Payload* borrow(Token& t) {
    if(publisher_retired.load(std::memory_order_acquire) || next_serial>MaxSerial) return nullptr;
    drain_returns();
    free_sealed();
    for(const auto& c:chunks)
      if(state_of(c.phase.load(std::memory_order_acquire))==Loaned) return nullptr;
    for(uint32_t i=0;i<Chunks;++i) {
      auto& c=chunks[i];
      if(c.phase.load(std::memory_order_acquire)!=0) continue;
      // No queued/held reference can exist when phase is free. Late
      // notifications carry a different serial and cannot clear a new pin.
      for(auto& pin:c.pins) pin.store(0,std::memory_order_relaxed);
      t=Token{next_serial++,i,static_cast<uint32_t>(sizeof(Payload))};
      c.phase.store(pack(t.serial,Loaned),std::memory_order_release);
      NMIPC_FAULT("owner_loan");
      return &c.payload;
    }
    return nullptr;
  }
  bool cancel(const Token& t) {
    if(!valid(t)) return false;
    uint64_t p=pack(t.serial,Loaned);
    return chunks[t.chunk].phase.compare_exchange_strong(p,0,std::memory_order_acq_rel);
  }
  bool publish(const Token& t,uint32_t& delivered) {
    delivered=0;
    if(!valid(t) || publisher_retired.load(std::memory_order_acquire)) return false;
    auto& c=chunks[t.chunk];
    uint64_t p=pack(t.serial,Loaned);
    if(!c.phase.compare_exchange_strong(p,pack(t.serial,Sealed),std::memory_order_acq_rel)) return false;
    NMIPC_FAULT("owner_sealed");
    for(uint32_t s=0;s<Readers;++s) {
      auto& l=links[s];
      if(l.closed.load(std::memory_order_acquire) || outstanding(s)>=Depth) continue;
      uint64_t q=pack(t.serial,Queued);
      c.pins[s].store(q,std::memory_order_release);
      NMIPC_FAULT("owner_pin_reserved");
      // Death recovery can close the link concurrently. Once closed,
      // no live consumer is allowed; a late reservation is rolled back.
      if(l.closed.load(std::memory_order_acquire) || !l.connection.send(t))
        c.pins[s].compare_exchange_strong(q,0,std::memory_order_acq_rel);
      else ++delivered;
    }
    free_sealed();
    return true;
  }
  // Receiver records Held before advancing the data read cursor. If killed
  // between those operations, recovery sees the pin even if data is consumed.
  const Payload* take(uint32_t s,Token& t) {
    if(s>=Readers || links[s].closed.load(std::memory_order_acquire)) return nullptr;
    auto& l=links[s];
    for(uint32_t i=0;i<Depth;++i) {
      if(!l.connection.data.peek(t)) return nullptr;
      if(valid(t)) {
        auto& c=chunks[t.chunk];
        uint64_t q=pack(t.serial,Queued);
        if(c.phase.load(std::memory_order_acquire)==pack(t.serial,Sealed) &&
           c.pins[s].compare_exchange_strong(q,pack(t.serial,Held),std::memory_order_acq_rel)) {
          NMIPC_FAULT("owner_held_before_dequeue");
          l.connection.data.consume();
          NMIPC_FAULT("owner_held_after_dequeue");
          return &c.payload;
        }
      }
      l.connection.data.consume(); // stale token (never accesses payload)
    }
    return nullptr;
  }
  // After Held->Returned the caller MUST NOT access the sample. Even if
  // death/hang occurs before enqueueing the return, the publisher may reuse it.
  // Notifications are best-effort: ledger is the source of truth.
  bool release(uint32_t s,const Token& t) {
    if(s>=Readers || !valid(t)) return false;
    uint64_t h=pack(t.serial,Held);
    if(!chunks[t.chunk].pins[s].compare_exchange_strong(h,pack(t.serial,Returned),
            std::memory_order_acq_rel)) return false;
    NMIPC_FAULT("owner_returned");
    (void)links[s].connection.release(t);
    return true;
  }
  // Caller has acquired authoritative proof this exact subscriber generation
  // cannot run again (OS-confirmed death or cooperative detached endpoint).
  // The link is permanently closed; a replacement requires NEW generation.
  void reclaim_subscriber_after_exit(uint32_t s) {
    if(s>=Readers) return;
    links[s].closed.store(1,std::memory_order_release);
    NMIPC_FAULT("owner_sub_closed");
    for(auto& c:chunks) {
      uint64_t p=c.pins[s].load(std::memory_order_acquire);
      if(p && c.pins[s].compare_exchange_strong(p,0,std::memory_order_acq_rel)) {
        NMIPC_FAULT("owner_sub_pin_cleared");
      }
    }
    // Do not alter phase here: live publisher exclusively owns it.
    // If it is also dead, repeat publisher recovery after this operation.
  }
  // Caller proves this exact publisher generation has irrevocably stopped.
  // Writer never overwrites ring cells again; live readers may still dequeue
  // or release. Queue reservation without visible tail commit is orphaned.
  // CAS preserves Held if a live reader acquired it during recovery.
  void reclaim_publisher_after_exit() {
    publisher_retired.store(1,std::memory_order_release);
    NMIPC_FAULT("owner_pub_retired");
    for(uint32_t i=0;i<Chunks;++i) {
      auto& c=chunks[i];
      uint64_t p=c.phase.load(std::memory_order_acquire);
      if(state_of(p)==Loaned) {
        c.phase.compare_exchange_strong(p,0,std::memory_order_acq_rel);
        continue;
      }
      if(state_of(p)!=Sealed) continue;
      Token t{serial_of(p),i,static_cast<uint32_t>(sizeof(Payload))};
      for(uint32_t s=0;s<Readers;++s) {
        uint64_t q=pack(t.serial,Queued);
        if(links[s].closed.load(std::memory_order_acquire) ||
           !links[s].connection.data.contains_after_writer_exit(t))
          if(c.pins[s].compare_exchange_strong(q,0,std::memory_order_acq_rel)) {
            NMIPC_FAULT("owner_pub_orphan_cleared");
          }
      }
    }
    free_sealed();
  }
  uint32_t free_count() const {
    uint32_t n=0;
    for(const auto& c:chunks) if(c.phase.load(std::memory_order_acquire)==0) ++n;
    return n;
  }
  // Safe only after the publisher retired and all logical pins are gone.
  // OS mappings still must be kept alive until every old endpoint detaches.
  bool references_drained() const {
    if(!publisher_retired.load(std::memory_order_acquire)) return false;
    for(const auto& c:chunks)
      if(c.phase.load(std::memory_order_acquire)!=0 || has_pins(c)) return false;
    return true;
  }
};
}} // namespace shm_ipc::b9
#endif
