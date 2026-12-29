// cpp11-nm-shm-ipc: cross-platform C++11 N:M crash-resilient zero-copy shared-memory IPC.
//
// Design overview
// ---------------
// * Shared memory layout contains NO raw pointers. Every cross-process reference
//   is a uint32_t index into the fixed chunk descriptor table or a slot index.
// * A shared control block (ShmHeader) is initialized with an atomic CAS on
//   init_state, guarded by magic + version.  Creation/attachment is serialized
//   with an OS level init lock (flock on POSIX, named mutex on Win32),
//   and the header is validated (magic + version + init_state == READY + layout)
//   before any peer touches the payload area.
// * Up to kMaxPublishers (64) publishers and kMaxSubscribers (64) subscribers
//   may be attached to one named channel at the same time.
// * Each subscriber owns a bounded ring of chunk indices. A crash-recoverable
//   channel metadata lock serializes queue and ownership updates. An in-flight
//   journal lets the next lock holder repair interrupted updates.
//   Payload access remains zero-copy and does not hold the metadata lock.
// * Chunks move FREE -> LOANED -> PUBLISHED -> FREE:
//     - LOANED:     borrowed by one publisher slot (owner token = slot+epoch).
//     - PUBLISHED:  reader_mask holds one bit per subscriber that has not yet
//                   consumed/released the chunk. The last one to clear its bit
//                   transitions the chunk back to FREE.
//     - FREE:       available for any publisher to borrow.
// * Liveness of every publisher/subscriber slot is backed by an OS-level
//   kernel-held lock (per-slot fcntl(F_SETLK) lock file on Linux, per-slot
//   named Mutex on Windows). The kernel releases it automatically when the
//   process dies (SIGKILL / TerminateProcess / crash).
// * reclaim_dead_peers() detects dead slots whose OS lock is no longer held,
//   reclaims LOANED chunks owned by a dead publisher back to FREE, clears a
//   dead subscriber's bit from every chunk's reader_mask (freeing chunks whose
//   mask reaches zero), and releases the slot for reuse. Recovery is serialized with slot reuse.

#ifndef SHM_IPC_SHM_IPC_HPP
#define SHM_IPC_SHM_IPC_HPP

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <string>
#include <type_traits>

namespace shm_ipc {

// ---------------------------------------------------------------------------
// Compile-time caps and constants (shared between all processes)
// ---------------------------------------------------------------------------
static const uint32_t kMaxPublishers = 64;
static const uint32_t kMaxSubscribers = 64;
static const uint32_t kInvalidChunk = 0xFFFFFFFFu;
static const uint32_t kInvalidSlot = 0xFFFFFFFFu;

// Chunk states
static const uint32_t kChunkFree = 0;
static const uint32_t kChunkLoaned = 1;
static const uint32_t kChunkPublished = 2;

// Endpoint slot states
static const uint32_t kSlotFree = 0;
static const uint32_t kSlotClaimed = 1;
static const uint32_t kSlotActive = 2;

// Segment init states
static const uint32_t kInitUninitialized = 0;
static const uint32_t kInitInitializing = 1;
static const uint32_t kInitReady = 2;

static const uint32_t kMagic = 0x53484D49u;  // 'SHMI'
#ifdef NMIPC_B9_BACKEND
static const uint32_t kVersion = 10u;
#elif defined(NMIPC_CAPACITY_OPTIONS)
static const uint32_t kVersion = 9u;
#elif defined(NMIPC_RESERVE_SEGMENTS)
static const uint32_t kVersion = 8u;
#elif defined(NMIPC_HANDLE_SEGMENTS)
static const uint32_t kVersion = 7u;
#elif defined(NMIPC_LAZY_SEGMENTS)
static const uint32_t kVersion = 6u;
#elif defined(NMIPC_SEGMENTED)
static const uint32_t kVersion = 5u;
#else
static const uint32_t kVersion = 4u;
#endif
static const uint32_t kOwnerNone = 0xFFFFFFFFu;

// Runtime options used when a channel segment is first created. Attachers read
// the effective values back from the shared header.
struct ChannelOptions {
  uint32_t num_chunks;    // number of fixed-size chunks in the pool
  uint32_t chunk_size;    // payload capacity of each chunk in bytes
  uint32_t ring_capacity; // per-subscriber ring capacity (must be power of 2)
  uint32_t publisher_chunk_limit; // 0: automatic; otherwise 1..num_chunks

#ifdef NMIPC_CAPACITY_OPTIONS
  uint32_t subscriber_queue_limit; // 0: use physical ring_capacity
  ChannelOptions()
      : num_chunks(512), chunk_size(4096), ring_capacity(256), publisher_chunk_limit(0), subscriber_queue_limit(0) {}
  ChannelOptions(uint32_t chunks, uint32_t bytes, uint32_t ring, uint32_t limit = 0, uint32_t queue_limit = 0)
      : num_chunks(chunks), chunk_size(bytes), ring_capacity(ring), publisher_chunk_limit(limit), subscriber_queue_limit(queue_limit) {}
#else
  ChannelOptions()
      : num_chunks(512), chunk_size(4096), ring_capacity(256), publisher_chunk_limit(0) {}
  ChannelOptions(uint32_t chunks, uint32_t bytes, uint32_t ring, uint32_t limit = 0)
      : num_chunks(chunks), chunk_size(bytes), ring_capacity(ring), publisher_chunk_limit(limit) {}
#endif
};

// ---------------------------------------------------------------------------
// Shared memory layout (POD, no raw pointers, trivially copyable members)
// ---------------------------------------------------------------------------
struct alignas(64) ShmHeader {
  std::atomic<uint64_t> magic;
  std::atomic<uint32_t> version;
  std::atomic<uint32_t> init_state;

