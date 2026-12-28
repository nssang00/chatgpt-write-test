// Windows OS layer:
//   SharedMemory : CreateFileMappingA / MapViewOfFile / UnmapViewOfFile
//   InitLock     : named Mutex (CreateMutexA + WaitForSingleObject INFINITE)
//   SlotLock     : per-slot named Mutex (CreateMutexA). A live owner owns the
//                  mutex; when the owning process dies (TerminateProcess or
//                  crash) the kernel releases it, and probes observe
//                  WAIT_ABANDONED (dead) or WAIT_TIMEOUT (alive and held).

#ifdef _WIN32

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif

#include <windows.h>

#include "os_layer.hpp"
#include "name_util.hpp"
#include "fault_hook.hpp"

#include <string>

namespace shm_ipc {
namespace os {

namespace {

std::string win_error(DWORD code) {
  return "Win32 error " + std::to_string(static_cast<unsigned long>(code));
}

std::string slot_mutex_name(const std::string& channel, bool is_publisher,
                            uint32_t slot) {
  std::string suffix = std::string(is_publisher ? "pub_" : "sub_") +
                       std::to_string(slot);
  return detail::win_mutex_name(channel, suffix);
}

} // namespace

// ---------------------------------------------------------------------------
// SharedMemory
// ---------------------------------------------------------------------------
SharedMemory::SharedMemory() : base_(0), size_(0), mapping_(0) {}

SharedMemory::~SharedMemory() { close(); }

void SharedMemory::close() {
  if (base_ != 0) {
    ::UnmapViewOfFile(base_);
    base_ = 0;
  }
  if (mapping_ != 0) {
    ::CloseHandle(static_cast<HANDLE>(mapping_));
    mapping_ = 0;
  }
  size_ = 0;
}

bool SharedMemory::open_existing(const std::string& shm_name,
                                 std::string* error, bool read_only) {
  close();
  HANDLE h = ::OpenFileMappingA(read_only ? FILE_MAP_READ : FILE_MAP_ALL_ACCESS, FALSE, shm_name.c_str());
  if (h == 0) {
    if (error) *error = "OpenFileMapping failed: " + win_error(::GetLastError());
    return false;
  }
  void* view = ::MapViewOfFile(h, read_only ? FILE_MAP_READ : FILE_MAP_ALL_ACCESS, 0, 0, 0);
  if (view == 0) {
    if (error) *error = "MapViewOfFile failed: " + win_error(::GetLastError());
    ::CloseHandle(h);
    return false;
  }
  MEMORY_BASIC_INFORMATION mbi;
  SIZE_T region = 0;
  if (::VirtualQuery(view, &mbi, sizeof(mbi)) != 0) region = mbi.RegionSize;
  mapping_ = h;
  base_ = view;
  size_ = static_cast<uint64_t>(region);
  return true;
}

bool SharedMemory::create(const std::string& shm_name, uint64_t size,
                          std::string* error, bool read_only) {
  close();
  DWORD high = static_cast<DWORD>(size >> 32);
  DWORD low = static_cast<DWORD>(size & 0xFFFFFFFFull);
  HANDLE h = ::CreateFileMappingA(INVALID_HANDLE_VALUE, 0, PAGE_READWRITE, high,
                                  low, shm_name.c_str());
  if (h == 0) {
    if (error) *error = "CreateFileMapping failed: " + win_error(::GetLastError());
    return false;
  }
  DWORD last = ::GetLastError();
  if (last == ERROR_ALREADY_EXISTS) {
    if (error) *error = "mapping already exists; refusing to overwrite";
    ::CloseHandle(h);
    return false;
  }
  NMIPC_FAULT("init_object_created");
  void* view = ::MapViewOfFile(h, read_only ? FILE_MAP_READ : FILE_MAP_ALL_ACCESS, 0, 0, static_cast<SIZE_T>(size));
  if (view == 0) {
    if (error) *error = "MapViewOfFile failed: " + win_error(::GetLastError());
    ::CloseHandle(h);
    return false;
  }
  uint64_t actual = size;
  MEMORY_BASIC_INFORMATION mbi;
  if (::VirtualQuery(view, &mbi, sizeof(mbi)) != 0) {
    actual = static_cast<uint64_t>(mbi.RegionSize);
  }
  mapping_ = h;
  base_ = view;
  size_ = actual;
  return true;
}

bool SharedMemory::unlink(const std::string& shm_name) {
  (void)shm_name;
  // Windows named section objects disappear once the last handle is closed.
  return true;
}

// ---------------------------------------------------------------------------
// InitLock (named mutex)
// ---------------------------------------------------------------------------
InitLock::InitLock() : held_(false), mutex_(0) {}

InitLock::~InitLock() { reset(); }

bool InitLock::lock(const std::string& channel, std::string* error) {
  if (held_) unlock();
  if (channel_ != channel) reset();
  if (mutex_ == 0) {
    std::string name = detail::win_mutex_name(channel, "init");
    mutex_ = ::CreateMutexA(0, FALSE, name.c_str());
    if (mutex_ == 0) {
      if (error) *error = "CreateMutex(metadata) failed: " + win_error(::GetLastError());
      return false;
    }
    channel_ = channel;
  }
  DWORD rc = ::WaitForSingleObject(static_cast<HANDLE>(mutex_), INFINITE);
  if (rc != WAIT_OBJECT_0 && rc != WAIT_ABANDONED) {
    if (error) *error = "WaitForSingleObject(metadata) failed: " + win_error(::GetLastError());
    reset();
    return false;
  }
  held_ = true;
  return true;
}

void InitLock::unlock() {
  if (held_ && mutex_ != 0) ::ReleaseMutex(static_cast<HANDLE>(mutex_));
  held_ = false;
}

void InitLock::reset() {
  unlock();
  if (mutex_ != 0) ::CloseHandle(static_cast<HANDLE>(mutex_));
  mutex_ = 0;
  channel_.clear();
}

// ---------------------------------------------------------------------------
// SlotLock (named mutex per slot)
// ---------------------------------------------------------------------------
SlotLock::SlotLock() : mutex_(0) {}

SlotLock::~SlotLock() { release(); }

void SlotLock::move_from(SlotLock& other) {
  release();
  mutex_ = other.mutex_;
  other.mutex_ = 0;
}

bool SlotLock::held() const { return mutex_ != 0; }

bool SlotLock::try_acquire(const std::string& channel, bool is_publisher,
                           uint32_t slot) {
  release();
  std::string name = slot_mutex_name(channel, is_publisher, slot);
  HANDLE h = ::CreateMutexA(0, FALSE, name.c_str());
  if (h == 0) return false;
  DWORD rc = ::WaitForSingleObject(h, 0);
  if (rc == WAIT_OBJECT_0 || rc == WAIT_ABANDONED) {
    // We now own the mutex. (WAIT_ABANDONED means a previous owner died; the
    // mutex is handed to us already owned.)
    mutex_ = h;
    return true;
  }
  ::CloseHandle(h);
  return false; // WAIT_TIMEOUT: a live process owns the slot lock
}

void SlotLock::release() {
  if (mutex_ != 0) {
    ::ReleaseMutex(static_cast<HANDLE>(mutex_));
    ::CloseHandle(static_cast<HANDLE>(mutex_));
    mutex_ = 0;
  }
}

bool SlotLock::is_held_alive(const std::string& channel, bool is_publisher,
                             uint32_t slot) {
  std::string name = slot_mutex_name(channel, is_publisher, slot);
  HANDLE h = ::OpenMutexA(SYNCHRONIZE | MUTEX_MODIFY_STATE, FALSE, name.c_str());
  if (h == 0) {
    // Permission/IO failure is not evidence of death.
    return ::GetLastError() != ERROR_FILE_NOT_FOUND;
  }
  DWORD rc = ::WaitForSingleObject(h, 0);
  bool alive = true; // fail closed on unexpected probe error
  if (rc == WAIT_TIMEOUT) {
    alive = true; // owned by a live thread in another process
  } else if (rc == WAIT_OBJECT_0 || rc == WAIT_ABANDONED) {
    // Not owned (or abandoned by a dead owner): we were granted ownership;
    // hand it back immediately and report dead.
    ::ReleaseMutex(h);
    alive = false;
  }
  ::CloseHandle(h);
  return alive;
}

} // namespace os
} // namespace shm_ipc

#endif // _WIN32
