// win32_fallback_scanner.cpp — 멀티스레드 Win32 폴백 스캐너 (Windows 전용)
//
// exFAT/FAT32/ReFS/네트워크 드라이브, 그리고 관리자 권한이 없어 $MFT 를 열 수 없을 때 사용한다.
//  * 작업 큐(디렉터리) → 워커 스레드 N개가 FindFirstFileExW 로 병렬 열거
//  * 노드 추가는 FlatTree 가 스레드 안전하지 않으므로 뮤텍스로 직렬화 (열거는 병렬, 삽입만 짧게 직렬)
//  * FIND_FIRST_EX_LARGE_FETCH + FindExInfoBasic 로 SMB/대용량 디렉터리 열거 비용을 줄인다.
//  * 재분석 지점(정션/심볼릭 링크)은 노드만 만들고 하위로 내려가지 않는다 (순환 방지).
//  * 할당 크기는 클러스터 크기로 올림 근사한다 ($MFT 스캔은 정확한 allocated size 를 준다).
#include "win32_fallback_scanner.hpp"

#ifdef _WIN32

#include <windows.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "flat_tree.hpp"
#include "win_util.hpp"

// 구버전 Windows SDK 헤더에는 없을 수 있는 클라우드 속성 비트
#ifndef FILE_ATTRIBUTE_RECALL_ON_OPEN
#  define FILE_ATTRIBUTE_RECALL_ON_OPEN 0x00040000
#endif
#ifndef FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS
#  define FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS 0x00400000
#endif

