#ifndef SHM_IPC_NAME_UTIL_HPP
#define SHM_IPC_NAME_UTIL_HPP

#include <cstdint>
#include <string>

namespace shm_ipc {
namespace detail {

#ifdef NMIPC_B9_BACKEND
#define NMIPC_OBJECT_PREFIX "shm_ipc_v10b_"
#elif defined(NMIPC_CAPACITY_OPTIONS)
#define NMIPC_OBJECT_PREFIX "shm_ipc_v9b_"
#elif defined(NMIPC_RESERVE_SEGMENTS)
#define NMIPC_OBJECT_PREFIX "shm_ipc_v8b_"
#elif defined(NMIPC_HANDLE_SEGMENTS)
#define NMIPC_OBJECT_PREFIX "shm_ipc_v7b_"
#elif defined(NMIPC_LAZY_SEGMENTS)
#define NMIPC_OBJECT_PREFIX "shm_ipc_v6b_"
#elif defined(NMIPC_SEGMENTED)
#define NMIPC_OBJECT_PREFIX "shm_ipc_v5b_"
#else
#define NMIPC_OBJECT_PREFIX "shm_ipc_v4_"
#endif

inline uint64_t fnv1a64(const std::string& s) {
  uint64_t h = 1469598103934665603ull;
  for (std::string::const_iterator it = s.begin(); it != s.end(); ++it) {
    h ^= static_cast<uint64_t>(static_cast<unsigned char>(*it));
    h *= 1099511628211ull;
  }
  return h;
}

inline std::string hex64(uint64_t v) {
  static const char digits[] = "0123456789abcdef";
  std::string out(16, '0');
  for (int i = 15; i >= 0; --i) {
    out[static_cast<size_t>(i)] = digits[v & 0xF];
    v >>= 4;
  }
  return out;
}

inline std::string sanitize_channel(const std::string& channel) {
  std::string out;
  out.reserve(channel.size());
  for (std::string::const_iterator it = channel.begin(); it != channel.end(); ++it) {
    char c = *it;
    bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
              (c >= '0' && c <= '9') || c == '_' || c == '-';
    if (!ok) out.push_back('_');
    else out.push_back(c);
  }
  if (out.size() > 96) out.resize(96);
  if (out.empty()) out = "channel";
  return out;
}

// Unique, filesystem/OS-safe token for a channel name.
inline std::string channel_token(const std::string& channel) {
  return sanitize_channel(channel) + "_" + hex64(fnv1a64(channel));
}

inline std::string shm_name_for_channel(const std::string& channel) {
  const std::string token = channel_token(channel);
#ifdef _WIN32
  return "Local\\" NMIPC_OBJECT_PREFIX + token;
#else
  return "/" NMIPC_OBJECT_PREFIX + token;
#endif
}

inline std::string lock_path_for_channel(const std::string& channel,
                                         const char* suffix) {
#ifndef _WIN32
  const std::string dir("/tmp");
  return dir + "/" NMIPC_OBJECT_PREFIX + channel_token(channel) + "_" + suffix + ".lock";
#else
  (void)channel;
  (void)suffix;
  return std::string();
#endif
}

#ifdef _WIN32
inline std::string win_mutex_name(const std::string& channel,
                                  const std::string& kind_suffix) {
  return "Local\\" NMIPC_OBJECT_PREFIX + channel_token(channel) + "_" + kind_suffix;
}
#endif

#undef NMIPC_OBJECT_PREFIX
} // namespace detail
} // namespace shm_ipc

#endif // SHM_IPC_NAME_UTIL_HPP
