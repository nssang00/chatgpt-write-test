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
  l.chunk_desc_offset = off;
  off = align_up(off + static_cast<uint64_t>(o.num_chunks) * sizeof(ChunkDesc), 64);
  l.chunk_data_offset = off;
  off = align_up(off + static_cast<uint64_t>(o.num_chunks) * chunk_stride(o.chunk_size), 64);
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
  if (o.chunk_size < 8 || o.chunk_size > (1u << 20)) return false;
  if (o.ring_capacity < 2 || o.ring_capacity > (1u << 20)) return false;
  if ((o.ring_capacity & (o.ring_capacity - 1)) != 0) return false;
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

} // namespace

// ---------------------------------------------------------------------------
// ChannelImpl
// ---------------------------------------------------------------------------
struct ChannelImpl {
  std::string name;
  std::string last_error;
  ChannelOptions options;
  Layout layout;
  os::SharedMemory seg;
  ShmHeader* hdr;
  uint8_t* bytes;

  ChannelImpl() : hdr(0), bytes(0) {}

  bool is_open() const { return hdr != 0; }

  ChunkDesc* chunk_desc(uint32_t i) const {
    return reinterpret_cast<ChunkDesc*>(bytes + layout.chunk_desc_offset) + i;
  }
  uint8_t* chunk_data(uint32_t i) const {
    return bytes + layout.chunk_data_offset +
           static_cast<uint64_t>(i) * chunk_stride(options.chunk_size);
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
  }
  rm->enqueue_pos.store(0, std::memory_order_release);
  rm->dequeue_pos.store(0, std::memory_order_release);
  rm->dropped.store(0, std::memory_order_relaxed);
  rm->received.store(0, std::memory_order_relaxed);
}

void init_fresh_segment(ChannelImpl* im, const Layout& l,
                        const ChannelOptions& o) {
  std::memset(im->bytes, 0, static_cast<size_t>(l.total_size));
  ShmHeader* h = im->hdr;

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
  h->total_size.store(l.total_size, std::memory_order_relaxed);
  h->chunk_desc_offset.store(l.chunk_desc_offset, std::memory_order_relaxed);
  h->chunk_data_offset.store(l.chunk_data_offset, std::memory_order_relaxed);
  h->ring_meta_offset.store(l.ring_meta_offset, std::memory_order_relaxed);
  h->ring_cells_offset.store(l.ring_cells_offset, std::memory_order_relaxed);
  h->active_pub_mask.store(0, std::memory_order_relaxed);
  h->active_sub_mask.store(0, std::memory_order_relaxed);
  h->chunk_hint.store(0, std::memory_order_relaxed);
  h->pub_slot_hint.store(0, std::memory_order_relaxed);
  h->sub_slot_hint.store(0, std::memory_order_relaxed);
  h->reserved0.store(0, std::memory_order_relaxed);
  h->publish_seq.store(0, std::memory_order_relaxed);
  h->reclaim_rounds.store(0, std::memory_order_relaxed);

  for (uint32_t i = 0; i < kMaxPublishers; ++i) {
    h->pub_slots[i].store(detail::pack_slot(0, kSlotFree),
                          std::memory_order_relaxed);
  }
  for (uint32_t i = 0; i < kMaxSubscribers; ++i) {
    h->sub_slots[i].store(detail::pack_slot(0, kSlotFree),
                          std::memory_order_relaxed);
  }
  for (uint32_t c = 0; c < o.num_chunks; ++c) {
    ChunkDesc* d = im->chunk_desc(c);
    d->state_owner.store(detail::pack_chunk(kChunkFree, kOwnerNone),
                         std::memory_order_relaxed);
    d->reader_mask.store(0, std::memory_order_relaxed);
    d->payload_size.store(0, std::memory_order_relaxed);
    d->sequence.store(0, std::memory_order_relaxed);
  }
  for (uint32_t s = 0; s < kMaxSubscribers; ++s) {
    reset_ring(im, s);
  }

  // Publish the fully initialized header (magic + version + init_state=READY).
  h->init_state.store(kInitReady, std::memory_order_release);
}

