#ifndef SHM_IPC_TEST_UTIL_HPP
#define SHM_IPC_TEST_UTIL_HPP

#include "process_util.hpp"

#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <sstream>
#include <string>

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <time.h>
#endif

inline void sleep_ms(int ms) {
#if defined(_WIN32)
  ::Sleep(static_cast<DWORD>(ms));
#else
  struct timespec ts;
  ts.tv_sec = ms / 1000;
  ts.tv_nsec = static_cast<long>(ms % 1000) * 1000000L;
  ::nanosleep(&ts, 0);
#endif
}

inline std::string temp_dir() {
#if defined(_WIN32)
  const char* t = std::getenv("TEMP");
  if (!t || !*t) t = std::getenv("TMP");
  if (!t || !*t) t = ".";
  return std::string(t);
#else
  const char* t = std::getenv("TMPDIR");
  if (!t || !*t) t = "/tmp";
  return std::string(t);
#endif
}

inline std::string join_path(const std::string& a, const std::string& b) {
  if (a.empty()) return b;
  char last = a[a.size() - 1];
  if (last == '/' || last == '\\') return a + b;
  return a + "/" + b;
}

inline std::string unique_channel(const std::string& prefix) {
  static int counter = 0;
  ++counter;
  std::ostringstream oss;
  oss << prefix << "_" << current_process_id() << "_" << counter;
  return oss.str();
}

inline std::string unique_flag_file(const std::string& prefix) {
  static int counter = 0;
  ++counter;
  std::ostringstream oss;
  oss << prefix << "_" << current_process_id() << "_" << counter << ".flag";
  return join_path(temp_dir(), oss.str());
}

inline void write_marker(const std::string& path,
                         const std::string& text = "ready") {
  std::ofstream f(path.c_str(), std::ios::binary | std::ios::trunc);
  f << text;
  f.flush();
  f.close();
}

inline bool marker_exists(const std::string& path) {
  std::ifstream f(path.c_str());
  return f.good();
}

inline bool wait_for_marker(const std::string& path, int timeout_ms) {
  int waited = 0;
  while (waited <= timeout_ms) {
    if (marker_exists(path)) return true;
    sleep_ms(10);
    waited += 10;
  }
  return marker_exists(path);
}

inline void remove_marker(const std::string& path) {
  std::remove(path.c_str());
}

inline int parse_int(const std::string& s) { return std::atoi(s.c_str()); }

#endif // SHM_IPC_TEST_UTIL_HPP
