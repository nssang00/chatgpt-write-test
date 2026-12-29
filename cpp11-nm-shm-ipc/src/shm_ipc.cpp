// Core implementation of cpp11-nm-shm-ipc.
//
// See include/shm_ipc/shm_ipc.hpp for the design overview.

#include "shm_ipc/shm_ipc.hpp"

#include "name_util.hpp"
#include "os_layer.hpp"

#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <mutex>
#include <memory>
#include <new>
#include <exception>
#ifdef __linux__
#include <pthread.h>
#include <cerrno>
#endif

#include "fault_hook.hpp"

namespace shm_ipc {

static_assert(kMaxPublishers == 64 && kMaxSubscribers == 64,
              "reader_mask / active masks are 64-bit, so caps must be 64");
static_assert(ATOMIC_LLONG_LOCK_FREE == 2,
              "64-bit atomics must be lock-free for cross-process shared memory");
static_assert(ATOMIC_INT_LOCK_FREE == 2,
              "32-bit atomics must be lock-free for cross-process shared memory");

namespace {

const std::memory_order kSC = std::memory_order_seq_cst;

inline uint64_t align_up(uint64_t v, uint64_t a) {
  return ((v + a - 1) / a) * a;
}

struct Layout {
  uint64_t chunk_desc_offset;
  uint64_t chunk_data_offset;
  uint64_t ring_meta_offset;
  uint64_t ring_cells_offset;
  uint64_t total_size;
};

uint64_t chunk_stride(uint32_t chunk_size) { return align_up(chunk_size, 64); }

Layout compute_layout(const ChannelOptions& o) {
  Layout l;
  uint64_t off = align_up(sizeof(ShmHeader), 64);
#if defined(__linux__) && !defined(NMIPC_B9_BACKEND)
  off = align_up(off + sizeof(pthread_mutex_t), 64);
#endif
  l.chunk_desc_offset = off;
  off = align_up(off + static_cast<uint64_t>(o.num_chunks) * sizeof(ChunkDesc), 64);
  l.chunk_data_offset = off;
#ifndef NMIPC_SEGMENTED
  off = align_up(off + static_cast<uint64_t>(o.num_chunks) * chunk_stride(o.chunk_size), 64);
#endif
  l.ring_meta_offset = off;
  off = align_up(off + static_cast<uint64_t>(kMaxSubscribers) * sizeof(RingMeta), 64);
  l.ring_cells_offset = off;
  off = align_up(off + static_cast<uint64_t>(kMaxSubscribers) *
                          static_cast<uint64_t>(o.ring_capacity) * sizeof(RingCell),
                 64);
  l.total_size = off;
  return l;
}

bool valid_options(const ChannelOptions& o) {
  if (o.num_chunks == 0 || o.num_chunks > (1u << 20)) return false;
#ifdef NMIPC_SEGMENTED
  if (o.num_chunks < kMaxPublishers || o.num_chunks % kMaxPublishers != 0) return false;
  if (o.publisher_chunk_limit > o.num_chunks / kMaxPublishers) return false;
  if (uint64_t(o.num_chunks) * chunk_stride(o.chunk_size) > (1ull << 31)) return false;
#endif
  if (o.publisher_chunk_limit > o.num_chunks) return false;
  if (o.chunk_size < 8 || o.chunk_size > (1u << 20)) return false;
  if (o.ring_capacity < 2 || o.ring_capacity > (1u << 20)) return false;
  if ((o.ring_capacity & (o.ring_capacity - 1)) != 0) return false;
#ifdef NMIPC_CAPACITY_OPTIONS
  if (o.subscriber_queue_limit > o.ring_capacity) return false;
#endif
  return true;
}

uint32_t popcount64(uint64_t v) {
  uint32_t c = 0;
  while (v) {
    v &= (v - 1);
    ++c;
  }
  return c;
}

// ---------------------------------------------------------------------------
// Process-local registry of endpoint slots owned by this process.
// Needed so reclaim_dead_peers() never mistakes this process's own live slots
// for dead ones (POSIX F_GETLK does not report locks held by the calling
// process, and a Win32 mutex wait from the owning thread is not a liveness
// probe either).
// ---------------------------------------------------------------------------
// Same named channel also needs process-local exclusion because POSIX record
// locks belong to a process, not a thread. Weak entries do not retain locks.
std::shared_ptr<std::mutex> local_lock_for(const std::string& name) {
  static std::mutex map_lock;
  static std::map<std::string, std::weak_ptr<std::mutex> > locks;
  std::lock_guard<std::mutex> guard(map_lock);
  for (auto it = locks.begin(); it != locks.end();) {
    if (it->second.expired()) it = locks.erase(it);
    else ++it;
  }
  auto result = locks[name].lock();
  if (!result) {
    result = std::make_shared<std::mutex>();
    locks[name] = result;
  }
  return result;
}

struct OwnedMasks {
  uint64_t pub_mask;
  uint64_t sub_mask;
  OwnedMasks() : pub_mask(0), sub_mask(0) {}
};

std::mutex& registry_mutex() {
  static std::mutex m;
  return m;
}

std::map<std::string, OwnedMasks>& registry_map() {
  static std::map<std::string, OwnedMasks> m;
  return m;
}

#ifndef NMIPC_B9_BACKEND
void registry_add(const std::string& channel, bool is_pub, uint32_t slot) {
  std::lock_guard<std::mutex> guard(registry_mutex());
  OwnedMasks& m = registry_map()[channel];
  if (is_pub) m.pub_mask |= (1ULL << slot);
  else m.sub_mask |= (1ULL << slot);
}

void registry_remove(const std::string& channel, bool is_pub, uint32_t slot) {
  std::lock_guard<std::mutex> guard(registry_mutex());
  std::map<std::string, OwnedMasks>::iterator it = registry_map().find(channel);
  if (it == registry_map().end()) return;
  if (is_pub) it->second.pub_mask &= ~(1ULL << slot);
  else it->second.sub_mask &= ~(1ULL << slot);
  if (it->second.pub_mask == 0 && it->second.sub_mask == 0) registry_map().erase(it);
}

uint64_t registry_pub_mask(const std::string& channel) {
  std::lock_guard<std::mutex> guard(registry_mutex());
  std::map<std::string, OwnedMasks>::iterator it = registry_map().find(channel);
  return it == registry_map().end() ? 0 : it->second.pub_mask;
}

uint64_t registry_sub_mask(const std::string& channel) {
  std::lock_guard<std::mutex> guard(registry_mutex());
  std::map<std::string, OwnedMasks>::iterator it = registry_map().find(channel);
  return it == registry_map().end() ? 0 : it->second.sub_mask;
}

#endif // !NMIPC_B9_BACKEND
} // namespace

#ifdef NMIPC_SHARED_CONTEXT
namespace {
// Process-local cache of read-only payload mappings and Windows section pins.
// No publisher writer view, queue, slot, or crash-journal state is shared here.
struct ReaderCache {
  std::mutex mutex;
  os::SharedMemory data[kMaxPublishers];
  const uint64_t size;
#ifdef _WIN32
  bool pinned = false;
#endif
  explicit ReaderCache(uint64_t bytes) : size(bytes) {}
};

std::shared_ptr<ReaderCache> reader_cache_for(const std::string& name, uint64_t size) {
  static std::mutex registry_lock;
  static std::map<std::string, std::weak_ptr<ReaderCache>> registry;
  std::lock_guard<std::mutex> lock(registry_lock);
  for (auto it = registry.begin(); it != registry.end();) {
    if (it->second.expired()) it = registry.erase(it);
    else ++it;
  }
  auto cache = registry[name].lock();
  if (cache && cache->size != size) return {};
  if (!cache) {
    cache = std::make_shared<ReaderCache>(size);
    registry[name] = cache;
  }
  return cache;
}
} // namespace
#endif

// ---------------------------------------------------------------------------
// ChannelImpl
// ---------------------------------------------------------------------------
struct ChannelImpl {
  std::string name;
  std::string last_error;
  ChannelOptions options;
  Layout layout;
  os::SharedMemory seg;
#ifdef NMIPC_SEGMENTED
  // B1 pins every data segment. B2 caches only data actually received,
  // while its OS backing remains available independently of mappings.
#ifdef NMIPC_SHARED_CONTEXT
  std::shared_ptr<ReaderCache> reader_cache;
  os::SharedMemory& reader(uint32_t slot) const { return reader_cache->data[slot]; }
  bool acquire_readers() {
    reader_cache = reader_cache_for(name, data_size());
    if (!reader_cache) last_error = "process topic reader cache size mismatch";
    return bool(reader_cache);
  }
#else
  os::SharedMemory data[kMaxPublishers];
  os::SharedMemory& reader(uint32_t slot) { return data[slot]; }
  const os::SharedMemory& reader(uint32_t slot) const { return data[slot]; }
#endif
  os::SharedMemory writable;
  uint32_t writable_slot = kInvalidSlot;
  uint32_t slot_capacity() const { return options.num_chunks / kMaxPublishers; }
  uint64_t data_size() const { return uint64_t(slot_capacity()) * chunk_stride(options.chunk_size); }
  std::string data_name(uint32_t slot) const {
    return detail::shm_name_for_channel(name) + "_data_" + std::to_string(slot);
  }
  void close_data() {
    writable.close();
    writable_slot = kInvalidSlot;
#ifdef NMIPC_SHARED_CONTEXT
    reader_cache.reset();
#else
    for (uint32_t i = 0; i < kMaxPublishers; ++i) data[i].close();
#endif
  }
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
  // Section objects survive publisher death even before the first dequeue.
  // No background worker, remote handles, or file-backed data are necessary.
  bool pin_data(bool create) {
#ifdef NMIPC_SHARED_CONTEXT
    if (!acquire_readers()) return false;
    std::lock_guard<std::mutex> guard(reader_cache->mutex);
    if (reader_cache->pinned) return !create;
#endif
    for (uint32_t i = 0; i < kMaxPublishers; ++i) {
      if (!reader(i).pin_section(data_name(i), data_size(), create, &last_error)) {
#ifdef NMIPC_SHARED_CONTEXT
        // Do not destroy a cache while holding its own mutex.
        for (uint32_t j = 0; j < kMaxPublishers; ++j) reader(j).close();
#else
        close_data();
#endif
        return false;
      }
    }
#ifdef NMIPC_SHARED_CONTEXT
    reader_cache->pinned = true;
#endif
    return true;
  }
  bool map_writer(uint32_t slot, bool) {
#ifdef NMIPC_RESERVE_SEGMENTS
    if (!writable.open_reserved_writer(data_name(slot), data_size(), &last_error)) return false;
#else
    if (!writable.open_existing(data_name(slot), &last_error) || writable.size() < data_size())
      return false;
#endif
    writable_slot = slot;
    return true;
  }
  bool map_reader(uint32_t slot) {
#ifdef NMIPC_SHARED_CONTEXT
    std::lock_guard<std::mutex> guard(reader_cache->mutex);
#endif
    return reader(slot).map_pinned_read_only(&last_error);
  }
#elif defined(NMIPC_LAZY_SEGMENTS)
  bool map_writer(uint32_t slot, bool ready) {
    const auto key = data_name(slot);
    if (!ready) {
      // No initialized backing was advertised. A crashed first creator may
      // have left a partial object; no subscriber could have cached it.
      if (!os::SharedMemory::unlink_data(key)) {
        last_error = "cannot remove incomplete data backing";
        return false;
      }
      if (!writable.create_data(key, data_size(), &last_error)) return false;
    } else if (!writable.open_data(key, data_size(), &last_error, false)) {
      // Never recreate a READY slot backing: old samples/views may be live.
      return false;
    }
    writable_slot = slot;
    return true;
  }
  bool map_reader(uint32_t slot) {
#ifdef NMIPC_SHARED_CONTEXT
    std::lock_guard<std::mutex> guard(reader_cache->mutex);
#endif
    if (reader(slot).is_open()) return true;
    return reader(slot).open_data(data_name(slot), data_size(), &last_error, true);
  }
  bool remove_data_backings() {
    bool ok = true;
    for (uint32_t i = 0; i < kMaxPublishers; ++i)
      if (!os::SharedMemory::unlink_data(data_name(i))) ok = false;
    return ok;
  }
#else
  bool map_data(bool create) {
    for (uint32_t i = 0; i < kMaxPublishers; ++i) {
      const auto key = data_name(i);
      if (create) os::SharedMemory::unlink(key);
      const bool ok = create ? data[i].create(key, data_size(), &last_error, true)
                             : data[i].open_existing(key, &last_error, true);
      if (!ok || data[i].size() < data_size()) {
        close_data();
        return false;
      }
    }
    return true;
  }
  bool map_writer(uint32_t slot) {
    if (!writable.open_existing(data_name(slot), &last_error) || writable.size() < data_size())
      return false;
    writable_slot = slot;
    return true;
  }
#endif // NMIPC_LAZY_SEGMENTS
#endif // NMIPC_SEGMENTED
  os::InitLock metadata_lock;
  std::shared_ptr<std::mutex> local_lock;
  ShmHeader* hdr;
  uint8_t* bytes;

