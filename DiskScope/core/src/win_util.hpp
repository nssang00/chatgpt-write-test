// win_util.hpp — Windows 전용 문자열/시간 변환 유틸
#pragma once

#ifdef _WIN32
#ifndef NOMINMAX
#  define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#  define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>

#include <string>
#include <string_view>

namespace ds::win {

inline std::string WideToUtf8(const wchar_t* w, int len) {
  if (!w || len <= 0) return {};
  const int need = WideCharToMultiByte(CP_UTF8, 0, w, len, nullptr, 0, nullptr, nullptr);
  if (need <= 0) return {};
  std::string out(static_cast<size_t>(need), '\0');
  WideCharToMultiByte(CP_UTF8, 0, w, len, out.data(), need, nullptr, nullptr);
  return out;
}

inline std::string WideToUtf8(const std::wstring& w) {
  return WideToUtf8(w.c_str(), static_cast<int>(w.size()));
}

inline std::wstring Utf8ToWide(std::string_view s) {
  if (s.empty()) return {};
  const int need = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
  if (need <= 0) return {};
  std::wstring out(static_cast<size_t>(need), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), out.data(), need);
  return out;
}

// FILETIME → 100ns 틱 (1601-01-01 UTC)
inline uint64_t FileTimeTicks(const FILETIME& ft) {
  return (static_cast<uint64_t>(ft.dwHighDateTime) << 32) | static_cast<uint64_t>(ft.dwLowDateTime);
}

// NTFS 파일 레코드의 64bit 타임스탬프도 같은 단위(100ns)라 그대로 쓴다.
inline uint64_t NowTicks() {
  FILETIME ft;
  GetSystemTimeAsFileTime(&ft);
  return FileTimeTicks(ft);
}

inline uint64_t QpcMs() {
  static const LARGE_INTEGER freq = [] {
    LARGE_INTEGER f;
    QueryPerformanceFrequency(&f);
    return f;
  }();
  LARGE_INTEGER c;
  QueryPerformanceCounter(&c);
  return freq.QuadPart > 0 ? static_cast<uint64_t>(c.QuadPart * 1000 / freq.QuadPart) : 0;
}

}  // namespace ds::win
#endif  // _WIN32