  std::atomic<uint32_t> num_publishers;
  std::atomic<uint32_t> num_subscribers;
  std::atomic<uint32_t> num_chunks;
  std::atomic<uint32_t> chunk_size;
  std::atomic<uint32_t> ring_capacity;
  std::atomic<uint32_t> ring_mask;
  std::atomic<uint32_t> publisher_chunk_limit;
#ifdef NMIPC_CAPACITY_OPTIONS
  std::atomic<uint32_t> subscriber_queue_limit;
#endif

  std::atomic<uint64_t> total_size;
  std::atomic<uint64_t> chunk_desc_offset;
  std::atomic<uint64_t> chunk_data_offset;
  std::atomic<uint64_t> ring_meta_offset;
  std::atomic<uint64_t> ring_cells_offset;

#ifdef NMIPC_LAZY_SEGMENTS
  // Set only after the persistent slot backing has been fully created.
  // Never clear while the control segment exists; receiver caches stay valid.
  std::atomic<uint64_t> data_ready_mask;
#endif
#ifdef NMIPC_RESERVE_SEGMENTS
  // Monotonic high-water mark; only advertise chunks after backing succeeds.
  // Never reset on slot reuse: old samples can still have live readers.
  std::atomic<uint32_t> activated_chunks[kMaxPublishers];
#endif
  std::atomic<uint64_t> active_pub_mask;
  std::atomic<uint64_t> active_sub_mask;

  std::atomic<uint32_t> chunk_hint;
  std::atomic<uint32_t> pub_slot_hint;
  std::atomic<uint32_t> sub_slot_hint;
  // Metadata transaction journal. Written under the channel metadata lock;
  // dirty remains set if its owner dies. Pending operations are idempotent.
  std::atomic<uint32_t> dirty;
  std::atomic<uint32_t> pending_publish;
  std::atomic<uint32_t> pending_dequeue_slot;
  std::atomic<uint64_t> pending_dequeue_pos;
  std::atomic<uint64_t> publish_seq;
  std::atomic<uint64_t> reclaim_rounds;