  ChannelImpl() : hdr(0), bytes(0) {}

  bool is_open() const { return hdr != 0; }
#if defined(__linux__) && !defined(NMIPC_B9_BACKEND)
  pthread_mutex_t* shared_mutex() const {
    return reinterpret_cast<pthread_mutex_t*>(bytes + align_up(sizeof(ShmHeader), 64));
  }
#endif

  ChunkDesc* chunk_desc(uint32_t i) const {
    return reinterpret_cast<ChunkDesc*>(bytes + layout.chunk_desc_offset) + i;
  }
  uint8_t* chunk_data(uint32_t i) const {
#ifdef NMIPC_SEGMENTED
    const uint32_t slot = i / slot_capacity();
    const uint64_t off = uint64_t(i % slot_capacity()) * chunk_stride(options.chunk_size);
#ifdef NMIPC_SHARED_CONTEXT
    std::lock_guard<std::mutex> guard(reader_cache->mutex);
#endif
    if (!reader(slot).is_open()) return nullptr;
    return static_cast<uint8_t*>(reader(slot).base()) + off;
#else
    return bytes + layout.chunk_data_offset +
           static_cast<uint64_t>(i) * chunk_stride(options.chunk_size);
#endif
  }
  RingMeta* ring_meta(uint32_t s) const {
    return reinterpret_cast<RingMeta*>(bytes + layout.ring_meta_offset) + s;
  }
  RingCell* ring_cells(uint32_t s) const {
    return reinterpret_cast<RingCell*>(bytes + layout.ring_cells_offset) +
           static_cast<uint64_t>(s) * options.ring_capacity;
  }
};

namespace {

// ---------------------------------------------------------------------------
// Ring / chunk helpers (operate on shared memory atomics)
// ---------------------------------------------------------------------------

void reset_ring(ChannelImpl* im, uint32_t sub_slot) {
  RingMeta* rm = im->ring_meta(sub_slot);
  RingCell* cells = im->ring_cells(sub_slot);
  const uint32_t cap = im->options.ring_capacity;
  for (uint32_t i = 0; i < cap; ++i) {
    cells[i].seq.store(i, std::memory_order_relaxed);
    cells[i].chunk_idx.store(kInvalidChunk, std::memory_order_relaxed);
    cells[i].epoch.store(0, std::memory_order_relaxed);
#ifdef NMIPC_B9_BACKEND
    cells[i].ticket.store(0, std::memory_order_relaxed);
#endif
  }
  rm->enqueue_pos.store(0, std::memory_order_release);
  rm->dequeue_pos.store(0, std::memory_order_release);
  rm->dropped.store(0, std::memory_order_relaxed);
  rm->received.store(0, std::memory_order_relaxed);
#ifdef NMIPC_CAPACITY_OPTIONS
  rm->depth_limit.store(im->options.subscriber_queue_limit, std::memory_order_relaxed);
#endif
}

bool init_fresh_segment(ChannelImpl* im, const Layout& l,
                        const ChannelOptions& o) {
  std::memset(im->bytes, 0, static_cast<size_t>(l.total_size));
  ShmHeader* h = ::new (static_cast<void*>(im->hdr)) ShmHeader;
  h->init_state.store(kInitUninitialized, std::memory_order_relaxed);

  // Atomic CAS initialization: uninitialized -> initializing.
  uint32_t expected = kInitUninitialized;
  if (!h->init_state.compare_exchange_strong(expected, kInitInitializing,
                                             kSC)) {
    h->init_state.store(kInitInitializing, kSC);
  }

  h->magic.store(kMagic, std::memory_order_relaxed);
  h->version.store(kVersion, std::memory_order_relaxed);
  h->num_publishers.store(kMaxPublishers, std::memory_order_relaxed);
  h->num_subscribers.store(kMaxSubscribers, std::memory_order_relaxed);
  h->num_chunks.store(o.num_chunks, std::memory_order_relaxed);
  h->chunk_size.store(o.chunk_size, std::memory_order_relaxed);
  h->ring_capacity.store(o.ring_capacity, std::memory_order_relaxed);
  h->ring_mask.store(o.ring_capacity - 1, std::memory_order_relaxed);
  h->publisher_chunk_limit.store(o.publisher_chunk_limit, std::memory_order_relaxed);
#ifdef NMIPC_CAPACITY_OPTIONS
  h->subscriber_queue_limit.store(o.subscriber_queue_limit, std::memory_order_relaxed);
#endif
  h->total_size.store(l.total_size, std::memory_order_relaxed);
  h->chunk_desc_offset.store(l.chunk_desc_offset, std::memory_order_relaxed);
  h->chunk_data_offset.store(l.chunk_data_offset, std::memory_order_relaxed);
  h->ring_meta_offset.store(l.ring_meta_offset, std::memory_order_relaxed);
  h->ring_cells_offset.store(l.ring_cells_offset, std::memory_order_relaxed);
#ifdef NMIPC_LAZY_SEGMENTS
  h->data_ready_mask.store(0, std::memory_order_relaxed);
#endif
#ifdef NMIPC_RESERVE_SEGMENTS
  for (uint32_t i = 0; i < kMaxPublishers; ++i)
    h->activated_chunks[i].store(0, std::memory_order_relaxed);
#endif
  h->active_pub_mask.store(0, std::memory_order_relaxed);
  h->active_sub_mask.store(0, std::memory_order_relaxed);
  h->chunk_hint.store(0, std::memory_order_relaxed);
  h->pub_slot_hint.store(0, std::memory_order_relaxed);
  h->sub_slot_hint.store(0, std::memory_order_relaxed);
  h->dirty.store(0, kSC);
  h->pending_publish.store(kInvalidChunk, kSC);
  h->pending_dequeue_slot.store(kInvalidSlot, kSC);
  h->pending_dequeue_pos.store(0, kSC);
  h->publish_seq.store(0, std::memory_order_relaxed);
  h->reclaim_rounds.store(0, std::memory_order_relaxed);

  for (uint32_t i = 0; i < kMaxPublishers; ++i) {
    h->pub_used[i].store(0, std::memory_order_relaxed);
    h->pub_slots[i].store(detail::pack_slot(0, kSlotFree),
                          std::memory_order_relaxed);
  }
  for (uint32_t i = 0; i < kMaxSubscribers; ++i) {
    h->sub_slots[i].store(detail::pack_slot(0, kSlotFree),
                          std::memory_order_relaxed);
  }
  for (uint32_t c = 0; c < o.num_chunks; ++c) {
    ChunkDesc* d = ::new (static_cast<void*>(im->chunk_desc(c))) ChunkDesc;
    d->state_owner.store(detail::pack_chunk(kChunkFree, kOwnerNone),
                         std::memory_order_relaxed);
    d->reader_mask.store(0, std::memory_order_relaxed);
    d->payload_size.store(0, std::memory_order_relaxed);
    d->sequence.store(0, std::memory_order_relaxed);
#ifdef NMIPC_B9_BACKEND
    d->publish_order.store(0, std::memory_order_relaxed);
    for (auto& pin : d->receipt) pin.store(0, std::memory_order_relaxed);
#endif
  }
  for (uint32_t s = 0; s < kMaxSubscribers; ++s) {
    ::new (static_cast<void*>(im->ring_meta(s))) RingMeta;
    for (uint32_t j = 0; j < o.ring_capacity; ++j)
      ::new (static_cast<void*>(im->ring_cells(s) + j)) RingCell;
    reset_ring(im, s);
  }

#if defined(__linux__) && !defined(NMIPC_B9_BACKEND)
  pthread_mutexattr_t attr;
  int rc = pthread_mutexattr_init(&attr);
  if (rc == 0) {
    rc = pthread_mutexattr_setpshared(&attr, PTHREAD_PROCESS_SHARED);
    if (rc == 0) rc = pthread_mutexattr_setrobust(&attr, PTHREAD_MUTEX_ROBUST);
    if (rc == 0) rc = pthread_mutex_init(im->shared_mutex(), &attr);
    pthread_mutexattr_destroy(&attr);
  }
  if (rc != 0) {
    im->last_error = "cannot initialize robust shared mutex: " + std::to_string(rc);
    return false;
  }
#endif
  NMIPC_FAULT("init_before_ready");
  // Publish the fully initialized header (magic + version + init_state=READY).
  h->init_state.store(kInitReady, std::memory_order_release);
  return true;
}

bool open_channel(ChannelImpl* im, const std::string& name,
                  const ChannelOptions& requested) {
  im->name = name;
  im->last_error.clear();
  if (!valid_options(requested)) {
    im->last_error = "invalid ChannelOptions (chunks/chunk_size/ring_capacity)";
    return false;
  }

  im->local_lock = local_lock_for(name);
  std::unique_lock<std::mutex> local(*im->local_lock);
  os::InitLock init_lock;
  std::string err;
  if (!init_lock.lock(name, &err)) {
    im->last_error = err;
    return false;
  }

  const std::string shm = detail::shm_name_for_channel(name);
  bool attached = false;
  bool was_ready = false;

  if (im->seg.open_existing(shm, &err)) {
    const uint64_t sz = im->seg.size();
    if (sz >= sizeof(ShmHeader)) {
      ShmHeader* h = reinterpret_cast<ShmHeader*>(im->seg.base());
      const uint32_t magic = h->magic.load(std::memory_order_acquire);
      const uint32_t ver = h->version.load(std::memory_order_acquire);
      const uint32_t ist = h->init_state.load(std::memory_order_acquire);
      was_ready = ist == kInitReady;
      if (magic == kMagic && ver == kVersion && was_ready) {
        ChannelOptions eff;
        eff.num_chunks = h->num_chunks.load(std::memory_order_acquire);
        eff.chunk_size = h->chunk_size.load(std::memory_order_acquire);
        eff.ring_capacity = h->ring_capacity.load(std::memory_order_acquire);
        eff.publisher_chunk_limit = h->publisher_chunk_limit.load(std::memory_order_acquire);
#ifdef NMIPC_CAPACITY_OPTIONS
        eff.subscriber_queue_limit = h->subscriber_queue_limit.load(std::memory_order_acquire);
        if (eff.subscriber_queue_limit == 0) eff.subscriber_queue_limit = eff.ring_capacity + 1; // invalid READY header
#endif
        Layout l;
        l.chunk_desc_offset = h->chunk_desc_offset.load(std::memory_order_acquire);
        l.chunk_data_offset = h->chunk_data_offset.load(std::memory_order_acquire);
        l.ring_meta_offset = h->ring_meta_offset.load(std::memory_order_acquire);
        l.ring_cells_offset = h->ring_cells_offset.load(std::memory_order_acquire);
        l.total_size = h->total_size.load(std::memory_order_acquire);
        if (valid_options(eff) && eff.publisher_chunk_limit != 0 && l.total_size <= sz) {
          const Layout expected_layout = compute_layout(eff);
          if (l.chunk_desc_offset == expected_layout.chunk_desc_offset &&
              l.chunk_data_offset == expected_layout.chunk_data_offset &&
              l.ring_meta_offset == expected_layout.ring_meta_offset &&
              l.ring_cells_offset == expected_layout.ring_cells_offset &&
              l.total_size == expected_layout.total_size) {
            im->options = eff;
            im->layout = l;
            im->hdr = h;
            im->bytes = static_cast<uint8_t*>(im->seg.base());
            attached = true;
          }
        }
      }
    }
    if (!attached && was_ready) {
      im->seg.close();
      im->last_error = "incompatible or damaged READY shared memory; stop all peers before destroying it";
      return false;
    }
    if (!attached) {
      // Partially initialized segment can be dropped under the init lock:
      // the init lock is held, so no peer is mid-attach, and a READY valid
      // header would have taken the attach path above.
      im->seg.close();
      os::SharedMemory::unlink(shm);
    }
  }

  if (!attached) {
    const Layout l = compute_layout(requested);
    if (l.total_size > (1ull << 31)) {
      im->last_error = "channel total size exceeds 2 GiB";
      init_lock.unlock();
      return false;
    }
    bool created = false;
    for (int attempt = 0; attempt < 3 && !created; ++attempt) {
      if (!im->seg.create(shm, l.total_size, &err)) {
        im->last_error = err;
        init_lock.unlock();
        return false;
      }
      if (im->seg.size() >= l.total_size) {
        created = true;
      } else {
        // Windows: an old (stale) mapping with a smaller size still exists.
        im->seg.close();
      }
    }
    if (!created) {
      im->last_error = "unable to create shared memory segment of requested size";
      init_lock.unlock();
      return false;
    }
#if defined(NMIPC_B9_BACKEND) && !defined(_WIN32)
    // Control pages must have backing before initializing the descriptor and
    // ticket arrays; sparse ftruncate alone can SIGBUS under tmpfs ENOSPC.
    if(!im->seg.commit_range(0,l.total_size,&err)) {
      im->last_error=err;im->seg.close();os::SharedMemory::unlink(shm);return false;
    }
#endif
    im->options = requested;
#ifdef NMIPC_CAPACITY_OPTIONS
    if (im->options.subscriber_queue_limit == 0)
      im->options.subscriber_queue_limit = requested.ring_capacity;
#endif
    if (im->options.publisher_chunk_limit == 0) {
#ifdef NMIPC_SEGMENTED
      im->options.publisher_chunk_limit = requested.num_chunks / kMaxPublishers;
#else
      const uint32_t n = requested.num_chunks;
      // Half of the pool plus one transient send, leaving at least one
      // chunk for other publishers whenever the pool has at least two.
      im->options.publisher_chunk_limit = n <= 2 ? 1 : n / 2 + 1;
#endif
    }
    im->layout = l;
    im->hdr = reinterpret_cast<ShmHeader*>(im->seg.base());
    im->bytes = static_cast<uint8_t*>(im->seg.base());
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
    if (!im->pin_data(true)) {
      im->close_data();
      im->seg.close(); im->hdr = nullptr; im->bytes = nullptr;
      return false;
    }
#elif defined(NMIPC_LAZY_SEGMENTS)
    // A new control lifetime cannot inherit abandoned files from an earlier
    // lifetime (notably Windows, where the control vanishes on last close).
    if (!im->remove_data_backings()) {
      im->last_error = "cannot clean previous data backings";
      im->seg.close(); im->hdr = nullptr; im->bytes = nullptr;
      os::SharedMemory::unlink(shm);
      return false;
    }
#elif defined(NMIPC_SEGMENTED)
    if (!im->map_data(true)) {
      im->seg.close();
      im->hdr = 0;
      im->bytes = 0;
      os::SharedMemory::unlink(shm);
      for (uint32_t i = 0; i < kMaxPublishers; ++i) os::SharedMemory::unlink(im->data_name(i));
      return false;
    }
#endif
    if (!init_fresh_segment(im, l, im->options)) {
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
      im->close_data();
#elif defined(NMIPC_LAZY_SEGMENTS)
      im->remove_data_backings();
#elif defined(NMIPC_SEGMENTED)
      im->close_data();
      for (uint32_t i = 0; i < kMaxPublishers; ++i) os::SharedMemory::unlink(im->data_name(i));
#endif
      im->seg.close();
      im->hdr = 0;
      im->bytes = 0;
      os::SharedMemory::unlink(shm);
      return false;
    }
  }

#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
  if (attached && !im->pin_data(false)) {
    im->close_data();
    im->seg.close(); im->hdr = nullptr; im->bytes = nullptr;
    return false;
  }
#elif defined(NMIPC_SEGMENTED) && !defined(NMIPC_LAZY_SEGMENTS)
  if (attached && !im->map_data(false)) {
    im->seg.close();
    im->hdr = 0;
    im->bytes = 0;
    return false;
  }
#endif
#if defined(NMIPC_SHARED_CONTEXT) && !defined(_WIN32)
  if (!im->acquire_readers()) {
    im->seg.close(); im->hdr = nullptr; im->bytes = nullptr;
    return false;
  }
#endif
  init_lock.unlock();
  return true;
}

void close_channel(ChannelImpl* im) {
  im->metadata_lock.reset();
#ifdef NMIPC_B9_BACKEND
  // Existing data paths/close do not wait for a foreign initialization lock.
  // An attach racing last Windows handle close can fail and retry safely.
  im->close_data();
  im->seg.close();
#elif defined(NMIPC_LAZY_SEGMENTS) && !(defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS))
  im->close_data();
  im->seg.close();
#elif defined(NMIPC_SEGMENTED)
  // Serialize normal detach against attach, so Windows cannot lose the last
  // mapping between opening the control segment and pinning the data views.
  if (im->hdr && im->local_lock) {
    std::unique_lock<std::mutex> local(*im->local_lock);
    os::InitLock lock;
    std::string err;
    lock.lock(im->name, &err);
    im->close_data();
    im->seg.close();
  } else {
    im->close_data();
    im->seg.close();
  }
#else
  im->seg.close();
#endif
  im->hdr = 0;
  im->bytes = 0;
}

#ifdef NMIPC_B9_BACKEND
#include "b9_backend.inc"
#else
// The metadata lock serializes descriptor and quota updates. The descriptor
// is authoritative; repair_dirty rebuilds counters after an interrupted update.
bool free_owned_chunk(ChannelImpl* im, ChunkDesc* d, uint64_t expected) {
  if (detail::chunk_state(expected) == kChunkFree) return false;
  const uint32_t slot = detail::chunk_owner(expected) & 0xFFu;
  if (!d->state_owner.compare_exchange_strong(
          expected, detail::pack_chunk(kChunkFree, kOwnerNone), kSC)) return false;
  NMIPC_FAULT("sub_quota_freed");
  if (slot < kMaxPublishers) {
    auto& count = im->hdr->pub_used[slot];
    // During dirty repair the cached count may be stale; rebuild follows.
    if (count.load(std::memory_order_relaxed) != 0)
      count.fetch_sub(1, std::memory_order_relaxed);
  }
  return true;
}

bool try_free_published_chunk(ChannelImpl* im, uint32_t idx) {
  ChunkDesc* d = im->chunk_desc(idx);
  const uint64_t cur = d->state_owner.load(kSC);
  if (detail::chunk_state(cur) != kChunkPublished ||
      d->reader_mask.load(kSC) != 0) return false;
  return free_owned_chunk(im, d, cur);
}

bool clear_reader_bit_and_maybe_free(ChannelImpl* im, uint32_t idx,
                                     uint32_t sub_slot) {
  ChunkDesc* d = im->chunk_desc(idx);
  const uint64_t bit = 1ULL << sub_slot;
  const uint64_t prev = d->reader_mask.load(kSC);
  if (!(prev & bit)) return false;
  const uint64_t after = d->reader_mask.fetch_and(~bit, kSC);
  if (!(after & bit)) return false;
  if ((after & ~bit) == 0) {
    NMIPC_FAULT("sub_last_reader_cleared");
    try_free_published_chunk(im, idx);
  }
  return true;
}

bool ring_enqueue(ChannelImpl* im, uint32_t sub_slot, uint32_t chunk_idx,
                  uint32_t sub_epoch) {
  RingMeta* rm = im->ring_meta(sub_slot);
  RingCell* cells = im->ring_cells(sub_slot);
  const uint64_t mask = static_cast<uint64_t>(im->options.ring_capacity - 1);
  uint64_t pos = rm->enqueue_pos.load(std::memory_order_relaxed);
#ifdef NMIPC_CAPACITY_OPTIONS
  // MetadataGuard serializes enqueue/dequeue and repairs abandoned tails.
  if (pos - rm->dequeue_pos.load(std::memory_order_relaxed) >=
      rm->depth_limit.load(std::memory_order_relaxed)) return false;
#endif
  for (;;) {
    RingCell& c = cells[pos & mask];
    const uint64_t seq = c.seq.load(std::memory_order_acquire);
    const int64_t diff = static_cast<int64_t>(seq) - static_cast<int64_t>(pos);
    if (diff == 0) {
      if (rm->enqueue_pos.compare_exchange_weak(pos, pos + 1,
                                                std::memory_order_relaxed)) {
        NMIPC_FAULT("pub_ring_reserved");
        c.chunk_idx.store(chunk_idx, std::memory_order_relaxed);
        c.epoch.store(sub_epoch, std::memory_order_relaxed);
        c.seq.store(pos + 1, std::memory_order_release);
        return true;
      }
    } else if (diff < 0) {
      return false; // ring full
    } else {
      pos = rm->enqueue_pos.load(std::memory_order_relaxed);
    }
  }
}

// Repair the only interrupted operation before allowing any other mutation.
// The kernel releases the metadata lock on process death. All steps below are
// idempotent, including if the recovering process is killed in turn.
uint32_t repair_dirty(ChannelImpl* im) {
  ShmHeader* h = im->hdr;
  if (h->dirty.load(kSC) == 0) return 0;
  const uint64_t cap = im->options.ring_capacity;
  const uint64_t mask = cap - 1;
  const uint32_t publishing = h->pending_publish.load(kSC);
  uint32_t freed = 0;
  if (publishing < im->options.num_chunks) {
    uint64_t committed = 0;
    // Only this publish could append a tail; no dequeue or slot reuse can
    // race with it. Roll back an uncommitted tail and preserve committed ones.
    for (uint32_t s = 0; s < kMaxSubscribers; ++s) {
      const uint64_t sv = h->sub_slots[s].load(kSC);
      if (detail::slot_state(sv) != kSlotActive) continue;
      RingMeta* rm = im->ring_meta(s);
      RingCell* cells = im->ring_cells(s);
      uint64_t tail = rm->enqueue_pos.load(kSC);
      const uint64_t head = rm->dequeue_pos.load(kSC);
      if (tail != head) {
        RingCell& last = cells[(tail - 1) & mask];
        if (last.seq.load(kSC) != tail) {
          rm->enqueue_pos.store(--tail, kSC);
        }
      }
      if (tail != head) {
        RingCell& last = cells[(tail - 1) & mask];
        if (last.seq.load(kSC) == tail &&
            last.chunk_idx.load(kSC) == publishing &&
            last.epoch.load(kSC) == detail::slot_epoch(sv))
          committed |= (1ULL << s);
      }
    }
    ChunkDesc* d = im->chunk_desc(publishing);
    if (detail::chunk_state(d->state_owner.load(kSC)) == kChunkPublished)
      d->reader_mask.store(committed, kSC);
    // If still LOANED, leave it to the normal dead-owner sweep.
    NMIPC_FAULT("repair_publish_rebuilt");
    h->pending_publish.store(kInvalidChunk, kSC);
  }
  const uint32_t slot = h->pending_dequeue_slot.load(kSC);
  if (slot < kMaxSubscribers) {
    const uint64_t pos = h->pending_dequeue_pos.load(kSC);
    RingMeta* rm = im->ring_meta(slot);
    if (rm->dequeue_pos.load(kSC) == pos + 1)
      im->ring_cells(slot)[pos & mask].seq.store(pos + cap, kSC);
    h->pending_dequeue_slot.store(kInvalidSlot, kSC);
  }
  // A process may have died between clearing the final reader bit and FREE,
  // or between marking a cancelled loan FREE and clearing its old mask.
  for (uint32_t c = 0; c < im->options.num_chunks; ++c) {
    ChunkDesc* d = im->chunk_desc(c);
    if (detail::chunk_state(d->state_owner.load(kSC)) == kChunkFree)
      d->reader_mask.store(0, kSC);
    else if (try_free_published_chunk(im, c))
      ++freed;
  }
  uint32_t counts[kMaxPublishers] = {};
  for (uint32_t c = 0; c < im->options.num_chunks; ++c) {
    const uint64_t v = im->chunk_desc(c)->state_owner.load(kSC);
    if (detail::chunk_state(v) == kChunkFree) continue;
    const uint32_t slot = detail::chunk_owner(v) & 0xFFu;
    if (slot < kMaxPublishers) ++counts[slot];
  }
  for (uint32_t i = 0; i < kMaxPublishers; ++i)
    h->pub_used[i].store(counts[i], std::memory_order_relaxed);
  h->dirty.store(0, kSC);
  return freed;
}

// One short metadata transaction per public mutator. No payload pointer is
// accessed while this lock is held. Never nest guards for the same channel.
class MetadataGuard {
 public:
  explicit MetadataGuard(ChannelImpl* im)
      : im_(im),
#ifndef __linux__
        local_(*im->local_lock), os_(im->metadata_lock),
#endif
        held_(false), repaired_(0) {
#ifdef __linux__
    const int rc = pthread_mutex_lock(im_->shared_mutex());
    if (rc == EOWNERDEAD) {
      // The application journal remains dirty until repair completes. Mark
      // the mutex consistent first so a second owner death is recoverable.
      const int consistent = pthread_mutex_consistent(im_->shared_mutex());
      if (consistent != 0) {
        pthread_mutex_unlock(im_->shared_mutex());
        im_->last_error = "robust mutex consistency failed: " + std::to_string(consistent);
        return;
      }
    } else if (rc != 0) {
      im_->last_error = "robust mutex lock failed: " + std::to_string(rc);
      return;
    }
#else
    if (!os_.lock(im->name, &im->last_error)) return;
#endif
    repaired_ = repair_dirty(im);
    im_->hdr->dirty.store(1, kSC);
    std::atomic_thread_fence(kSC);
    held_ = true;
  }
  ~MetadataGuard() { finish(); }
  explicit operator bool() const { return held_; }
  uint32_t repaired() const { return repaired_; }
  void finish() {
    if (!held_) {
#ifndef __linux__
      if (local_.owns_lock()) local_.unlock();
#endif
      return;
    }
    if (!std::uncaught_exception()) {
      im_->hdr->pending_publish.store(kInvalidChunk, kSC);
      im_->hdr->pending_dequeue_slot.store(kInvalidSlot, kSC);
      im_->hdr->dirty.store(0, kSC);
    }
#ifdef __linux__
    pthread_mutex_unlock(im_->shared_mutex());
#else
    os_.unlock();
    local_.unlock();
#endif
    held_ = false;
  }
 private:
  ChannelImpl* im_;
#ifndef __linux__
  std::unique_lock<std::mutex> local_;
  os::InitLock& os_;
#endif
  bool held_;
  uint32_t repaired_;
};

// ---------------------------------------------------------------------------
// Reclaim dead peers (caller owns the metadata transaction)
// ---------------------------------------------------------------------------
Channel::ReclaimReport reclaim_locked(ChannelImpl* im) {
  Channel::ReclaimReport rep;
  if (!im || !im->is_open()) return rep;
  ShmHeader* h = im->hdr;
  h->reclaim_rounds.fetch_add(1, std::memory_order_relaxed);
  const uint64_t own_pub = registry_pub_mask(im->name);
  const uint64_t own_sub = registry_sub_mask(im->name);
  const uint32_t num_chunks = im->options.num_chunks;

  // ---- dead publishers ----
  for (uint32_t i = 0; i < kMaxPublishers; ++i) {
    const uint64_t v = h->pub_slots[i].load(kSC);
    if (detail::slot_state(v) == kSlotFree) continue;
    if (own_pub & (1ULL << i)) continue;
    if (os::SlotLock::is_held_alive(im->name, true, i)) continue;

    const uint32_t epoch = detail::slot_epoch(v);
    const uint32_t token = detail::make_owner_token(i, epoch);
    ++rep.dead_publishers;

#ifdef NMIPC_LAZY_SEGMENTS
    const uint32_t begin = i * im->slot_capacity();
    const uint32_t end = begin + im->slot_capacity();
#else
    const uint32_t begin = 0, end = num_chunks;
#endif
    for (uint32_t c = begin; c < end; ++c) {
      ChunkDesc* d = im->chunk_desc(c);
      // LOANED chunk owned by the dead publisher -> reclaim to FREE.
      uint64_t expected = detail::pack_chunk(kChunkLoaned, token);
      if (free_owned_chunk(im, d, expected)) {
        d->reader_mask.store(0, std::memory_order_relaxed);
        ++rep.reclaimed_loaned_chunks;
        continue;
      }
      // PUBLISHED chunk owned by the dead publisher with no readers -> FREE.
      uint64_t cur = d->state_owner.load(kSC);
      if (detail::chunk_state(cur) == kChunkPublished &&
          detail::chunk_owner(cur) == token && d->reader_mask.load(kSC) == 0) {
        if (free_owned_chunk(im, d, cur)) {
          ++rep.freed_published_chunks;
        }
      }
    }

    h->active_pub_mask.fetch_and(~(1ULL << i), kSC);
    uint64_t cur = h->pub_slots[i].load(kSC);
    for (;;) {
      if (detail::slot_state(cur) == kSlotFree) break;
      if (detail::slot_epoch(cur) != epoch) break; // slot recycled: leave it
      if (h->pub_slots[i].compare_exchange_weak(
              cur, detail::pack_slot(epoch, kSlotFree), kSC)) {
        break;
      }
    }
  }

  // ---- dead subscribers ----
  for (uint32_t i = 0; i < kMaxSubscribers; ++i) {
    const uint64_t v = h->sub_slots[i].load(kSC);
    if (detail::slot_state(v) == kSlotFree) continue;
    if (own_sub & (1ULL << i)) continue;
    if (os::SlotLock::is_held_alive(im->name, false, i)) continue;

    const uint32_t epoch = detail::slot_epoch(v);
    const uint64_t bit = 1ULL << i;
    ++rep.dead_subscribers;

    // Stop new publishes from targeting this slot first, then sweep chunks.
    h->active_sub_mask.fetch_and(~bit, kSC);

    for (uint32_t c = 0; c < num_chunks; ++c) {
      ChunkDesc* d = im->chunk_desc(c);
      const uint64_t prev = d->reader_mask.load(kSC);
      if (!(prev & bit)) continue;
      const uint64_t after = d->reader_mask.fetch_and(~bit, kSC);
      if (!(after & bit)) continue;
      ++rep.cleared_reader_bits;
      NMIPC_FAULT("reclaim_reader_cleared");
      if ((after & ~bit) == 0) {
        // Free the final published reference under the metadata lock.
        uint64_t cur = d->state_owner.load(kSC);
        if (detail::chunk_state(cur) == kChunkPublished) {
          if (free_owned_chunk(im, d, cur)) {
            ++rep.freed_published_chunks;
          }
        }
      }
    }

    uint64_t cur = h->sub_slots[i].load(kSC);
    for (;;) {
      if (detail::slot_state(cur) == kSlotFree) break;
      if (detail::slot_epoch(cur) != epoch) break;
      if (h->sub_slots[i].compare_exchange_weak(
              cur, detail::pack_slot(epoch, kSlotFree), kSC)) {
        break;
      }
    }
  }

  return rep;
}

Channel::ReclaimReport reclaim_impl(ChannelImpl* im) {
  if (!im || !im->is_open()) return Channel::ReclaimReport();
  MetadataGuard transaction(im);
  if (!transaction) return Channel::ReclaimReport();
  auto report = reclaim_locked(im);
  report.freed_published_chunks += transaction.repaired();
  return report;
}

Channel::Stats stats_impl(const ChannelImpl* im) {
  Channel::Stats s;
  if (!im || !im->is_open()) return s;
  ShmHeader* h = im->hdr;
  for (uint32_t c = 0; c < im->options.num_chunks; ++c) {
    const uint64_t v = im->chunk_desc(c)->state_owner.load(std::memory_order_acquire);
    const uint32_t st = detail::chunk_state(v);
    if (st == kChunkFree) ++s.free_chunks;
    else if (st == kChunkLoaned) ++s.loaned_chunks;
    else if (st == kChunkPublished) ++s.published_chunks;
  }
  s.active_publishers =
      popcount64(h->active_pub_mask.load(std::memory_order_acquire));
  s.active_subscribers =
      popcount64(h->active_sub_mask.load(std::memory_order_acquire));
  s.total_published = h->publish_seq.load(std::memory_order_relaxed);
#ifdef NMIPC_RESERVE_SEGMENTS
  for (uint32_t i = 0; i < kMaxPublishers; ++i)
    s.activated_chunks += h->activated_chunks[i].load(std::memory_order_acquire);
#else
  s.activated_chunks = im->options.num_chunks;
#endif
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
  s.data_segments = kMaxPublishers;
#elif defined(NMIPC_LAZY_SEGMENTS)
  s.data_segments = popcount64(h->data_ready_mask.load(std::memory_order_acquire));
#elif defined(NMIPC_SEGMENTED)
  s.data_segments = kMaxPublishers;
#else
  s.data_segments = 1;
#endif
#ifdef NMIPC_SEGMENTED
#ifdef NMIPC_SHARED_CONTEXT
  std::lock_guard<std::mutex> guard(im->reader_cache->mutex);
#endif
  for (uint32_t i = 0; i < kMaxPublishers; ++i)
    if (im->reader(i).is_open()) ++s.local_data_mappings;
  if (im->writable.is_open()) ++s.local_data_mappings;
#ifdef _WIN32
  for (uint32_t i = 0; i < kMaxPublishers; ++i)
    if (im->reader(i).has_handle()) ++s.local_data_handles;
  if (im->writable.has_handle()) ++s.local_data_handles;
#endif
#else
  s.local_data_mappings = 1;
#ifdef _WIN32
  s.local_data_handles = 1;
#endif
#endif
  return s;
}

} // namespace

// ===========================================================================
// Public Channel
// ===========================================================================
Channel::Channel() : impl_(new ChannelImpl()) {}

Channel::~Channel() {
#ifdef NMIPC_SEGMENTED
  close_channel(impl_);
#endif
  delete impl_;
  impl_ = 0;
}

bool Channel::open(const std::string& name, const ChannelOptions& options) {
  close_channel(impl_);
  return open_channel(impl_, name, options);
}

void Channel::close() { close_channel(impl_); }

bool Channel::is_open() const { return impl_ && impl_->is_open(); }

const std::string& Channel::name() const {
  static const std::string empty;
  return impl_ ? impl_->name : empty;
}

const std::string& Channel::last_error() const {
  static const std::string empty;
  return impl_ ? impl_->last_error : empty;
}

ChannelOptions Channel::effective_options() const {
  return (impl_ && impl_->is_open()) ? impl_->options : ChannelOptions();
}

Channel::Stats Channel::stats() const { return stats_impl(impl_); }

Channel::ReclaimReport Channel::reclaim_dead_peers() {
  return reclaim_impl(impl_);
}

Channel::ReclaimReport Channel::reclaim(const std::string& name) {
  Channel ch;
  if (!ch.open(name)) return ReclaimReport();
  return ch.reclaim_dead_peers();
}

bool Channel::destroy(const std::string& name) {
  const std::string shm = detail::shm_name_for_channel(name);
  bool ok = os::SharedMemory::unlink(shm);
#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
  // All named section objects disappear on the last handle/view close.
#elif defined(NMIPC_LAZY_SEGMENTS)
  for (uint32_t i = 0; i < kMaxPublishers; ++i)
    if (!os::SharedMemory::unlink_data(shm + "_data_" + std::to_string(i))) ok = false;
#elif defined(NMIPC_SEGMENTED)
  for (uint32_t i = 0; i < kMaxPublishers; ++i)
    os::SharedMemory::unlink(shm + "_data_" + std::to_string(i));
#endif
#ifndef _WIN32
  std::remove(detail::lock_path_for_channel(name, "init").c_str());
  for (uint32_t i = 0; i < kMaxPublishers; ++i) {
    std::string suffix = "pub_" + std::to_string(i);
    std::remove(detail::lock_path_for_channel(name, suffix.c_str()).c_str());
  }
  for (uint32_t i = 0; i < kMaxSubscribers; ++i) {
    std::string suffix = "sub_" + std::to_string(i);
    std::remove(detail::lock_path_for_channel(name, suffix.c_str()).c_str());
  }
#endif
  return ok;
}

// ===========================================================================
// Publisher
// ===========================================================================
struct PublisherImpl {
  ChannelImpl channel;
  std::string last_error;
  uint32_t slot;
  uint32_t epoch;
  uint32_t token;
  os::SlotLock lock;
  bool open;

