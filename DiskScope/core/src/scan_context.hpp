// scan_context.hpp — 스캐너(백엔드)와 API 세션이 공유하는 진행률/결과 구조 (플랫폼 공용)
#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <string_view>

#include "flat_tree.hpp"

namespace ds {

struct ScanContext {
  FlatTree* tree = nullptr;
  std::atomic<bool>* cancel = nullptr;
  std::atomic<uint64_t>* itemsScanned = nullptr;
  std::atomic<uint64_t>* filesScanned = nullptr;
  std::atomic<uint64_t>* dirsScanned = nullptr;
  std::atomic<uint64_t>* bytesSeen = nullptr;
  std::atomic<uint32_t>* percent = nullptr;
  uint64_t volumeUsedBytes = 0;             // 진행률 추정용 (Win32 폴백)
  std::function<void(std::string_view)> setCurrentPath;  // 현재 경로 문자열 갱신 (세션 → UI)

  bool IsCancelled() const { return cancel && cancel->load(std::memory_order_relaxed); }
  void SetCurrentPath(std::string_view p) {
    if (setCurrentPath) setCurrentPath(p);
  }
  void SetPercent(uint32_t p) {
    if (!percent) return;
    if (p > 100) p = 100;
    uint32_t prev = percent->load(std::memory_order_relaxed);
    if (p > prev) percent->store(p, std::memory_order_relaxed);
  }
};

struct ScanResult {
  bool ok = false;
  bool cancelled = false;
  int errorCode = 0;
  std::string mode;    // "mft" | "usn" | "win32"
  std::string error;
  std::string label;   // 볼륨 레이블
  std::string fsName;  // "NTFS", "exFAT" ...
  uint64_t totalBytes = 0;
  uint64_t freeBytes = 0;   // 사용자 사용 가능 바이트
  uint64_t clusterSize = 0;
  uint64_t elapsedMs = 0;
  uint64_t usnActiveRecords = 0;  // DS_SCAN_FLAG_USN_PREPASS 사전 집계 결과 (참고용)
};

// 볼륨 전체를 스캔한다. 반환 전에 ctx.tree 는 Finalize 되지 않는다 (세션에서 수행).
ScanResult RunVolumeScan(ScanContext& ctx, const std::string& volume, uint32_t flags,
                         uint32_t threadCount);

}  // namespace ds