  // Slot state is packed: high 32 bits = epoch (generation), low 32 bits = state.
  // Epoch is bumped on each claim; metadata lock serializes reclamation and reuse.
  // Count all non-FREE chunks by owner slot, including previous epochs.
  // Derived from descriptors after any interrupted metadata transaction.
  std::atomic<uint32_t> pub_used[kMaxPublishers];
  std::atomic<uint64_t> pub_slots[kMaxPublishers];
  std::atomic<uint64_t> sub_slots[kMaxSubscribers];
};

// Chunk descriptor. state_owner packs:
//   high 32 bits = chunk state (FREE / LOANED / PUBLISHED)
//   low  32 bits = owner token (epoch << 8 | publisher_slot) or kOwnerNone.
// State and owner are updated together under the channel metadata lock.
struct alignas(8) ChunkDesc {
  std::atomic<uint64_t> state_owner;
  std::atomic<uint64_t> reader_mask; // bit i = subscriber slot i still holds chunk
  std::atomic<uint32_t> payload_size;
  std::atomic<uint32_t> sequence;
#ifdef NMIPC_B9_BACKEND
  // Per-link generation-tagged receipt; tickets commit queued deliveries.
  std::atomic<uint64_t> receipt[kMaxSubscribers];
  std::atomic<uint64_t> publish_order;
#endif
};

// Per-subscriber bounded ring with sequence-number commit markers.
struct alignas(64) RingMeta {
  std::atomic<uint64_t> enqueue_pos;
  std::atomic<uint64_t> dequeue_pos;
  std::atomic<uint64_t> dropped;
  std::atomic<uint64_t> received;
#ifdef NMIPC_CAPACITY_OPTIONS
  std::atomic<uint32_t> depth_limit;
#endif
};

struct alignas(16) RingCell {
  std::atomic<uint64_t> seq;
  std::atomic<uint32_t> chunk_idx;
  std::atomic<uint32_t> epoch; // subscriber generation tag; stale entries are discarded
#ifdef NMIPC_B9_BACKEND
  std::atomic<uint64_t> ticket; // epoch:32 | (chunk index+1):32; zero = empty
#endif
};

namespace detail {

inline uint64_t pack_slot(uint32_t epoch, uint32_t state) {
  return (static_cast<uint64_t>(epoch) << 32) | static_cast<uint64_t>(state);
}
inline uint32_t slot_state(uint64_t v) { return static_cast<uint32_t>(v & 0xFFFFFFFFull); }
inline uint32_t slot_epoch(uint64_t v) { return static_cast<uint32_t>(v >> 32); }
inline uint32_t make_owner_token(uint32_t slot, uint32_t epoch) {
  return ((epoch & 0xFFFFFFu) << 8) | (slot & 0xFFu);
}
inline uint64_t pack_chunk(uint32_t state, uint32_t owner) {
  return (static_cast<uint64_t>(state) << 32) | static_cast<uint64_t>(owner);
}
inline uint32_t chunk_state(uint64_t v) { return static_cast<uint32_t>(v >> 32); }
inline uint32_t chunk_owner(uint64_t v) { return static_cast<uint32_t>(v & 0xFFFFFFFFull); }

} // namespace detail

// ---------------------------------------------------------------------------
// Public endpoint classes (opaque pimpl keeps OS headers out of the API)
// ---------------------------------------------------------------------------

struct ChannelImpl;
struct PublisherImpl;
struct SubscriberImpl;

class Channel {
 public:
  struct Stats {
    uint32_t free_chunks;
    uint32_t loaned_chunks;
    uint32_t published_chunks;
    uint32_t active_publishers;
    uint32_t active_subscribers;
    uint64_t total_published;
    // Diagnostic only: payload segments initialized for this topic and
    // payload mappings held by the endpoint providing this snapshot.
    // B7+: shared process-local topic read cache plus this endpoint writer;
    // do not sum snapshots from multiple endpoints in the same topic.
    uint32_t data_segments;
    uint32_t local_data_mappings;
    // Windows section handles, including unmapped pins; zero on POSIX.
    uint32_t local_data_handles;
    // Logical chunks made eligible for borrowing, not OS RSS/commit bytes.
    uint32_t activated_chunks;
    Stats()
        : free_chunks(0), loaned_chunks(0), published_chunks(0),
          active_publishers(0), active_subscribers(0), total_published(0),
          data_segments(0), local_data_mappings(0), local_data_handles(0), activated_chunks(0) {}
  };

  struct ReclaimReport {
    uint32_t dead_publishers;
    uint32_t dead_subscribers;
    uint32_t reclaimed_loaned_chunks;
    uint32_t freed_published_chunks;
    uint32_t cleared_reader_bits;
    ReclaimReport()
        : dead_publishers(0), dead_subscribers(0), reclaimed_loaned_chunks(0),
          freed_published_chunks(0), cleared_reader_bits(0) {}
  };

  Channel();
  ~Channel();
  Channel(const Channel&) = delete;
  Channel& operator=(const Channel&) = delete;

  // Create the named channel segment or attach to the existing one.
  bool open(const std::string& name,
            const ChannelOptions& options = ChannelOptions());
  void close();
  bool is_open() const;
  const std::string& name() const;
  const std::string& last_error() const;
  ChannelOptions effective_options() const;