namespace ds::win32 {
namespace {

using namespace ds::win;

constexpr size_t kMaxStoredIssues = 200;

const char* IssueErrorName(DWORD code) {
  switch (code) {
    case ERROR_ACCESS_DENIED: return "access_denied";
    case ERROR_PATH_NOT_FOUND: return "path_not_found";
    case ERROR_SHARING_VIOLATION: return "sharing_violation";
    default: return "io_error";
  }
}

struct WorkItem {
  NodeIdx node;
  std::wstring path;  // "\\\\?\\C:\\Users\\" 형태 (긴 경로 지원)
};

inline uint64_t RoundUp(uint64_t v, uint64_t align) {
  if (align == 0) return v;
  return ((v + align - 1) / align) * align;
}

std::string DisplayPath(const std::wstring& w) {
  std::string s = WideToUtf8(w);
  if (s.rfind("\\\\?\\", 0) == 0) s.erase(0, 4);
  return s;
}

}  // namespace

ScanResult ScanVolume(ScanContext& ctx, const std::string& volume, uint32_t threadCount) {
  ScanResult res;
  res.mode = "win32";
  const uint64_t t0 = QpcMs();
  FlatTree& tree = *ctx.tree;

  const std::wstring volW = Utf8ToWide(volume);
  const std::wstring plainRoot = volW + L"\\";          // "C:\\"
  const std::wstring extRoot = L"\\\\?\\" + plainRoot;  // "\\\\?\\C:\\"

  wchar_t label[128] = {0};
  wchar_t fs[64] = {0};
  DWORD serial = 0, maxComp = 0, fsFlags = 0;
  GetVolumeInformationW(plainRoot.c_str(), label, 128, &serial, &maxComp, &fsFlags, fs, 64);
  res.label = WideToUtf8(label, static_cast<int>(wcslen(label)));
  res.fsName = WideToUtf8(fs, static_cast<int>(wcslen(fs)));

  ULARGE_INTEGER freeAvail{}, total{}, totalFree{};
  if (GetDiskFreeSpaceExW(plainRoot.c_str(), &freeAvail, &total, &totalFree)) {
    res.totalBytes = total.QuadPart;
    res.freeBytes = freeAvail.QuadPart;
  }
  DWORD spc = 0, bps = 0, npc = 0, tpc = 0;
  uint64_t cluster = 4096;
  if (GetDiskFreeSpaceW(plainRoot.c_str(), &spc, &bps, &npc, &tpc) && spc > 0 && bps > 0) {
    cluster = static_cast<uint64_t>(spc) * bps;
  }
  res.clusterSize = cluster;
  const uint64_t used = res.totalBytes > totalFree.QuadPart ? res.totalBytes - totalFree.QuadPart : 0;
  ctx.volumeUsedBytes = used;

  unsigned hw = std::thread::hardware_concurrency();
  if (hw == 0) hw = 4;
  size_t wantThreads = threadCount > 0 ? threadCount : static_cast<size_t>(hw);
  wantThreads = std::min<size_t>(std::max<size_t>(wantThreads, 1), 16);

  std::mutex qmtx;
  std::condition_variable qcv;
  std::deque<WorkItem> queue;
  size_t pending = 1;
  std::atomic<bool> stop{false};
  std::mutex treeMtx;
  std::mutex issueMtx;  // res.issues/issueTotal 보호

  queue.push_back(WorkItem{0, extRoot});

  auto scanDir = [&](const WorkItem& item) {
    std::vector<WorkItem> newDirs;
    const std::wstring pattern = item.path + L"*";
    WIN32_FIND_DATAW fd;
    HANDLE hf = FindFirstFileExW(pattern.c_str(), FindExInfoBasic, &fd, FindExSearchNameMatch,
                                 nullptr, FIND_FIRST_EX_LARGE_FETCH);
    if (hf == INVALID_HANDLE_VALUE) {
      const DWORD err = GetLastError();
      // 빈 폴더(ERROR_FILE_NOT_FOUND)는 실패가 아니다. 권한 거부 등만 "읽기 실패"로 기록.
      if (err != ERROR_FILE_NOT_FOUND && err != ERROR_NO_MORE_FILES) {
        {
          std::lock_guard<std::mutex> lk(issueMtx);
          res.issueTotal += 1;  // issueTotal 은 스캔 종료 후 res 로 복사 (단일 기록 지점)
          if (res.issues.size() < kMaxStoredIssues) {
            ScanIssue issue;
            issue.path = DisplayPath(item.path);
            issue.error = IssueErrorName(err);
            issue.code = static_cast<int32_t>(err);
            res.issues.push_back(std::move(issue));
          }
        }
        if (item.node != 0) {
          std::lock_guard<std::mutex> tlk(treeMtx);
          tree.AddNodeFlags(item.node, kFlagUnreadable);
        }
      }
      return;
    }

    do {
      if (stop.load(std::memory_order_relaxed) || ctx.IsCancelled()) break;
      const wchar_t* fn = fd.cFileName;
      if (fn[0] == L'.' && (fn[1] == 0 || (fn[1] == L'.' && fn[2] == 0))) continue;

      const DWORD attrs = fd.dwFileAttributes;
      const bool isDir = (attrs & FILE_ATTRIBUTE_DIRECTORY) != 0;
      const bool isReparse = (attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0;

      uint64_t logical = 0, alloc = 0;
      if (!isDir) {
        logical = (static_cast<uint64_t>(fd.nFileSizeHigh) << 32) | fd.nFileSizeLow;
        alloc = RoundUp(logical, cluster);
        // 스파스/압축 파일은 실제 할당 크기를 OS 에서 조회 (실패 시 클러스터 올림 근사 유지)
        if (attrs & (FILE_ATTRIBUTE_SPARSE_FILE | FILE_ATTRIBUTE_COMPRESSED)) {
          const std::wstring full = item.path + fn;
          DWORD hi = 0;
          const DWORD lo = GetCompressedFileSizeW(full.c_str(), &hi);
          if (lo != INVALID_FILE_SIZE || GetLastError() == NO_ERROR) {
            const uint64_t actual = (static_cast<uint64_t>(hi) << 32) | lo;
            if (actual <= logical) alloc = RoundUp(actual, cluster);
          }
        }
      }

      uint16_t nflags = kFlagNone;
      if (isDir) nflags |= kFlagDirectory;
      if (isReparse) nflags |= kFlagReparsePoint;
      if (attrs & FILE_ATTRIBUTE_HIDDEN) nflags |= kFlagHidden;
      if (attrs & FILE_ATTRIBUTE_SYSTEM) nflags |= kFlagSystem;
      if (attrs & FILE_ATTRIBUTE_COMPRESSED) nflags |= kFlagCompressed;
      if (attrs & FILE_ATTRIBUTE_SPARSE_FILE) nflags |= kFlagSparse;
      if (attrs & (FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS | FILE_ATTRIBUTE_RECALL_ON_OPEN)) nflags |= kFlagCloudRecall;
      if (attrs & FILE_ATTRIBUTE_OFFLINE) nflags |= kFlagOffline;

      const uint64_t mtime = FileTimeTicks(fd.ftLastWriteTime);
      const std::string nameUtf8 = WideToUtf8(fn, static_cast<int>(wcslen(fn)));
      const NodeIdx child = [&]() {
        std::lock_guard<std::mutex> lk(treeMtx);
        return tree.AddNode(item.node, nameUtf8, logical, alloc, mtime, nflags);
      }();
      if (child == kInvalidNode) continue;

      if (isDir) {
        ctx.dirsScanned->fetch_add(1, std::memory_order_relaxed);
        if (!isReparse) newDirs.push_back(WorkItem{child, item.path + fn + L"\\"});
      } else {
        ctx.filesScanned->fetch_add(1, std::memory_order_relaxed);
        ctx.bytesSeen->fetch_add(logical, std::memory_order_relaxed);
      }
      ctx.itemsScanned->fetch_add(1, std::memory_order_relaxed);
    } while (FindNextFileW(hf, &fd));
    FindClose(hf);

    ctx.SetCurrentPath(DisplayPath(item.path));
    if (used > 0) {
      const uint64_t seen = ctx.bytesSeen->load(std::memory_order_relaxed);
      ctx.SetPercent(static_cast<uint32_t>(std::min<uint64_t>(99, seen * 100 / used)));
    }
    if (!newDirs.empty() && !ctx.IsCancelled()) {
      std::lock_guard<std::mutex> lk(qmtx);
      pending += newDirs.size();
      for (WorkItem& d : newDirs) queue.push_back(std::move(d));
      qcv.notify_all();
    }
  };

  std::vector<std::thread> workers;
  workers.reserve(wantThreads);
  for (size_t i = 0; i < wantThreads; ++i) {
    workers.emplace_back([&]() {
      for (;;) {
        WorkItem item;
        {
          std::unique_lock<std::mutex> lk(qmtx);
          qcv.wait(lk, [&]() {
            return stop.load(std::memory_order_relaxed) || ctx.IsCancelled() || !queue.empty() ||
                   pending == 0;
          });
          if (stop.load(std::memory_order_relaxed) || ctx.IsCancelled()) return;
          if (queue.empty()) {
            if (pending == 0) return;
            continue;
          }
          item = std::move(queue.front());
          queue.pop_front();
        }
        scanDir(item);
        {
          std::lock_guard<std::mutex> lk(qmtx);
          if (pending > 0) --pending;
          if (pending == 0) qcv.notify_all();
        }
      }
    });
  }

  for (std::thread& w : workers) w.join();

  if (ctx.IsCancelled()) {
    res.cancelled = true;
    res.elapsedMs = QpcMs() - t0;
    return res;
  }

  res.ok = true;
  res.errorCode = 0;
  res.elapsedMs = QpcMs() - t0;
  ctx.SetPercent(99);
  return res;
}

}  // namespace ds::win32

#endif  // _WIN32
