// Platform abstraction for:
//   * shared memory segment creation / attachment / unlinking
//   * cross-process initialization and metadata lock
//   * per-endpoint-slot liveness lock (kernel-released on process death)
//
// Linux implementation: shm_open/ftruncate/mmap + fcntl(F_SETLK) lock files.
// Windows implementation: CreateFileMappingA/MapViewOfFile + named Mutex
// (CreateMutexA; the kernel reports WAIT_ABANDONED / releases on crash).

#ifndef SHM_IPC_OS_LAYER_HPP
#define SHM_IPC_OS_LAYER_HPP

#include <cstdint>
#include <string>

namespace shm_ipc {
namespace os {

class SharedMemory {
 public:
  SharedMemory();
  ~SharedMemory();
  SharedMemory(const SharedMemory&) = delete;
  SharedMemory& operator=(const SharedMemory&) = delete;

  // Try to map an already-existing segment. Returns false if it does not exist
  // (or cannot be opened/mapped).
  bool open_existing(const std::string& shm_name, std::string* error, bool read_only = false);

  // Create a brand new segment with the given size. Refuse an existing
  // object to prevent reinitializing a live mapping.
  bool create(const std::string& shm_name, uint64_t size, std::string* error, bool read_only = false);

  // Remove the global name of the segment. POSIX: shm_unlink. Windows: no-op
  // (named mappings disappear when the last handle closes).
  static bool unlink(const std::string& shm_name);

#if defined(_WIN32) && defined(NMIPC_HANDLE_SEGMENTS)
  bool pin_section(const std::string& name, uint64_t size, bool create, std::string* error);
  bool map_pinned_read_only(std::string* error);
#elif defined(NMIPC_LAZY_SEGMENTS)
  // Persistent until explicit cleanup, even if every data mapping closes.
  bool create_data(const std::string& name, uint64_t size, std::string* error);
  bool open_data(const std::string& name, uint64_t size, std::string* error, bool read_only);
  static bool unlink_data(const std::string& name);
#endif
#ifdef NMIPC_RESERVE_SEGMENTS
  // Allocate physical backing for a bounded subrange before loaning it.
  bool commit_range(uint64_t offset, uint64_t bytes, std::string* error);
#ifdef _WIN32
  bool open_reserved_writer(const std::string& name, uint64_t size, std::string* error);
#endif
#endif
  void close();
  void* base() const { return base_; }
  uint64_t size() const { return size_; }
  bool is_open() const { return base_ != 0; }
#ifdef _WIN32
  bool has_handle() const { return mapping_ != 0; }
#endif

 private:
  void* base_;
  uint64_t size_;
#ifdef _WIN32
  void* mapping_; // HANDLE
#else
  int fd_;
#endif
};

class InitLock {
 public:
  InitLock();
  ~InitLock();
  InitLock(const InitLock&) = delete;
  InitLock& operator=(const InitLock&) = delete;

  // Acquire the channel-wide creation/metadata lock (blocking).
  bool lock(const std::string& channel, std::string* error);
  void unlock();
  void reset(); // release and close the cached kernel handle

 private:
  bool held_;
  std::string channel_;
#ifdef _WIN32
  void* mutex_; // HANDLE
#else
  int fd_;
#endif
};

// Per-slot liveness lock. A live Publisher/Subscriber acquires the lock for its
// slot and holds it for its whole lifetime. The OS releases it automatically
// if the owning process dies, which is what makes crash detection reliable.
class SlotLock {
 public:
  SlotLock();
  ~SlotLock();
  SlotLock(const SlotLock&) = delete;
  SlotLock& operator=(const SlotLock&) = delete;

  // Non-blocking attempt to acquire the lock for (is_publisher, slot).
  bool try_acquire(const std::string& channel, bool is_publisher, uint32_t slot);
  void release();
  bool held() const;
  void move_from(SlotLock& other);

  // Probe whether some live process currently holds the slot lock.
  static bool is_held_alive(const std::string& channel, bool is_publisher,
                            uint32_t slot);

 private:
#ifdef _WIN32
  void* mutex_; // HANDLE
#else
  int fd_;
#endif
};

} // namespace os
} // namespace shm_ipc

#endif // SHM_IPC_OS_LAYER_HPP