  // Diagnostics snapshot over the chunk pool and active masks.
  Stats stats() const;

  // Reclaim resources held by crashed/killed peers (kernel-released locks).
  ReclaimReport reclaim_dead_peers();

  // Convenience helpers that temporarily attach by channel name.
  static ReclaimReport reclaim(const std::string& name);
  static bool destroy(const std::string& name);

 private:
  ChannelImpl* impl_;
};

class Publisher {
 public:
  Publisher();
  ~Publisher();
  Publisher(const Publisher&) = delete;
  Publisher& operator=(const Publisher&) = delete;

  bool open(const std::string& channel,
            const ChannelOptions& options = ChannelOptions());
  void close();
  bool is_open() const;
  const std::string& last_error() const;
  uint32_t slot() const;

  // Borrow a LOANED chunk able to hold T bytes. Returns kInvalidChunk if the
  // pool or publisher quota is exhausted, or T does not fit in one chunk.
  // static_assert enforces trivially copyable payload types.
  template <typename T>
  uint32_t borrow() {
    static_assert(std::is_trivially_copyable<T>::value,
                  "shm_ipc payload type T must be trivially copyable");
    return borrow_sized(static_cast<uint32_t>(sizeof(T)));
  }
  uint32_t borrow_sized(uint32_t payload_size);

  // Zero-copy access to the borrowed chunk's payload area.
  template <typename T>
  T* payload(uint32_t chunk_idx) {
    static_assert(std::is_trivially_copyable<T>::value,
                  "shm_ipc payload type T must be trivially copyable");
    return static_cast<T*>(payload_raw(chunk_idx));
  }
  void* payload_raw(uint32_t chunk_idx);

  // Publish a borrowed chunk to all currently active subscribers.
  // out_delivered (optional) receives how many subscriber rings got the chunk.
  // Returns false if chunk_idx is not LOANED by this publisher or too large.
  template <typename T>
  bool publish(uint32_t chunk_idx, uint32_t* out_delivered = 0) {
    static_assert(std::is_trivially_copyable<T>::value,
                  "shm_ipc payload type T must be trivially copyable");
    return publish(chunk_idx, static_cast<uint32_t>(sizeof(T)), out_delivered);
  }
  bool publish(uint32_t chunk_idx, uint32_t payload_size,
               uint32_t* out_delivered = 0);

  // Return a borrowed chunk to the pool without publishing it.
  void cancel(uint32_t chunk_idx);

  Channel::Stats stats() const;
  Channel::ReclaimReport reclaim_dead_peers();

 private:
  PublisherImpl* impl_;
};

class Subscriber {
 public:
  Subscriber();
  ~Subscriber();
  Subscriber(const Subscriber&) = delete;
  Subscriber& operator=(const Subscriber&) = delete;

  bool open(const std::string& channel,
            const ChannelOptions& options = ChannelOptions()
#ifdef NMIPC_CAPACITY_OPTIONS
            , uint32_t depth_limit = 0
#endif
            );
  void close();
  bool is_open() const;
  const std::string& last_error() const;
  uint32_t slot() const;

  // Dequeue of the next chunk index (does not wait for messages; metadata lock may contend). The chunk stays PUBLISHED
  // (and thus valid for zero-copy reads) until release() is called.
  bool dequeue(uint32_t* out_chunk_idx);

  // Zero-copy read access to a dequeued chunk's payload.
  template <typename T>
  const T* payload(uint32_t chunk_idx) const {
    static_assert(std::is_trivially_copyable<T>::value,
                  "shm_ipc payload type T must be trivially copyable");
    return static_cast<const T*>(payload_raw(chunk_idx));
  }
  const void* payload_raw(uint32_t chunk_idx) const;
  uint32_t payload_size(uint32_t chunk_idx) const;

  // Release the subscriber's reference to the chunk. The final reader to
  // release a chunk transitions it back to FREE.
  void release(uint32_t chunk_idx);

  uint64_t received_count() const;
  uint64_t dropped_count() const;
  Channel::Stats stats() const;
  Channel::ReclaimReport reclaim_dead_peers();

 private:
  SubscriberImpl* impl_;
};

} // namespace shm_ipc

#endif // SHM_IPC_SHM_IPC_HPP
