// POSIX (Linux/macOS) OS layer:
//   SharedMemory : shm_open / ftruncate / mmap / shm_unlink
//   InitLock     : flock(LOCK_EX) on a channel metadata lock file
//   SlotLock     : fcntl(F_SETLK) advisory lock per endpoint slot; the kernel
//                  releases the lock automatically when the owning process
//                  dies (including SIGKILL), so liveness can be probed with
//                  F_GETLK without ever taking the lock.

#ifndef _WIN32

#include "os_layer.hpp"
#include "name_util.hpp"
#include "fault_hook.hpp"
#ifdef NMIPC_B9_BACKEND
#include <chrono>
#include <thread>
#endif

#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

namespace shm_ipc {
namespace os {

namespace {

void set_cloexec(int fd) {
  int flags = ::fcntl(fd, F_GETFD);
  if (flags >= 0) ::fcntl(fd, F_SETFD, flags | FD_CLOEXEC);
}

bool set_lock(int fd, short type, bool blocking, int* out_errno) {
  struct flock fl;
  std::memset(&fl, 0, sizeof(fl));
  fl.l_type = type;
  fl.l_whence = SEEK_SET;
  fl.l_start = 0;
  fl.l_len = 0; // whole file
  for (;;) {
    int rc = ::fcntl(fd, blocking ? F_SETLKW : F_SETLK, &fl);
    if (rc == 0) return true;
    if (errno == EINTR) continue;
    if (out_errno) *out_errno = errno;
    return false;
  }
}

std::string errno_string(int e) {
  return std::string(std::strerror(e)) + " (errno " + std::to_string(e) + ")";
}

} // namespace

// ---------------------------------------------------------------------------
// SharedMemory
// ---------------------------------------------------------------------------
SharedMemory::SharedMemory() : base_(0), size_(0), fd_(-1) {}

SharedMemory::~SharedMemory() { close(); }

void SharedMemory::close() {
  if (base_ != 0) {
    ::munmap(base_, static_cast<size_t>(size_));
    base_ = 0;
  }
  if (fd_ >= 0) {
    ::close(fd_);
    fd_ = -1;
  }
  size_ = 0;
}

bool SharedMemory::open_existing(const std::string& shm_name,
                                 std::string* error, bool read_only) {
  close();
  int fd = ::shm_open(shm_name.c_str(), read_only ? O_RDONLY : O_RDWR, 0666);
  if (fd < 0) {
    if (error) *error = "shm_open existing failed: " + errno_string(errno);
    return false;
  }
  set_cloexec(fd);
  struct stat st;
  if (::fstat(fd, &st) != 0) {
    if (error) *error = "fstat failed: " + errno_string(errno);
    ::close(fd);
    return false;
  }
  if (st.st_size <= 0) {
    // Only called under the channel creation lock. A zero-length object is
    // left by a creator killed before ftruncate; no peer could have mapped it.
    if (error) *error = "existing shm segment has zero size";
    ::close(fd);
    ::shm_unlink(shm_name.c_str());
    return false;
  }
  void* p = ::mmap(0, static_cast<size_t>(st.st_size), PROT_READ | (read_only ? 0 : PROT_WRITE),
                   MAP_SHARED, fd, 0);
  if (p == MAP_FAILED) {
    if (error) *error = "mmap failed: " + errno_string(errno);
    ::close(fd);
    return false;
  }
  fd_ = fd;
  base_ = p;
  size_ = static_cast<uint64_t>(st.st_size);
  return true;
}

bool SharedMemory::create(const std::string& shm_name, uint64_t size,
                          std::string* error, bool read_only) {
  close();
  int fd = ::shm_open(shm_name.c_str(), O_RDWR | O_CREAT | O_EXCL, 0666);
  if (fd < 0) {
    if (error) *error = "shm_open create failed: " + errno_string(errno);
    return false;
  }
  set_cloexec(fd);
  NMIPC_FAULT("init_object_created");
  if (::ftruncate(fd, static_cast<off_t>(size)) != 0) {
    if (error) *error = "ftruncate failed: " + errno_string(errno);
    ::close(fd);
    ::shm_unlink(shm_name.c_str());
    return false;
  }
  void* p = ::mmap(0, static_cast<size_t>(size), PROT_READ | (read_only ? 0 : PROT_WRITE),
                   MAP_SHARED, fd, 0);
  if (p == MAP_FAILED) {
    if (error) *error = "mmap failed: " + errno_string(errno);
    ::close(fd);
    ::shm_unlink(shm_name.c_str());
    return false;
  }
  fd_ = fd;
  base_ = p;
  size_ = size;
  return true;
}

bool SharedMemory::unlink(const std::string& shm_name) {
  return ::shm_unlink(shm_name.c_str()) == 0;
}

#ifdef NMIPC_LAZY_SEGMENTS
bool SharedMemory::create_data(const std::string& name, uint64_t size, std::string* error) {
  close();
  // This path is only called by the exclusive CLAIMED slot owner.
  int fd = ::shm_open(name.c_str(), O_RDWR | O_CREAT | O_EXCL, 0600);
  if (fd < 0) { if (error) *error = errno_string(errno); return false; }
  set_cloexec(fd);
  NMIPC_FAULT("pub_data_object_created");
  if (::ftruncate(fd, static_cast<off_t>(size)) != 0) {
    if (error) *error = errno_string(errno);
    ::close(fd); ::shm_unlink(name.c_str()); return false;
  }
  void* p = ::mmap(0, static_cast<size_t>(size), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  if (p == MAP_FAILED) {
    if (error) *error = errno_string(errno);
    ::close(fd); ::shm_unlink(name.c_str()); return false;
  }
  fd_ = fd; base_ = p; size_ = size;
  return true;
}
bool SharedMemory::open_data(const std::string& name, uint64_t size, std::string* error, bool read_only) {
  close();
  int fd = ::shm_open(name.c_str(), read_only ? O_RDONLY : O_RDWR, 0600);
  if (fd < 0) { if (error) *error = errno_string(errno); return false; }
  set_cloexec(fd);
  struct stat st;
  if (::fstat(fd, &st) != 0 || st.st_size < 0 || static_cast<uint64_t>(st.st_size) != size) {
    if (error) *error = "invalid data segment size";
    ::close(fd); return false;
  }
  void* p = ::mmap(0, static_cast<size_t>(size), PROT_READ | (read_only ? 0 : PROT_WRITE), MAP_SHARED, fd, 0);
  if (p == MAP_FAILED) { if (error) *error = errno_string(errno); ::close(fd); return false; }
  fd_ = fd; base_ = p; size_ = size;
  return true;
}
#ifdef NMIPC_RESERVE_SEGMENTS
bool SharedMemory::commit_range(uint64_t offset, uint64_t bytes, std::string* error) {
  if (!base_ || fd_ < 0 || bytes == 0 || offset > size_ || bytes > size_ - offset) {
    if (error) *error = "invalid commit range";
    return false;
  }
  // ftruncate alone is sparse. Reserve backing before exposing a writable
  // loan so ENOSPC is returned as an error rather than a later SIGBUS.
  int rc;
  do { rc = ::posix_fallocate(fd_, static_cast<off_t>(offset),
                            static_cast<off_t>(bytes)); } while (rc == EINTR);
  if (rc) { if (error) *error = "data allocation failed: " + errno_string(rc); return false; }
  return true;
}
#endif
bool SharedMemory::unlink_data(const std::string& name) {
  return ::shm_unlink(name.c_str()) == 0 || errno == ENOENT;
}
#endif

// ---------------------------------------------------------------------------
// InitLock
// ---------------------------------------------------------------------------
InitLock::InitLock() : held_(false), fd_(-1) {}

InitLock::~InitLock() { reset(); }

bool InitLock::lock(const std::string& channel, std::string* error) {
  if (held_) unlock();
  if (channel_ != channel) reset();
  if (fd_ < 0) {
    std::string path = detail::lock_path_for_channel(channel, "init");
    fd_ = ::open(path.c_str(), O_RDWR | O_CREAT, 0666);
    if (fd_ < 0) {
      if (error) *error = "open metadata lock failed: " + errno_string(errno);
      return false;
    }
    set_cloexec(fd_);
    channel_ = channel;
  }
  // flock is attached to the open file description, so closing another
  // endpoint's cached descriptor cannot release this endpoint's lock.
#ifdef NMIPC_B9_BACKEND
  const auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(3);
  while (::flock(fd_, LOCK_EX | LOCK_NB) != 0) {
    if (errno == EWOULDBLOCK || errno == EAGAIN || errno == EINTR) {
      if(std::chrono::steady_clock::now()>=deadline) {
        if(error)*error="topic initialization busy (timeout)";
        reset();return false;
      }
      std::this_thread::sleep_for(std::chrono::milliseconds(1));continue;
    }
#else
  while (::flock(fd_, LOCK_EX) != 0) {
#endif
    if (errno == EINTR) continue;
    if (error) *error = "metadata flock failed: " + errno_string(errno);
    reset();
    return false;
  }
  held_ = true;
  return true;
}

void InitLock::unlock() {
  if (held_ && fd_ >= 0) {
    while (::flock(fd_, LOCK_UN) != 0) {
      if (errno == EINTR) continue;
      ::close(fd_);
      fd_ = -1;
      break;
    }
  }
  held_ = false;
}

void InitLock::reset() {
  unlock();
  if (fd_ >= 0) ::close(fd_);
  fd_ = -1;
  channel_.clear();
}

// ---------------------------------------------------------------------------
// SlotLock
// ---------------------------------------------------------------------------
SlotLock::SlotLock() : fd_(-1) {}

SlotLock::~SlotLock() { release(); }

void SlotLock::move_from(SlotLock& other) {
  release();
  fd_ = other.fd_;
  other.fd_ = -1;
}

bool SlotLock::held() const { return fd_ >= 0; }

bool SlotLock::try_acquire(const std::string& channel, bool is_publisher,
                           uint32_t slot) {
  release();
  std::string suffix = std::string(is_publisher ? "pub_" : "sub_") +
                       std::to_string(slot);
  std::string path = detail::lock_path_for_channel(channel, suffix.c_str());
  int fd = ::open(path.c_str(), O_RDWR | O_CREAT, 0666);
  if (fd < 0) return false;
  set_cloexec(fd);
  int err = 0;
  if (!set_lock(fd, F_WRLCK, false, &err)) {
    ::close(fd);
    return false;
  }
  fd_ = fd;
  return true;
}

void SlotLock::release() {
  if (fd_ >= 0) {
    int err = 0;
    set_lock(fd_, F_UNLCK, false, &err);
    ::close(fd_);
    fd_ = -1;
  }
}

bool SlotLock::is_held_alive(const std::string& channel, bool is_publisher,
                             uint32_t slot) {
  std::string suffix = std::string(is_publisher ? "pub_" : "sub_") +
                       std::to_string(slot);
  std::string path = detail::lock_path_for_channel(channel, suffix.c_str());
  int fd = ::open(path.c_str(), O_RDWR, 0666);
  if (fd < 0) {
    // Permission/IO failure is not evidence of death.
    return errno != ENOENT;
  }
  set_cloexec(fd);
  struct flock fl;
  std::memset(&fl, 0, sizeof(fl));
  fl.l_type = F_WRLCK;
  fl.l_whence = SEEK_SET;
  fl.l_start = 0;
  fl.l_len = 0;
  bool alive = true; // fail closed on an unexpected probe error
  if (::fcntl(fd, F_GETLK, &fl) == 0) {
    // F_GETLK reports F_UNLCK when no *other* process holds the lock.
    alive = (fl.l_type != F_UNLCK);
  }
  ::close(fd);
  return alive;
}

} // namespace os
} // namespace shm_ipc

#endif // !_WIN32