  PublisherImpl()
      : slot(kInvalidSlot), epoch(0), token(kOwnerNone), open(false) {}
};

Publisher::Publisher() : impl_(new PublisherImpl()) {}

Publisher::~Publisher() {
  close();
  delete impl_;
  impl_ = 0;
}

bool Publisher::open(const std::string& channel_name,
                     const ChannelOptions& options) {
  close();
  if (!open_channel(&impl_->channel, channel_name, options)) {
    impl_->last_error = impl_->channel.last_error;
    return false;
  }
  ChannelImpl* im = &impl_->channel;
  MetadataGuard transaction(im);
  if (!transaction) {
    impl_->last_error = im->last_error;
    transaction.finish();
    close_channel(im);
    return false;
  }
  ShmHeader* h = im->hdr;
  bool registered = false;

  for (int attempt = 0; attempt < 2 && !registered; ++attempt) {
    const uint32_t n = kMaxPublishers;
    const uint32_t hint = h->pub_slot_hint.fetch_add(1, std::memory_order_relaxed) % n;
    for (uint32_t k = 0; k < n; ++k) {
      const uint32_t s = (hint + k) % n;
      const uint64_t v = h->pub_slots[s].load(kSC);
      if (detail::slot_state(v) != kSlotFree) continue;

      os::SlotLock sl;
      if (!sl.try_acquire(channel_name, true, s)) continue;

#if defined(NMIPC_SEGMENTED) && !defined(NMIPC_LAZY_SEGMENTS)
      if (!im->map_writer(s)) continue;
#endif
      uint32_t new_epoch = (detail::slot_epoch(v) + 1) & 0xFFFFFFu;
      if (new_epoch == 0) new_epoch = 1;
      uint64_t expected = v;
      if (!h->pub_slots[s].compare_exchange_strong(
              expected, detail::pack_slot(new_epoch, kSlotClaimed), kSC)) {
        continue; // sl destructor releases the lock
      }

      NMIPC_FAULT("pub_slot_claimed");
#ifndef NMIPC_LAZY_SEGMENTS
      // Claimed: activate, then advertise in active_pub_mask.
      h->pub_slots[s].store(detail::pack_slot(new_epoch, kSlotActive),
                            kSC);
      h->active_pub_mask.fetch_or(1ULL << s, kSC);
#endif

      impl_->slot = s;
      impl_->epoch = new_epoch;
      impl_->token = detail::make_owner_token(s, new_epoch);
      impl_->lock.move_from(sl);
#ifndef NMIPC_LAZY_SEGMENTS
      impl_->open = true;
#endif
      registry_add(channel_name, true, s);
      registered = true;
      break;
    }
    if (!registered && attempt == 0) {
      // Pool full: try reclaiming crashed peers once, then retry.
      reclaim_locked(im);
    }
  }

  if (!registered) {
    impl_->last_error = "no free publisher slot (all 64 busy or unreclaimed)";
    transaction.finish();
    close_channel(&impl_->channel);
    return false;
  }
#ifdef NMIPC_LAZY_SEGMENTS
  // Hold our OS slot liveness lock while doing possibly slow OS creation
  // outside the topic lock. CLAIMED does not participate in fanout.
  const uint64_t bit = 1ULL << impl_->slot;
  const bool ready = (h->data_ready_mask.load(kSC) & bit) != 0;
  transaction.finish();
  const bool mapped = im->map_writer(impl_->slot, ready);
  if (mapped) NMIPC_FAULT("pub_data_mapped");
  MetadataGuard activate(im);
  if (!mapped || !activate) {
    if (activate)
      h->pub_slots[impl_->slot].store(detail::pack_slot(impl_->epoch, kSlotFree), kSC);
    impl_->last_error = im->last_error;
    registry_remove(channel_name, true, impl_->slot);
    impl_->lock.release();
    activate.finish();
    close_channel(im);
    impl_->slot = kInvalidSlot;
    impl_->epoch = 0;
    impl_->token = kOwnerNone;
    return false;
  }
  h->data_ready_mask.fetch_or(bit, kSC);
  h->pub_slots[impl_->slot].store(detail::pack_slot(impl_->epoch, kSlotActive), kSC);
  h->active_pub_mask.fetch_or(bit, kSC);
  impl_->open = true;
#endif
  impl_->last_error.clear();
  return true;
}

void Publisher::close() {
  if (!impl_) return;
  if (impl_->open) {
    ChannelImpl* im = &impl_->channel;
    MetadataGuard transaction(im);
    if (transaction) {
      ShmHeader* h = im->hdr;

      // Cancel any LOANED chunks still owned by this publisher.
#ifdef NMIPC_LAZY_SEGMENTS
      const uint32_t begin = impl_->slot * im->slot_capacity();
      const uint32_t end = begin + im->slot_capacity();
#else
      const uint32_t begin = 0, end = im->options.num_chunks;
#endif
      for (uint32_t c = begin; c < end; ++c) {
        ChunkDesc* d = im->chunk_desc(c);
        uint64_t expected = detail::pack_chunk(kChunkLoaned, impl_->token);
        if (free_owned_chunk(im, d, expected)) {
          d->reader_mask.store(0, std::memory_order_relaxed);
        }
      }

      h->active_pub_mask.fetch_and(~(1ULL << impl_->slot), kSC);
      uint64_t cur = h->pub_slots[impl_->slot].load(kSC);
      for (;;) {
        if (detail::slot_state(cur) != kSlotActive ||
            detail::slot_epoch(cur) != impl_->epoch) {
          break;
        }
        if (h->pub_slots[impl_->slot].compare_exchange_weak(
                cur, detail::pack_slot(impl_->epoch, kSlotFree), kSC)) {
          break;
        }
      }
    }
    registry_remove(im->name, true, impl_->slot);
    impl_->lock.release();
    transaction.finish();
    close_channel(im);
    impl_->open = false;
  }
  impl_->slot = kInvalidSlot;
  impl_->epoch = 0;
  impl_->token = kOwnerNone;
}

bool Publisher::is_open() const { return impl_ && impl_->open; }

const std::string& Publisher::last_error() const {
  static const std::string empty;
  return impl_ ? impl_->last_error : empty;
}

uint32_t Publisher::slot() const {
  return (impl_ && impl_->open) ? impl_->slot : kInvalidSlot;
}

uint32_t Publisher::borrow_sized(uint32_t payload_size) {
  if (!impl_ || !impl_->open) {
#ifdef NMIPC_STABLE_API
    if (impl_) impl_->last_error = "publisher not open";
#endif
    return kInvalidChunk;
  }
  ChannelImpl* im = &impl_->channel;
  if (payload_size > im->options.chunk_size) {
#ifdef NMIPC_STABLE_API
    impl_->last_error = "payload exceeds topic capacity";
#endif
    return kInvalidChunk;
  }
#ifdef NMIPC_RESERVE_SEGMENTS
  // A thread-affine publisher exclusively owns its slot. Commit outside the
  // topic lock, then publish the monotonically increasing eligible prefix.
  // A dead writer never exposes an unbacked chunk; commit is idempotent.
  impl_->last_error.clear();
  ShmHeader* h = im->hdr;
  const uint32_t cap = im->options.publisher_chunk_limit;
  const uint32_t base = impl_->slot * im->slot_capacity();
  const uint64_t stride = chunk_stride(im->options.chunk_size);
  const uint32_t batch = static_cast<uint32_t>(stride >= 65536 ? 1 : 65536 / stride);
  bool swept = false;
  for (;;) {
    MetadataGuard transaction(im);
    if (!transaction) { impl_->last_error = im->last_error; return kInvalidChunk; }
    const uint32_t hint = h->chunk_hint.fetch_add(1, std::memory_order_relaxed);
    if (!swept && (hint & 255u) == 255u) { reclaim_locked(im); swept = true; }
    const uint32_t active = h->activated_chunks[impl_->slot].load(kSC);
    if (active > cap) { impl_->last_error = "invalid activated chunk count"; return kInvalidChunk; }
    // Prefer already backed, free chunks over new OS allocation.
    for (uint32_t k = 0; k < active; ++k) {
      const uint32_t i = base + ((hint % active) + k) % active;
      ChunkDesc* d = im->chunk_desc(i);
      uint64_t cur = d->state_owner.load(std::memory_order_relaxed);
      if (detail::chunk_state(cur) != kChunkFree || d->reader_mask.load(kSC) != 0) continue;
      if (d->state_owner.compare_exchange_strong(cur, detail::pack_chunk(kChunkLoaned, impl_->token), kSC)) {
        NMIPC_FAULT("pub_quota_claimed");
        h->pub_used[impl_->slot].fetch_add(1, std::memory_order_relaxed);
        d->payload_size.store(payload_size, std::memory_order_relaxed);
        d->sequence.store(h->publish_seq.fetch_add(1, std::memory_order_relaxed),
                          std::memory_order_relaxed);
        return i;
      }
    }
    if (!swept) { reclaim_locked(im); swept = true; continue; }
    if (active == cap) {
#ifdef NMIPC_STABLE_API
      impl_->last_error = "publisher capacity exhausted";
#endif
      return kInvalidChunk;
    }
    const uint32_t increment = batch < cap - active ? batch : cap - active;
    transaction.finish();
    NMIPC_FAULT("pub_before_commit");
#ifdef NMIPC_TEST_FAULTS
    if (std::getenv("NMIPC_FAIL_DATA_COMMIT")) {
      impl_->last_error = "injected data allocation failure";
      return kInvalidChunk;
    }
#endif
    if (!im->writable.commit_range(uint64_t(active) * stride,
                                  uint64_t(increment) * stride, &impl_->last_error))
      return kInvalidChunk;
    NMIPC_FAULT("pub_after_commit");
    // Slot owner is still alive and exclusive; a new epoch can retry
    // the same range if death occurred before this atomic store.
    h->activated_chunks[impl_->slot].store(active + increment, kSC);
    NMIPC_FAULT("pub_commit_advertised");
  }
#else
  MetadataGuard transaction(im);
  if (!transaction) return kInvalidChunk;
  ShmHeader* h = im->hdr;
#ifdef NMIPC_SEGMENTED
  const uint32_t n = im->slot_capacity();
  const uint32_t base = impl_->slot * n;
#else
  const uint32_t n = im->options.num_chunks;
  const uint32_t base = 0;
#endif
  const uint32_t hint = h->chunk_hint.fetch_add(1, std::memory_order_relaxed);
  const uint32_t start = hint % n;
  // Bounded periodic liveness sweep plus immediate retry on pool exhaustion.
  if ((hint & 255u) == 255u) reclaim_locked(im);
  for (int attempt = 0; attempt < 2; ++attempt) {
    if (h->pub_used[impl_->slot].load(std::memory_order_relaxed) >=
        im->options.publisher_chunk_limit) {
      // A dead reader may be holding this publisher's quota.
      if (attempt == 0) { reclaim_locked(im); continue; }
      return kInvalidChunk;
    }
    for (uint32_t k = 0; k < n; ++k) {
      const uint32_t i = base + (start + k) % n;
      ChunkDesc* d = im->chunk_desc(i);
      uint64_t cur = d->state_owner.load(std::memory_order_relaxed);
      if (detail::chunk_state(cur) != kChunkFree) continue;
      if (d->reader_mask.load(std::memory_order_relaxed) != 0) continue;
      if (d->state_owner.compare_exchange_strong(
              cur, detail::pack_chunk(kChunkLoaned, impl_->token), kSC)) {
        NMIPC_FAULT("pub_quota_claimed");
        h->pub_used[impl_->slot].fetch_add(1, std::memory_order_relaxed);
        d->payload_size.store(payload_size, std::memory_order_relaxed);
        d->sequence.store(h->publish_seq.fetch_add(1, std::memory_order_relaxed),
                          std::memory_order_relaxed);
        return i;
      }
    }
    if (attempt == 0) reclaim_locked(im);
  }
  return kInvalidChunk;
#endif
}

void* Publisher::payload_raw(uint32_t chunk_idx) {
  if (!impl_ || !impl_->open) return 0;
  ChannelImpl* im = &impl_->channel;
  if (chunk_idx >= im->options.num_chunks) return 0;
#ifdef NMIPC_SEGMENTED
  if (chunk_idx / im->slot_capacity() != im->writable_slot) return 0;
  return static_cast<uint8_t*>(im->writable.base()) +
         uint64_t(chunk_idx % im->slot_capacity()) * chunk_stride(im->options.chunk_size);
#else
  return im->chunk_data(chunk_idx);
#endif
}

bool Publisher::publish(uint32_t chunk_idx, uint32_t payload_size,
                        uint32_t* out_delivered) {
  if (out_delivered) *out_delivered = 0;
  if (!impl_ || !impl_->open) {
#ifdef NMIPC_STABLE_API
    if (impl_) impl_->last_error = "publisher not open";
#endif
    return false;
  }
  ChannelImpl* im = &impl_->channel;
#ifdef NMIPC_STABLE_API
  impl_->last_error.clear();
  if (chunk_idx >= im->options.num_chunks || payload_size > im->options.chunk_size) {
    impl_->last_error = "invalid chunk index or payload size";
    return false;
  }
#else
  if (chunk_idx >= im->options.num_chunks) return false;
  if (payload_size > im->options.chunk_size) return false;
#endif
  MetadataGuard transaction(im);
  if (!transaction) {
#ifdef NMIPC_STABLE_API
    impl_->last_error = im->last_error;
#endif
    return false;
  }

  ShmHeader* h = im->hdr;
  ChunkDesc* d = im->chunk_desc(chunk_idx);
  const uint64_t expected_loaned =
      detail::pack_chunk(kChunkLoaned, impl_->token);
  uint64_t cur = d->state_owner.load(kSC);
  if (cur != expected_loaned) {
#ifdef NMIPC_STABLE_API
    impl_->last_error = "invalid or no longer owned loan";
#endif
    return false;
  }
  h->pending_publish.store(chunk_idx, kSC);
  std::atomic_thread_fence(kSC);

  d->payload_size.store(payload_size, std::memory_order_relaxed);

  // Snapshot active subscribers while registration and reclaim are excluded.
  struct Target {
    uint32_t slot;
    uint32_t epoch;
  };
  Target targets[kMaxSubscribers];
  uint32_t nt = 0;
  uint64_t mask = 0;
  const uint64_t active = h->active_sub_mask.load(kSC);
  for (uint32_t s = 0; s < kMaxSubscribers; ++s) {
    if (!(active & (1ULL << s))) continue;
    const uint64_t sv = h->sub_slots[s].load(kSC);
    if (detail::slot_state(sv) != kSlotActive) continue;
    targets[nt].slot = s;
    targets[nt].epoch = detail::slot_epoch(sv);
    ++nt;
    mask |= (1ULL << s);
  }

  d->reader_mask.store(mask, kSC);
  NMIPC_FAULT("pub_mask_set");

  if (mask == 0) {
    // Nobody to deliver to: return the chunk straight to FREE.
    uint64_t expected = expected_loaned;
    if (free_owned_chunk(im, d, expected)) {
      return true;
    }
    return false;
  }

  // The journal identifies this chunk until delivery is complete.
  uint64_t expected = expected_loaned;
  if (!d->state_owner.compare_exchange_strong(
          expected, detail::pack_chunk(kChunkPublished, impl_->token), kSC)) {
    return false;
  }

  NMIPC_FAULT("pub_marked_published");
  uint32_t delivered = 0;
  for (uint32_t t = 0; t < nt; ++t) {
    const uint32_t s = targets[t].slot;
    // Slot generation is stable under the metadata lock.
    const uint64_t sv = h->sub_slots[s].load(kSC);
    const bool valid_target = detail::slot_state(sv) == kSlotActive &&
                              detail::slot_epoch(sv) == targets[t].epoch;
    if (valid_target) {
      if (ring_enqueue(im, s, chunk_idx, targets[t].epoch)) {
        ++delivered;
        NMIPC_FAULT("pub_first_enqueued");
        continue;
      }
      // Ring full: bounded queue overflow drops the message for this slow
      // subscriber only; its reader bit is cleared below.
      im->ring_meta(s)->dropped.fetch_add(1, std::memory_order_relaxed);
    }
    clear_reader_bit_and_maybe_free(im, chunk_idx, s);
  }

  NMIPC_FAULT("pub_fanout_complete");
  // Finish reference cleanup before releasing the metadata lock.
  {
    const uint64_t active_now = h->active_sub_mask.load(kSC);
    const uint64_t m = d->reader_mask.load(kSC);
    const uint64_t dead = m & ~active_now;
    if (dead) {
      const uint64_t after = d->reader_mask.fetch_and(~dead, kSC);
      if ((after & ~dead) == 0) try_free_published_chunk(im, chunk_idx);
    } else if (m == 0) {
      try_free_published_chunk(im, chunk_idx);
    }
  }

  if (out_delivered) *out_delivered = delivered;
  return true;
}

void Publisher::cancel(uint32_t chunk_idx) {
  if (!impl_ || !impl_->open) return;
  ChannelImpl* im = &impl_->channel;
  if (chunk_idx >= im->options.num_chunks) return;
  MetadataGuard transaction(im);
  if (!transaction) return;
  ChunkDesc* d = im->chunk_desc(chunk_idx);
  uint64_t expected = detail::pack_chunk(kChunkLoaned, impl_->token);
  if (free_owned_chunk(im, d, expected)) {
    d->reader_mask.store(0, std::memory_order_relaxed);
  }
}

Channel::Stats Publisher::stats() const {
  return (impl_ && impl_->open) ? stats_impl(&impl_->channel) : Channel::Stats();
}

Channel::ReclaimReport Publisher::reclaim_dead_peers() {
  return (impl_ && impl_->open) ? reclaim_impl(&impl_->channel)
                                : Channel::ReclaimReport();
}

// ===========================================================================
// Subscriber
// ===========================================================================
struct SubscriberImpl {
  ChannelImpl channel;
  std::string last_error;
  uint32_t slot;
  uint32_t epoch;
  os::SlotLock lock;
  bool open;