bool open_channel(ChannelImpl* im, const std::string& name,
                  const ChannelOptions& requested) {
  im->name = name;
  im->last_error.clear();
  if (!valid_options(requested)) {
    im->last_error = "invalid ChannelOptions (chunks/chunk_size/ring_capacity)";
    return false;
  }

  os::InitLock init_lock;
  std::string err;
  if (!init_lock.lock(name, &err)) {
    im->last_error = err;
    return false;
  }

  const std::string shm = detail::shm_name_for_channel(name);
  bool attached = false;

  if (im->seg.open_existing(shm, &err)) {
    const uint64_t sz = im->seg.size();
    if (sz >= sizeof(ShmHeader)) {
      ShmHeader* h = reinterpret_cast<ShmHeader*>(im->seg.base());
      const uint32_t magic = h->magic.load(std::memory_order_acquire);
      const uint32_t ver = h->version.load(std::memory_order_acquire);
      const uint32_t ist = h->init_state.load(std::memory_order_acquire);
      if (magic == kMagic && ver == kVersion && ist == kInitReady) {
        ChannelOptions eff;
        eff.num_chunks = h->num_chunks.load(std::memory_order_acquire);
        eff.chunk_size = h->chunk_size.load(std::memory_order_acquire);
        eff.ring_capacity = h->ring_capacity.load(std::memory_order_acquire);
        Layout l;
        l.chunk_desc_offset = h->chunk_desc_offset.load(std::memory_order_acquire);
        l.chunk_data_offset = h->chunk_data_offset.load(std::memory_order_acquire);
        l.ring_meta_offset = h->ring_meta_offset.load(std::memory_order_acquire);
        l.ring_cells_offset = h->ring_cells_offset.load(std::memory_order_acquire);
        l.total_size = h->total_size.load(std::memory_order_acquire);
        if (valid_options(eff) && l.total_size <= sz) {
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
    if (!attached) {
      // Stale / partially initialized / incompatible segment. Safe to drop it:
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
    im->options = requested;
    im->layout = l;
    im->hdr = reinterpret_cast<ShmHeader*>(im->seg.base());
    im->bytes = static_cast<uint8_t*>(im->seg.base());
    init_fresh_segment(im, l, requested);
  }

  init_lock.unlock();
  return true;
}

void close_channel(ChannelImpl* im) {
  im->seg.close();
  im->hdr = 0;
  im->bytes = 0;
}

bool try_free_published_chunk(ChannelImpl* im, uint32_t idx) {
  ChunkDesc* d = im->chunk_desc(idx);
  uint64_t cur = d->state_owner.load(kSC);
  for (;;) {
    if (detail::chunk_state(cur) != kChunkPublished) return false;
    if (d->reader_mask.load(kSC) != 0) return false;
    if (d->state_owner.compare_exchange_weak(
            cur, detail::pack_chunk(kChunkFree, kOwnerNone), kSC)) {
      d->payload_size.store(0, std::memory_order_relaxed);
      d->sequence.store(0, std::memory_order_relaxed);
      return true;
    }
  }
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
  for (;;) {
    RingCell& c = cells[pos & mask];
    const uint64_t seq = c.seq.load(std::memory_order_acquire);
    const int64_t diff = static_cast<int64_t>(seq) - static_cast<int64_t>(pos);
    if (diff == 0) {
      if (rm->enqueue_pos.compare_exchange_weak(pos, pos + 1,
                                                std::memory_order_relaxed)) {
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

// ---------------------------------------------------------------------------
// Reclaim dead peers
// ---------------------------------------------------------------------------
Channel::ReclaimReport reclaim_impl(ChannelImpl* im) {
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

    for (uint32_t c = 0; c < num_chunks; ++c) {
      ChunkDesc* d = im->chunk_desc(c);
      // LOANED chunk owned by the dead publisher -> reclaim to FREE.
      uint64_t expected = detail::pack_chunk(kChunkLoaned, token);
      if (d->state_owner.compare_exchange_strong(
              expected, detail::pack_chunk(kChunkFree, kOwnerNone), kSC)) {
        d->payload_size.store(0, std::memory_order_relaxed);
        d->sequence.store(0, std::memory_order_relaxed);
        d->reader_mask.store(0, std::memory_order_relaxed);
        ++rep.reclaimed_loaned_chunks;
        continue;
      }
      // PUBLISHED chunk owned by the dead publisher with no readers -> FREE.
      uint64_t cur = d->state_owner.load(kSC);
      if (detail::chunk_state(cur) == kChunkPublished &&
          detail::chunk_owner(cur) == token && d->reader_mask.load(kSC) == 0) {
        if (d->state_owner.compare_exchange_strong(
                cur, detail::pack_chunk(kChunkFree, kOwnerNone), kSC)) {
          d->payload_size.store(0, std::memory_order_relaxed);
          d->sequence.store(0, std::memory_order_relaxed);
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
      if ((after & ~bit) == 0) {
        // Last reader gone: free if the chunk was PUBLISHED. (If LOANED, the
        // live publisher's post-publish cleanup sees reader_mask == 0.)
        uint64_t cur = d->state_owner.load(kSC);
        if (detail::chunk_state(cur) == kChunkPublished) {
          if (d->state_owner.compare_exchange_strong(
                  cur, detail::pack_chunk(kChunkFree, kOwnerNone), kSC)) {
            d->payload_size.store(0, std::memory_order_relaxed);
            d->sequence.store(0, std::memory_order_relaxed);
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
  return s;
}

} // namespace

// ===========================================================================
// Public Channel
// ===========================================================================
Channel::Channel() : impl_(new ChannelImpl()) {}

Channel::~Channel() {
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

      uint32_t new_epoch = (detail::slot_epoch(v) + 1) & 0xFFFFFFu;
      if (new_epoch == 0) new_epoch = 1;
      uint64_t expected = v;
      if (!h->pub_slots[s].compare_exchange_strong(
              expected, detail::pack_slot(new_epoch, kSlotClaimed), kSC)) {
        continue; // sl destructor releases the lock
      }

      // Claimed: activate, then advertise in active_pub_mask.
      h->pub_slots[s].store(detail::pack_slot(new_epoch, kSlotActive),
                            kSC);
      h->active_pub_mask.fetch_or(1ULL << s, kSC);

      impl_->slot = s;
      impl_->epoch = new_epoch;
      impl_->token = detail::make_owner_token(s, new_epoch);
      impl_->lock.move_from(sl);
      impl_->open = true;
      registry_add(channel_name, true, s);
      registered = true;
      break;
    }
    if (!registered && attempt == 0) {
      // Pool full: try reclaiming crashed peers once, then retry.
      reclaim_impl(im);
    }
  }

  if (!registered) {
    impl_->last_error = "no free publisher slot (all 64 busy or unreclaimed)";
    close_channel(&impl_->channel);
    return false;
  }
  impl_->last_error.clear();
  return true;
}

void Publisher::close() {
  if (!impl_) return;
  if (impl_->open) {
    ChannelImpl* im = &impl_->channel;
    ShmHeader* h = im->hdr;

    // Cancel any LOANED chunks still owned by this publisher.
    for (uint32_t c = 0; c < im->options.num_chunks; ++c) {
      ChunkDesc* d = im->chunk_desc(c);
      uint64_t expected = detail::pack_chunk(kChunkLoaned, impl_->token);
      if (d->state_owner.compare_exchange_strong(
              expected, detail::pack_chunk(kChunkFree, kOwnerNone), kSC)) {
        d->payload_size.store(0, std::memory_order_relaxed);
        d->sequence.store(0, std::memory_order_relaxed);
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
    registry_remove(im->name, true, impl_->slot);
    impl_->lock.release();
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
  if (!impl_ || !impl_->open) return kInvalidChunk;
  ChannelImpl* im = &impl_->channel;
  if (payload_size > im->options.chunk_size) return kInvalidChunk;
  ShmHeader* h = im->hdr;
  const uint32_t n = im->options.num_chunks;
  const uint32_t start = h->chunk_hint.fetch_add(1, std::memory_order_relaxed) % n;
  for (uint32_t k = 0; k < n; ++k) {
    const uint32_t i = (start + k) % n;
    ChunkDesc* d = im->chunk_desc(i);
    uint64_t cur = d->state_owner.load(std::memory_order_relaxed);
    if (detail::chunk_state(cur) != kChunkFree) continue;
    if (d->reader_mask.load(std::memory_order_relaxed) != 0) continue;
    d->payload_size.store(payload_size, std::memory_order_relaxed);
    if (d->state_owner.compare_exchange_strong(
            cur, detail::pack_chunk(kChunkLoaned, impl_->token), kSC)) {
      d->sequence.store(h->publish_seq.fetch_add(1, std::memory_order_relaxed),
                        std::memory_order_relaxed);
      return i;
    }
  }
  return kInvalidChunk;
}

void* Publisher::payload_raw(uint32_t chunk_idx) {
  if (!impl_ || !impl_->open) return 0;
  ChannelImpl* im = &impl_->channel;
  if (chunk_idx >= im->options.num_chunks) return 0;
  return im->chunk_data(chunk_idx);
}

bool Publisher::publish(uint32_t chunk_idx, uint32_t payload_size,
                        uint32_t* out_delivered) {
  if (out_delivered) *out_delivered = 0;
  if (!impl_ || !impl_->open) return false;
  ChannelImpl* im = &impl_->channel;
  if (chunk_idx >= im->options.num_chunks) return false;
  if (payload_size > im->options.chunk_size) return false;

  ShmHeader* h = im->hdr;
  ChunkDesc* d = im->chunk_desc(chunk_idx);
  const uint64_t expected_loaned =
      detail::pack_chunk(kChunkLoaned, impl_->token);
  uint64_t cur = d->state_owner.load(kSC);
  if (cur != expected_loaned) return false;

  d->payload_size.store(payload_size, std::memory_order_relaxed);

  // Snapshot currently active subscribers (slot + epoch) under seq_cst so that
  // concurrent unregister/crash cleanup is ordered with the post-publish
  // dead-bit sweep below.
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

  if (mask == 0) {
    // Nobody to deliver to: return the chunk straight to FREE.
    uint64_t expected = expected_loaned;
    if (d->state_owner.compare_exchange_strong(
            expected, detail::pack_chunk(kChunkFree, kOwnerNone), kSC)) {
      d->payload_size.store(0, std::memory_order_relaxed);
      d->sequence.store(0, std::memory_order_relaxed);
      return true;
    }
    return false;
  }

  // LOANED -> PUBLISHED (single ABA-safe CAS; owner token stays in the desc).
  uint64_t expected = expected_loaned;
  if (!d->state_owner.compare_exchange_strong(
          expected, detail::pack_chunk(kChunkPublished, impl_->token), kSC)) {
    return false;
  }

  uint32_t delivered = 0;
  for (uint32_t t = 0; t < nt; ++t) {
    const uint32_t s = targets[t].slot;
    // Re-validate subscriber slot right before enqueueing.
    const uint64_t sv = h->sub_slots[s].load(kSC);
    const bool valid_target = detail::slot_state(sv) == kSlotActive &&
                              detail::slot_epoch(sv) == targets[t].epoch;
    if (valid_target) {
      if (ring_enqueue(im, s, chunk_idx, targets[t].epoch)) {
        ++delivered;
        continue;
      }
      // Ring full: bounded queue overflow drops the message for this slow
      // subscriber only; its reader bit is cleared below.
      im->ring_meta(s)->dropped.fetch_add(1, std::memory_order_relaxed);
    }
    clear_reader_bit_and_maybe_free(im, chunk_idx, s);
  }

  // Post-publish cleanup: clear bits belonging to subscribers that became
  // inactive while we were publishing, and free if no readers remain.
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
  ChunkDesc* d = im->chunk_desc(chunk_idx);
  uint64_t expected = detail::pack_chunk(kChunkLoaned, impl_->token);
  if (d->state_owner.compare_exchange_strong(
          expected, detail::pack_chunk(kChunkFree, kOwnerNone), kSC)) {
    d->payload_size.store(0, std::memory_order_relaxed);
    d->sequence.store(0, std::memory_order_relaxed);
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
                      const ChannelOptions& options) {
  close();
  if (!open_channel(&impl_->channel, channel_name, options)) {
    impl_->last_error = impl_->channel.last_error;
    return false;
  }
  ChannelImpl* im = &impl_->channel;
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

      // Reset the ring while CLAIMED (not advertised yet).
      reset_ring(im, s);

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
      reclaim_impl(im);
    }
  }

  if (!registered) {
    impl_->last_error = "no free subscriber slot (all 64 busy or unreclaimed)";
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
    ShmHeader* h = im->hdr;
    const uint64_t bit = 1ULL << impl_->slot;

    // Stop new deliveries first, then drop our reference from every chunk
    // (including unread ring entries and currently borrowed chunks).
    h->active_sub_mask.fetch_and(~bit, kSC);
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
    registry_remove(im->name, false, impl_->slot);
    impl_->lock.release();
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
  if (!impl_ || !impl_->open || !out_chunk_idx) return false;
  ChannelImpl* im = &impl_->channel;
  RingMeta* rm = im->ring_meta(impl_->slot);
  RingCell* cells = im->ring_cells(impl_->slot);
  const uint64_t mask = static_cast<uint64_t>(im->options.ring_capacity - 1);
  uint64_t pos = rm->dequeue_pos.load(std::memory_order_relaxed);
  for (;;) {
    RingCell& c = cells[pos & mask];
    const uint64_t seq = c.seq.load(std::memory_order_acquire);
    const int64_t diff = static_cast<int64_t>(seq) - static_cast<int64_t>(pos + 1);
    if (diff == 0) {
      if (rm->dequeue_pos.compare_exchange_weak(pos, pos + 1,
                                                std::memory_order_relaxed)) {
        const uint32_t idx = c.chunk_idx.load(std::memory_order_relaxed);
        const uint32_t ep = c.epoch.load(std::memory_order_relaxed);
        c.seq.store(pos + mask + 1, std::memory_order_release);
        if (ep != impl_->epoch) {
          // Stale entry from a previous generation of this slot: discard.
          rm->dropped.fetch_add(1, std::memory_order_relaxed);
          pos = rm->dequeue_pos.load(std::memory_order_relaxed);
          continue;
        }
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

} // namespace shm_ipc
