#ifndef SHM_IPC_IPC_HPP
#define SHM_IPC_IPC_HPP

#include "shm_ipc/shm_ipc.hpp"
#include <cstring>
#include <memory>
#include <new>
#include <utility>

// Recommended typed API. The original index-based API remains available.
// Queue operations do not wait for messages/space, but metadata locks may contend.
namespace shm_ipc {
namespace typed {

struct PublishResult {
  bool accepted;          // false: closed endpoint, no free chunk or invalid loan
  // accepted && delivered==0 is a valid publish (no peers or all queues full).
  uint32_t delivered;     // number of subscriber queues that accepted the message
  explicit operator bool() const { return accepted; }
};

#ifdef NMIPC_CAPACITY_OPTIONS
// Per-topic bounds, independent of message size and each other.
// Each publisher owns at most publisher_capacity outstanding messages.
struct TopicOptions {
  uint32_t publisher_capacity;
  uint32_t subscriber_queue_depth;
  TopicOptions(uint32_t capacity = 32, uint32_t depth = 32)
      : publisher_capacity(capacity), subscriber_queue_depth(depth) {}
};
#endif

namespace detail {
template<class T> struct Message {
  static_assert(std::is_trivial<T>::value && std::is_standard_layout<T>::value,
                "IPC messages must be trivial standard-layout types");
  static_assert(!std::is_pointer<T>::value && !std::is_member_pointer<T>::value &&
                !std::is_array<T>::value && !std::is_const<T>::value &&
                !std::is_volatile<T>::value,
                "Use a non-cv value or a struct containing only IPC-safe data");
  static_assert(alignof(T) <= 64, "IPC message alignment must not exceed 64 bytes");
  static_assert(sizeof(T) <= (1u << 20), "IPC message must fit in one chunk");
  static uint32_t bytes() {
    return sizeof(T) < 8 ? 8u : static_cast<uint32_t>(sizeof(T));
  }
};

// The first opener sets queue depth; later endpoints adopt the existing depth.
// Round up to a power of two, and allocate twice as many chunks as ring cells
// per subscriber. Validate the existing payload capacity before registration.
template<class T, class Endpoint>
bool open(std::shared_ptr<Endpoint>& ep, std::string& error,
          const std::string& name, uint32_t depth) {
  if (ep) {
    error = "endpoint already open; close before reopening";
    return false;
  }
  if (name.empty() || depth == 0 || depth > (1u << 19)) {
    error = "channel name must not be empty; queue depth must be 1..524288";
    return false;
  }
  uint32_t ring = 2;
  while (ring < depth) ring *= 2;
  #ifdef NMIPC_SEGMENTED
  // Experimental B: at least one reserved chunk in every publisher slot.
  ChannelOptions opts(ring * 2 < kMaxPublishers ? kMaxPublishers : ring * 2,
                      Message<T>::bytes(), ring);
#else
  ChannelOptions opts(ring * 2, Message<T>::bytes(), ring);
#endif
  Channel anchor;
  if (!anchor.open(name, opts)) {
    error = anchor.last_error();
    return false;
  }
  const ChannelOptions effective = anchor.effective_options();
  if (effective.chunk_size != Message<T>::bytes()) {
    error = "channel payload capacity does not match message type";
    return false;
  }
  std::shared_ptr<Endpoint> next = std::make_shared<Endpoint>();
  if (!next->open(name, effective)) {
    error = next->last_error();
    return false;
  }
  ep.swap(next);
  error.clear();
  return true;
}
#ifdef NMIPC_CAPACITY_OPTIONS
inline bool open_endpoint(shm_ipc::Publisher& ep, const std::string& name,
                          const ChannelOptions& options, uint32_t) {
  return ep.open(name, options);
}
inline bool open_endpoint(shm_ipc::Subscriber& ep, const std::string& name,
                          const ChannelOptions& options, uint32_t depth) {
  return ep.open(name, options, depth);
}

template<class T, class Endpoint>
bool open_capacity(std::shared_ptr<Endpoint>& ep, std::string& error,
                   const std::string& name, const TopicOptions& config,
                   bool explicit_config, uint32_t depth = 0) {
  if (ep) {
    error = "endpoint already open; close before reopening";
    return false;
  }
  const uint32_t capacity = config.publisher_capacity;
  const uint32_t limit = config.subscriber_queue_depth;
  if (name.empty() || capacity == 0 || capacity > (1u << 20) / kMaxPublishers ||
      limit == 0 || limit > (1u << 19) || (explicit_config && depth > limit)) {
    error = "invalid topic capacity or subscriber depth";
    return false;
  }
  uint32_t ring = 2;
  while (ring < limit) ring *= 2;
  const ChannelOptions requested(capacity * kMaxPublishers, Message<T>::bytes(),
                                 ring, capacity, limit);
  Channel anchor;
  if (!anchor.open(name, requested)) {
    error = anchor.last_error();
    return false;
  }
  const ChannelOptions effective = anchor.effective_options();
  if (effective.chunk_size != Message<T>::bytes()) {
    error = "channel payload capacity does not match message type";
    return false;
  }
  if (explicit_config && (effective.publisher_chunk_limit != capacity ||
                          effective.subscriber_queue_limit != limit)) {
    error = "topic capacity mismatch; use matching TopicOptions or open(name)";
    return false;
  }
  std::shared_ptr<Endpoint> next = std::make_shared<Endpoint>();
  if (!open_endpoint(*next, name, effective, depth)) {
    error = next->last_error();
    return false;
  }
  ep.swap(next);
  error.clear();
  return true;
}
#endif
} // namespace detail

template<class T> class Publisher;
template<class T> class Subscriber;

// Unpublished loans are cancelled automatically. Move-only, thread-affine.
template<class T> class Loan {
 public:
  Loan() : index_(kInvalidChunk) {}
  ~Loan() { reset(); }
  Loan(const Loan&) = delete;
  Loan& operator=(const Loan&) = delete;
  Loan(Loan&& other) noexcept : ep_(std::move(other.ep_)), index_(other.index_) {
    other.index_ = kInvalidChunk;
  }
  Loan& operator=(Loan&& other) noexcept {
    if (this != &other) {
      reset();
      ep_ = std::move(other.ep_);
      index_ = other.index_;
      other.index_ = kInvalidChunk;
    }
    return *this;
  }
  explicit operator bool() const { return static_cast<bool>(ep_); }
  T* get() const { return ep_ ? ep_->template payload<T>(index_) : 0; }
  T& operator*() const { return *get(); }
  T* operator->() const { return get(); }

  PublishResult publish() {
    PublishResult result = {false, 0};
    if (ep_) {
      result.accepted = ep_->template publish<T>(index_, &result.delivered);
      if (!result.accepted) ep_->cancel(index_);
      ep_.reset();
      index_ = kInvalidChunk;
    }
    return result;
  }

  void reset() noexcept {
    if (ep_) ep_->cancel(index_);
    ep_.reset();
    index_ = kInvalidChunk;
  }
 private:
  friend class Publisher<T>;
  Loan(const std::shared_ptr<shm_ipc::Publisher>& ep, uint32_t index)
      : ep_(ep), index_(index) {
    // Begin the lifetime of a trivial T without zeroing the payload.
    ::new (static_cast<void*>(get())) T;
  }
  std::shared_ptr<shm_ipc::Publisher> ep_;
  uint32_t index_;
};

// Received samples pin the chunk until destruction/reset. Move-only.
template<class T> class Sample {
 public:
  Sample() : index_(kInvalidChunk) {}
  ~Sample() { reset(); }
  Sample(const Sample&) = delete;
  Sample& operator=(const Sample&) = delete;
  Sample(Sample&& other) noexcept : ep_(std::move(other.ep_)), index_(other.index_) {
    other.index_ = kInvalidChunk;
  }
  Sample& operator=(Sample&& other) noexcept {
    if (this != &other) {
      reset();
      ep_ = std::move(other.ep_);
      index_ = other.index_;
      other.index_ = kInvalidChunk;
    }
    return *this;
  }
  explicit operator bool() const { return static_cast<bool>(ep_); }
  const T* get() const { return ep_ ? ep_->template payload<T>(index_) : 0; }
  const T& operator*() const { return *get(); }
  const T* operator->() const { return get(); }
  void reset() noexcept {
    if (ep_) ep_->release(index_);
    ep_.reset();
    index_ = kInvalidChunk;
  }
 private:
  friend class Subscriber<T>;
  Sample(const std::shared_ptr<shm_ipc::Subscriber>& ep, uint32_t index)
      : ep_(ep), index_(index) {}
  std::shared_ptr<shm_ipc::Subscriber> ep_;
  uint32_t index_;
};

template<class T> class Publisher : private detail::Message<T> {
 public:
  Publisher() {}
  Publisher(const Publisher&) = delete;
  Publisher& operator=(const Publisher&) = delete;
#ifdef NMIPC_CAPACITY_OPTIONS
  bool open(const std::string& channel) {
    return detail::open_capacity<T>(ep_, error_, channel, TopicOptions(), false);
  }
  bool open(const std::string& channel, const TopicOptions& options) {
    return detail::open_capacity<T>(ep_, error_, channel, options, true);
  }
  // Legacy overload retains B4 first-opener sizing semantics.
  bool open(const std::string& channel, uint32_t queue_depth) {
    return detail::open<T>(ep_, error_, channel, queue_depth);
  }
#else
  bool open(const std::string& channel, uint32_t queue_depth = 256) {
    return detail::open<T>(ep_, error_, channel, queue_depth);
  }
#endif
  // Outstanding loans keep their original endpoint alive until released.
  void close() { ep_.reset(); }
  bool is_open() const { return static_cast<bool>(ep_); }
  const std::string& last_error() const { return error_; }

  Loan<T> loan() {
    if (!ep_) {
#ifdef NMIPC_STABLE_API
      error_ = "publisher not open";
#endif
      return Loan<T>();
    }
    const uint32_t i = ep_->template borrow<T>();
#ifdef NMIPC_RESERVE_SEGMENTS
    error_ = ep_->last_error();
#endif
    return i == kInvalidChunk ? Loan<T>() : Loan<T>(ep_, i);
  }
  PublishResult publish(const T& message) {
    Loan<T> item = loan();
    if (item) std::memcpy(item.get(), &message, sizeof(T));
    const PublishResult result = item.publish();
#ifdef NMIPC_STABLE_API
    if (!result.accepted && error_.empty())
      error_ = ep_ && !ep_->last_error().empty() ? ep_->last_error() : "publish failed";
#endif
    return result;
  }
 private:
  std::shared_ptr<shm_ipc::Publisher> ep_;
  std::string error_;
};

template<class T> class Subscriber : private detail::Message<T> {
 public:
  Subscriber() {}
  Subscriber(const Subscriber&) = delete;
  Subscriber& operator=(const Subscriber&) = delete;
#ifdef NMIPC_CAPACITY_OPTIONS
  bool open(const std::string& channel) {
    return detail::open_capacity<T>(ep_, error_, channel, TopicOptions(), false);
  }
  bool open(const std::string& channel, const TopicOptions& options, uint32_t depth = 0) {
    return detail::open_capacity<T>(ep_, error_, channel, options, true, depth);
  }
  // Legacy overload retains B4 first-opener sizing semantics.
  bool open(const std::string& channel, uint32_t queue_depth) {
    return detail::open<T>(ep_, error_, channel, queue_depth);
  }
#else
  bool open(const std::string& channel, uint32_t queue_depth = 256) {
    return detail::open<T>(ep_, error_, channel, queue_depth);
  }
#endif
  // Outstanding samples keep their original endpoint alive until released.
  void close() { ep_.reset(); }
  bool is_open() const { return static_cast<bool>(ep_); }
  const std::string& last_error() const { return error_; }

  Sample<T> take() {
    uint32_t i;
    if (!ep_) {
#ifdef NMIPC_STABLE_API
      error_ = "subscriber not open";
#endif
      return Sample<T>();
    }
    if (!ep_->dequeue(&i)) {
#ifdef NMIPC_LAZY_SEGMENTS
      error_ = ep_->last_error();
#endif
      return Sample<T>();
    }
#ifdef NMIPC_LAZY_SEGMENTS
    error_.clear();
#endif
    if (ep_->payload_size(i) != sizeof(T)) {
      ep_->release(i);
      error_ = "received payload size does not match message type";
      return Sample<T>();
    }
    return Sample<T>(ep_, i);
  }
  bool receive(T& message) {
    Sample<T> item = take();
    if (!item) return false;
    std::memcpy(&message, item.get(), sizeof(T));
    return true;
  }
  uint64_t dropped_count() const { return ep_ ? ep_->dropped_count() : 0; }
 private:
  std::shared_ptr<shm_ipc::Subscriber> ep_;
  std::string error_;
};

} // namespace typed
} // namespace shm_ipc
#endif