  SubscriberImpl() : slot(kInvalidSlot), epoch(0), open(false) {}
};

Subscriber::Subscriber() : impl_(new SubscriberImpl()) {}

Subscriber::~Subscriber() {
  close();
  delete impl_;
  impl_ = 0;
}

bool Subscriber::open(const std::string& channel_name,
                      const ChannelOptions& options
#ifdef NMIPC_CAPACITY_OPTIONS
                      , uint32_t depth_limit
#endif
                      ) {
  close();
  if (!open_channel(&impl_->channel, channel_name, options)) {
    impl_->last_error = impl_->channel.last_error;
    return false;
  }
  ChannelImpl* im = &impl_->channel;
#ifdef NMIPC_CAPACITY_OPTIONS
  if (depth_limit > im->options.subscriber_queue_limit) {
    impl_->last_error = "subscriber depth exceeds topic queue limit";
    close_channel(im);
    return false;
  }
  if (depth_limit == 0) depth_limit = im->options.subscriber_queue_limit;
#endif
  MetadataGuard transaction(im);
  if (!transaction) {
    impl_->last_error = im->last_error;
    transaction.finish();
    close_channel(im);
    return false;
  }
  ShmHeader* h = im->hdr;
  bool registered = false;

  for (int attempt = 0; attempt < 2 && !registered; ++attempt) {
    const uint32_t n = kMaxSubscribers;
    const uint32_t hint = h->sub_slot_hint.fetch_add(1, std::memory_order_relaxed) % n;
    for (uint32_t k = 0; k < n; ++k) {
      const uint32_t s = (hint + k) % n;
      const uint64_t v = h->sub_slots[s].load(kSC);
      if (detail::slot_state(v) != kSlotFree) continue;

      os::SlotLock sl;
      if (!sl.try_acquire(channel_name, false, s)) continue;

      uint32_t new_epoch = (detail::slot_epoch(v) + 1) & 0xFFFFFFu;
      if (new_epoch == 0) new_epoch = 1;
      uint64_t expected = v;
      if (!h->sub_slots[s].compare_exchange_strong(
              expected, detail::pack_slot(new_epoch, kSlotClaimed), kSC)) {
        continue;
      }

      NMIPC_FAULT("sub_slot_claimed");
      // Reset the ring while CLAIMED (not advertised yet).
      reset_ring(im, s);
#ifdef NMIPC_CAPACITY_OPTIONS
      im->ring_meta(s)->depth_limit.store(depth_limit, std::memory_order_relaxed);
#endif

      h->sub_slots[s].store(detail::pack_slot(new_epoch, kSlotActive), kSC);
      h->active_sub_mask.fetch_or(1ULL << s, kSC);

      impl_->slot = s;
      impl_->epoch = new_epoch;
      impl_->lock.move_from(sl);
      impl_->open = true;
      registry_add(channel_name, false, s);
      registered = true;
      break;
    }
    if (!registered && attempt == 0) {
      reclaim_locked(im);
    }
  }

  if (!registered) {
    impl_->last_error = "no free subscriber slot (all 64 busy or unreclaimed)";
    transaction.finish();
    close_channel(&impl_->channel);
    return false;
  }
  impl_->last_error.clear();
  return true;
}

void Subscriber::close() {
  if (!impl_) return;
  if (impl_->open) {
    ChannelImpl* im = &impl_->channel;
    MetadataGuard transaction(im);
    if (transaction) {
      ShmHeader* h = im->hdr;
      const uint64_t bit = 1ULL << impl_->slot;

      // Stop new deliveries first, then drop our reference from every chunk
      // (including unread ring entries and currently borrowed chunks).
      h->active_sub_mask.fetch_and(~bit, kSC);
      NMIPC_FAULT("sub_close_unadvertised");
      for (uint32_t c = 0; c < im->options.num_chunks; ++c) {
        ChunkDesc* d = im->chunk_desc(c);
        if (d->reader_mask.load(kSC) & bit) {
          clear_reader_bit_and_maybe_free(im, c, impl_->slot);
        }
      }

      uint64_t cur = h->sub_slots[impl_->slot].load(kSC);
      for (;;) {
        if (detail::slot_state(cur) != kSlotActive ||
            detail::slot_epoch(cur) != impl_->epoch) {
          break;
        }
        if (h->sub_slots[impl_->slot].compare_exchange_weak(
                cur, detail::pack_slot(impl_->epoch, kSlotFree), kSC)) {
          break;
        }
      }
    }
    registry_remove(im->name, false, impl_->slot);
    impl_->lock.release();
    transaction.finish();
    close_channel(im);
    impl_->open = false;
  }
  impl_->slot = kInvalidSlot;
  impl_->epoch = 0;
}

bool Subscriber::is_open() const { return impl_ && impl_->open; }

const std::string& Subscriber::last_error() const {
  static const std::string empty;
  return impl_ ? impl_->last_error : empty;
}

uint32_t Subscriber::slot() const {
  return (impl_ && impl_->open) ? impl_->slot : kInvalidSlot;
}

bool Subscriber::dequeue(uint32_t* out_chunk_idx) {
  if (!impl_ || !impl_->open || !out_chunk_idx) {
#ifdef NMIPC_STABLE_API
    if (impl_) impl_->last_error = "subscriber not open or invalid output argument";
#endif
    return false;
  }
#ifdef NMIPC_LAZY_SEGMENTS
  impl_->last_error.clear();
#endif
  ChannelImpl* im = &impl_->channel;
  MetadataGuard transaction(im);
  if (!transaction) {
#ifdef NMIPC_STABLE_API
    impl_->last_error = im->last_error;
#endif
    return false;
  }
  RingMeta* rm = im->ring_meta(impl_->slot);
  RingCell* cells = im->ring_cells(impl_->slot);
  const uint64_t mask = static_cast<uint64_t>(im->options.ring_capacity - 1);
  uint64_t pos = rm->dequeue_pos.load(std::memory_order_relaxed);
  for (;;) {
    RingCell& c = cells[pos & mask];
    const uint64_t seq = c.seq.load(std::memory_order_acquire);
    const int64_t diff = static_cast<int64_t>(seq) - static_cast<int64_t>(pos + 1);
    if (diff == 0) {
      im->hdr->pending_dequeue_pos.store(pos, kSC);
      im->hdr->pending_dequeue_slot.store(impl_->slot, kSC);
      std::atomic_thread_fence(kSC);
      if (rm->dequeue_pos.compare_exchange_weak(pos, pos + 1,
                                                std::memory_order_relaxed)) {
        NMIPC_FAULT("sub_dequeue_reserved");
        const uint32_t idx = c.chunk_idx.load(std::memory_order_relaxed);
        const uint32_t ep = c.epoch.load(std::memory_order_relaxed);
        c.seq.store(pos + mask + 1, std::memory_order_release);
        im->hdr->pending_dequeue_slot.store(kInvalidSlot, kSC);
        if (ep != impl_->epoch) {
          // Stale entry from a previous generation of this slot: discard.
          rm->dropped.fetch_add(1, std::memory_order_relaxed);
          pos = rm->dequeue_pos.load(std::memory_order_relaxed);
          continue;
        }
#ifdef NMIPC_LAZY_SEGMENTS
        // The dequeued reader bit pins the payload until release, including
        // during publisher death or slot reuse. No mapping I/O under lock.
        transaction.finish();
        if (idx >= im->options.num_chunks) {
          impl_->last_error = "invalid chunk index in receive queue";
          rm->dropped.fetch_add(1, std::memory_order_relaxed);
          return false;
        }
        NMIPC_FAULT("sub_data_mapping");
        if (!im->map_reader(idx / im->slot_capacity())) {
          impl_->last_error = im->last_error;
          rm->dropped.fetch_add(1, std::memory_order_relaxed);
          release(idx);
          return false;
        }
#endif
        rm->received.fetch_add(1, std::memory_order_relaxed);
        *out_chunk_idx = idx;
        return true;
      }
    } else if (diff < 0) {
      return false; // empty
    } else {
      pos = rm->dequeue_pos.load(std::memory_order_relaxed);
    }
  }
}

const void* Subscriber::payload_raw(uint32_t chunk_idx) const {
  if (!impl_ || !impl_->open) return 0;
  ChannelImpl* im = &impl_->channel;
  if (chunk_idx >= im->options.num_chunks) return 0;
  return im->chunk_data(chunk_idx);
}

uint32_t Subscriber::payload_size(uint32_t chunk_idx) const {
  if (!impl_ || !impl_->open) return 0;
  ChannelImpl* im = &impl_->channel;
  if (chunk_idx >= im->options.num_chunks) return 0;
  return im->chunk_desc(chunk_idx)->payload_size.load(std::memory_order_acquire);
}

void Subscriber::release(uint32_t chunk_idx) {
  if (!impl_ || !impl_->open) return;
  ChannelImpl* im = &impl_->channel;
  if (chunk_idx >= im->options.num_chunks) return;
  MetadataGuard transaction(im);
  if (!transaction) return;
  clear_reader_bit_and_maybe_free(im, chunk_idx, impl_->slot);
}

uint64_t Subscriber::received_count() const {
  if (!impl_ || !impl_->open) return 0;
  return impl_->channel.ring_meta(impl_->slot)->received.load(
      std::memory_order_relaxed);
}

uint64_t Subscriber::dropped_count() const {
  if (!impl_ || !impl_->open) return 0;
  return impl_->channel.ring_meta(impl_->slot)->dropped.load(
      std::memory_order_relaxed);
}

Channel::Stats Subscriber::stats() const {
  return (impl_ && impl_->open) ? stats_impl(&impl_->channel) : Channel::Stats();
}

Channel::ReclaimReport Subscriber::reclaim_dead_peers() {
  return (impl_ && impl_->open) ? reclaim_impl(&impl_->channel)
                                : Channel::ReclaimReport();
}

#endif // NMIPC_B9_BACKEND
} // namespace shm_ipc
