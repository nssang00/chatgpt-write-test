// scanner_api.cpp — ScannerCore C ABI 구현 (세션/스레드 관리 + JSON 직렬화)
#include "scanner_api.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <new>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

#include "flat_tree.hpp"
#include "scan_context.hpp"

#ifdef _WIN32
#  ifndef NOMINMAX
#    define NOMINMAX
#  endif
#  ifndef WIN32_LEAN_AND_MEAN
#    define WIN32_LEAN_AND_MEAN
#  endif
#  include <windows.h>
#endif

// C ABI 상수와 C++ enum 값이 반드시 같아야 한다
static_assert(ds::kCatInstaller == DS_CAT_INSTALLER, "category mismatch");
static_assert(ds::kCatTempCache == DS_CAT_TEMP_CACHE, "category mismatch");
static_assert(ds::kCatDevCache == DS_CAT_DEV_CACHE, "category mismatch");
static_assert(ds::kCatAppData == DS_CAT_APPDATA, "category mismatch");
static_assert(ds::kCatSystem == DS_CAT_SYSTEM, "category mismatch");
static_assert(ds::kCatMedia == DS_CAT_MEDIA, "category mismatch");
static_assert(ds::kCatArchive == DS_CAT_ARCHIVE, "category mismatch");
static_assert(ds::kCatDiskImage == DS_CAT_DISK_IMAGE, "category mismatch");
static_assert(ds::kCatDocument == DS_CAT_DOCUMENT, "category mismatch");
static_assert(ds::kCatDevBuild == DS_CAT_DEV_BUILD, "category mismatch");
static_assert(ds::kCatOrphanAppData == DS_CAT_ORPHAN_APPDATA, "category mismatch");
static_assert(ds::kSearchIncludeFiles == DS_SEARCH_INCLUDE_FILES, "search flag mismatch");
static_assert(ds::kSearchIncludeDirs == DS_SEARCH_INCLUDE_DIRS, "search flag mismatch");
static_assert(ds::kSearchMatchPath == DS_SEARCH_MATCH_PATH, "search flag mismatch");
static_assert(ds::kSearchIncludeScopeRoot == DS_SEARCH_INCLUDE_SCOPE, "search flag mismatch");
static_assert(ds::kSearchIncludePath == DS_SEARCH_INCLUDE_PATH, "search flag mismatch");
static_assert(ds::kFlagCloudRecall == DS_FLAG_CLOUD_RECALL, "node flag mismatch");
static_assert(ds::kFlagOffline == DS_FLAG_OFFLINE, "node flag mismatch");
static_assert(ds::kFlagHardlinkDuplicate == DS_FLAG_HARDLINK_DUPLICATE, "node flag mismatch");

namespace {

using ds::FlatNode;
using ds::FlatTree;
using ds::NodeIdx;
using ds::kInvalidNode;

constexpr uint64_t kFiletimeUnixEpoch = 116444736000000000ull;  // 1970-01-01 (100ns)

inline int64_t NowMs() {
  using namespace std::chrono;
  return static_cast<int64_t>(duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count());
}

inline uint64_t FiletimeToUnixMs(uint64_t ft) {
  if (ft < kFiletimeUnixEpoch) return 0;
  return (ft - kFiletimeUnixEpoch) / 10000ull;
}

// ---------------------------------------------------------------------------
// JSON helpers
// ---------------------------------------------------------------------------
void AppendEscaped(std::string& out, std::string_view s) {
  out.push_back('"');
  for (unsigned char c : s) {
    switch (c) {
      case '"': out += "\\\""; break;
      case '\\': out += "\\\\"; break;
      case '\b': out += "\\b"; break;
      case '\f': out += "\\f"; break;
      case '\n': out += "\\n"; break;
      case '\r': out += "\\r"; break;
      case '\t': out += "\\t"; break;
      default:
        if (c < 0x20) {
          char buf[8];
          std::snprintf(buf, sizeof(buf), "\\u%04x", c);
          out += buf;
        } else {
          out.push_back(static_cast<char>(c));
        }
    }
  }
  out.push_back('"');
}

void AppendNodeItem(std::string& out, const FlatTree& t, NodeIdx idx, bool includePath) {
  const FlatNode& n = t.Node(idx);
  out += "{\"i\":";
  out += std::to_string(idx);
  out += ",\"name\":";
  AppendEscaped(out, t.Name(idx));
  out += ",\"dir\":";
  out += (n.flags & ds::kFlagDirectory) ? "true" : "false";
  out += ",\"size\":";
  out += std::to_string(n.logicalSize);
  out += ",\"alloc\":";
  out += std::to_string(n.allocSize);
  out += ",\"files\":";
  out += std::to_string(n.fileCount);
  out += ",\"childCount\":";
  out += std::to_string(n.childCount);
  out += ",\"cat\":";
  out += std::to_string(n.category);
  out += ",\"ext\":";
  AppendEscaped(out, t.ExtensionName(n.extId));
  out += ",\"mtime\":";
  out += std::to_string(FiletimeToUnixMs(n.lastWriteTime));
  out += ",\"flags\":";
  out += std::to_string(static_cast<uint32_t>(n.flags));
  if (includePath) {
    out += ",\"path\":";
    AppendEscaped(out, t.Path(idx));
  }
  out.push_back('}');
}

char* DupToMalloc(const std::string& s) {
  char* p = static_cast<char*>(std::malloc(s.size() + 1));
  if (!p) return nullptr;
  std::memcpy(p, s.data(), s.size());
  p[s.size()] = '\0';
  return p;
}

std::string NormalizeVolumeName(std::string v) {
  while (!v.empty() && (v.front() == ' ' || v.front() == '\t')) v.erase(v.begin());
  while (!v.empty() && (v.back() == ' ' || v.back() == '\t')) v.pop_back();
  const size_t sep = v.find_first_of("\\/");
  if (sep != std::string::npos) v.resize(sep);
  for (char& c : v) {
    if (c >= 'a' && c <= 'z') c = static_cast<char>(c - 32);
  }
  if (v.size() == 1 && v[0] >= 'A' && v[0] <= 'Z') v.push_back(':');
  return v;
}

// ---------------------------------------------------------------------------
// 세션
// ---------------------------------------------------------------------------
struct ScannerSession {
  std::mutex mtx;
  std::condition_variable cv;
  std::atomic<int> state{DS_STATE_IDLE};
  std::atomic<bool> cancel{false};
  std::atomic<uint32_t> percent{0};
  std::atomic<uint64_t> itemsScanned{0};
  std::atomic<uint64_t> filesScanned{0};
  std::atomic<uint64_t> dirsScanned{0};
  std::atomic<uint64_t> bytesSeen{0};
  std::atomic<int64_t> startMs{0};
  std::atomic<int64_t> endMs{0};
  std::atomic<int> errorCode{0};
  std::thread worker;

  std::mutex treeMtx;
  FlatTree tree;

  std::mutex metaMtx;
  std::string volumeName;
  std::string volumeLabel;
  std::string fsName;
  std::string mode;
  std::string lastError;
  std::string currentPath;
  std::vector<ds::ScanIssue> issues;  // 스캔 중 건너뛴 폴더 (최대 200)
  uint64_t issueTotal = 0;
  bool hasCurrentPath = false;
  bool finalized = false;
  uint64_t totalBytes = 0;
  uint64_t freeBytes = 0;
  uint64_t clusterSize = 0;
  uint64_t elapsedMs = 0;
};

void ResetCounters(ScannerSession* s) {
  s->percent.store(0);
  s->itemsScanned.store(0);
  s->filesScanned.store(0);
  s->dirsScanned.store(0);
  s->bytesSeen.store(0);
  s->errorCode.store(0);
  s->endMs.store(0);
}

void WorkerMain(ScannerSession* s, std::string volume, uint32_t flags, uint32_t threads) {
  try {
    ds::ScanContext ctx;
    ctx.tree = &s->tree;
    ctx.cancel = &s->cancel;
    ctx.itemsScanned = &s->itemsScanned;
    ctx.filesScanned = &s->filesScanned;
    ctx.dirsScanned = &s->dirsScanned;
    ctx.bytesSeen = &s->bytesSeen;
    ctx.percent = &s->percent;
    ctx.setCurrentPath = [s](std::string_view p) {
      std::lock_guard<std::mutex> lk(s->metaMtx);
      s->currentPath.assign(p.data(), p.size());
      s->hasCurrentPath = !p.empty();
    };

    const ds::ScanResult res = ds::RunVolumeScan(ctx, volume, flags, threads);

    {
      std::lock_guard<std::mutex> lk(s->metaMtx);
      s->volumeName = volume;
      s->volumeLabel = res.label;
      s->fsName = res.fsName;
      s->mode = res.mode;
      s->totalBytes = res.totalBytes;
      s->freeBytes = res.freeBytes;
      s->clusterSize = res.clusterSize;
      s->elapsedMs = res.elapsedMs;
    }

    {
      std::lock_guard<std::mutex> lk(s->metaMtx);
      s->issues = res.issues;
      s->issueTotal = res.issueTotal != 0 ? res.issueTotal : res.issues.size();
    }

    if (res.ok) {
      {
        std::lock_guard<std::mutex> lk(s->treeMtx);
        s->tree.Finalize();
      }
      {
        std::lock_guard<std::mutex> lk(s->metaMtx);
        s->finalized = true;
      }
      s->percent.store(100);
      s->state.store(DS_STATE_COMPLETED);
    } else if (res.cancelled) {
      s->state.store(DS_STATE_CANCELLED);
    } else {
      {
        std::lock_guard<std::mutex> lk(s->metaMtx);
        s->lastError = res.error.empty() ? std::string("볼륨 스캔에 실패했습니다.") : res.error;
      }
      s->errorCode.store(res.errorCode != 0 ? res.errorCode : DS_ERR_SCAN_FAILED);
      s->state.store(DS_STATE_FAILED);
    }
  } catch (const std::exception& e) {
    std::lock_guard<std::mutex> lk(s->metaMtx);
    s->lastError = std::string("스캔 중 예외: ") + e.what();
    s->errorCode.store(DS_ERR_SCAN_FAILED);
    s->state.store(DS_STATE_FAILED);
  } catch (...) {
    std::lock_guard<std::mutex> lk(s->metaMtx);
    s->lastError = "스캔 중 알 수 없는 예외";
    s->errorCode.store(DS_ERR_SCAN_FAILED);
    s->state.store(DS_STATE_FAILED);
  }
  s->endMs.store(NowMs());
  s->cv.notify_all();
}

inline ScannerSession* AsSession(DsHandle h) { return static_cast<ScannerSession*>(h); }

std::string EmptyChildrenJson(uint32_t parent, const char* reason) {
  std::string out = "{\"parent\":";
  out += std::to_string(parent);
  out += ",\"total\":0,\"offset\":0,\"items\":[],\"error\":";
  AppendEscaped(out, reason);
  out.push_back('}');
  return out;
}

void AppendSliceNode(std::string& out, const FlatTree& t, NodeIdx idx, uint32_t depthLeft,
                     uint32_t maxChildren, uint64_t minChildSize) {
  const FlatNode& n = t.Node(idx);
  out += "{\"i\":";
  out += std::to_string(idx);
  out += ",\"name\":";
  AppendEscaped(out, t.Name(idx));
  out += ",\"size\":";
  out += std::to_string(n.logicalSize);
  out += ",\"alloc\":";
  out += std::to_string(n.allocSize);
  out += ",\"cat\":";
  out += std::to_string(n.category);
  out += ",\"ext\":";
  AppendEscaped(out, t.ExtensionName(n.extId));
  out += ",\"dir\":";
  out += (n.flags & ds::kFlagDirectory) ? "true" : "false";
  out += ",\"files\":";
  out += std::to_string(n.fileCount);
  out += ",\"childCount\":";
  out += std::to_string(n.childCount);

  if (depthLeft > 1 && (n.flags & ds::kFlagDirectory) && n.childCount > 0 &&
      n.logicalSize >= minChildSize) {
    const ds::TopSlice top = t.TopChildren(idx, maxChildren);
    if (!top.top.empty()) {
      out += ",\"children\":[";
      bool first = true;
      for (NodeIdx c : top.top) {
        if (!first) out.push_back(',');
        first = false;
        AppendSliceNode(out, t, c, depthLeft - 1, maxChildren, minChildSize);
      }
      if (top.restCount > 0) {
        if (!first) out.push_back(',');
        out += "{\"other\":true,\"name\":\"기타 ";
        out += std::to_string(top.restCount);
        out += "개\",\"size\":";
        out += std::to_string(top.restLogical);
        out += ",\"alloc\":";
        out += std::to_string(top.restAlloc);
        out += ",\"cat\":0,\"ext\":\"\",\"dir\":false,\"files\":0,\"childCount\":0,\"count\":";
        out += std::to_string(top.restCount);
        out.push_back('}');
      }
      out.push_back(']');
    }
  }
  out.push_back('}');
}

#ifdef _WIN32
std::string WideToUtf8(const wchar_t* w, int len) {
  if (!w || len <= 0) return {};
  const int need = WideCharToMultiByte(CP_UTF8, 0, w, len, nullptr, 0, nullptr, nullptr);
  if (need <= 0) return {};
  std::string out(static_cast<size_t>(need), '\0');
  WideCharToMultiByte(CP_UTF8, 0, w, len, out.data(), need, nullptr, nullptr);
  return out;
}

std::string ListVolumesJson() {
  std::string out = "[";
  wchar_t drives[1024];
  const DWORD n = GetLogicalDriveStringsW(1024, drives);
  if (n > 0 && n < 1024) {
    bool first = true;
    for (const wchar_t* p = drives; *p; p += wcslen(p) + 1) {
      const UINT type = GetDriveTypeW(p);
      if (type != DRIVE_FIXED && type != DRIVE_REMOVABLE) continue;
      wchar_t label[128] = {0};
      wchar_t fs[64] = {0};
      DWORD serial = 0, maxComp = 0, fsFlags = 0;
      GetVolumeInformationW(p, label, 128, &serial, &maxComp, &fsFlags, fs, 64);
      ULARGE_INTEGER freeAvail{}, total{}, totalFree{};
      if (!GetDiskFreeSpaceExW(p, &freeAvail, &total, &totalFree)) continue;
      std::string root = WideToUtf8(p, static_cast<int>(wcslen(p)));  // "C:\\"
      std::string name = root;
      if (name.size() >= 2 && name.back() == '\\') name.pop_back();
      if (!first) out.push_back(',');
      first = false;
      out += "{\"root\":";
      AppendEscaped(out, root);
      out += ",\"name\":";
      AppendEscaped(out, name);
      out += ",\"label\":";
      AppendEscaped(out, WideToUtf8(label, static_cast<int>(wcslen(label))));
      out += ",\"fs\":";
      AppendEscaped(out, WideToUtf8(fs, static_cast<int>(wcslen(fs))));
      out += ",\"total\":";
      out += std::to_string(total.QuadPart);
      out += ",\"free\":";
      out += std::to_string(freeAvail.QuadPart);
      out += ",\"fixed\":";
      out += (type == DRIVE_FIXED) ? "true" : "false";
      out.push_back('}');
    }
  }
  out.push_back(']');
  return out;
}
#endif

}  // namespace

// ---------------------------------------------------------------------------
// C ABI
// ---------------------------------------------------------------------------
extern "C" {

DS_API DsHandle ds_create(void) { return new (std::nothrow) ScannerSession(); }

DS_API void ds_destroy(DsHandle h) {
  ScannerSession* s = AsSession(h);
  if (!s) return;
  s->cancel.store(true);
  if (s->worker.joinable()) s->worker.join();
  delete s;
}

DS_API int32_t ds_scan_start(DsHandle h, const char* volumeUtf8, DsScanOptions options) {
  ScannerSession* s = AsSession(h);
  if (!s || !volumeUtf8) return DS_ERR_INVALID_ARG;
  const std::string volume = NormalizeVolumeName(volumeUtf8);
  if (volume.empty()) return DS_ERR_INVALID_ARG;

  if (s->state.load() == DS_STATE_SCANNING) return DS_ERR_BUSY;
  if (s->worker.joinable()) s->worker.join();

  {
    std::lock_guard<std::mutex> lk(s->treeMtx);
    s->tree.Reset(volume);
  }
  {
    std::lock_guard<std::mutex> lk(s->metaMtx);
    s->volumeName = volume;
    s->volumeLabel.clear();
    s->fsName.clear();
    s->mode.clear();
    s->lastError.clear();
    s->finalized = false;
    s->totalBytes = 0;
    s->freeBytes = 0;
    s->clusterSize = 0;
    s->elapsedMs = 0;
    s->currentPath.clear();
    s->hasCurrentPath = false;
    s->issues.clear();
    s->issueTotal = 0;
  }
  ResetCounters(s);
  s->cancel.store(false);
  s->startMs.store(NowMs());
  s->state.store(DS_STATE_SCANNING);

  const uint32_t flags = options.flags;
  const uint32_t threads = options.threadCount;
  try {
    s->worker = std::thread([s, volume, flags, threads]() { WorkerMain(s, volume, flags, threads); });
  } catch (...) {
    std::lock_guard<std::mutex> lk(s->metaMtx);
    s->lastError = "스캔 스레드를 시작하지 못했습니다.";
    s->errorCode.store(DS_ERR_SCAN_FAILED);
    s->endMs.store(NowMs());
    s->state.store(DS_STATE_FAILED);
    return DS_ERR_SCAN_FAILED;
  }
  return DS_OK;
}

DS_API void ds_scan_cancel(DsHandle h) {
  ScannerSession* s = AsSession(h);
  if (!s) return;
  if (s->state.load() == DS_STATE_SCANNING) s->cancel.store(true);
}

DS_API int32_t ds_scan_wait(DsHandle h, uint32_t timeoutMs) {
  ScannerSession* s = AsSession(h);
  if (!s) return -1;
  if (s->state.load() != DS_STATE_SCANNING) return s->state.load();
  std::unique_lock<std::mutex> lk(s->mtx);
  const bool done = s->cv.wait_for(lk, std::chrono::milliseconds(timeoutMs),
                                   [s]() { return s->state.load() != DS_STATE_SCANNING; });
  return done ? s->state.load() : -1;
}

DS_API int32_t ds_get_progress(DsHandle h, DsProgress* out) {
  ScannerSession* s = AsSession(h);
  if (!s || !out) return DS_ERR_INVALID_ARG;
  std::memset(out, 0, sizeof(*out));
  out->state = s->state.load();
  out->errorCode = s->errorCode.load();
  out->percent = s->percent.load();
  out->itemsScanned = s->itemsScanned.load();
  out->filesScanned = s->filesScanned.load();
  out->dirsScanned = s->dirsScanned.load();
  out->bytesSeen = s->bytesSeen.load();
  const int64_t st = s->startMs.load();
  const int64_t en = s->endMs.load();
  if (st > 0) {
    const int64_t endAt = en > 0 ? en : NowMs();
    out->elapsedMs = static_cast<uint64_t>(endAt > st ? endAt - st : 0);
  }
  {
    std::lock_guard<std::mutex> lk(s->metaMtx);
    out->hasPath = s->hasCurrentPath ? 1u : 0u;
  }
  return DS_OK;
}

DS_API uint32_t ds_get_current_path(DsHandle h, char* buf, uint32_t bufLen) {
  ScannerSession* s = AsSession(h);
  if (!s) return 0;
  std::lock_guard<std::mutex> lk(s->metaMtx);
  const uint32_t need = static_cast<uint32_t>(s->currentPath.size() + 1);
  if (buf && bufLen > 0) {
    const size_t n = std::min<size_t>(s->currentPath.size(), bufLen - 1);
    std::memcpy(buf, s->currentPath.data(), n);
    buf[n] = '\0';
  }
  return need;
}

DS_API char* ds_get_volume_stats(DsHandle h) {
  ScannerSession* s = AsSession(h);
  if (!s) return nullptr;
  std::string out = "{\"mode\":";
  {
    std::lock_guard<std::mutex> lk(s->metaMtx);
    const FlatTree& t = s->tree;
    AppendEscaped(out, s->mode);
    out += ",\"volume\":";
    AppendEscaped(out, s->volumeName);
    out += ",\"label\":";
    AppendEscaped(out, s->volumeLabel);
    out += ",\"fs\":";
    AppendEscaped(out, s->fsName);
    out += ",\"total\":";
    out += std::to_string(s->totalBytes);
    out += ",\"free\":";
    out += std::to_string(s->freeBytes);
    out += ",\"cluster\":";
    out += std::to_string(s->clusterSize);
    out += ",\"elapsedMs\":";
    out += std::to_string(s->elapsedMs);
    out += ",\"finalized\":";
    out += s->finalized ? "true" : "false";
    out += ",\"error\":";
    if (s->lastError.empty()) {
      out += "null";
    } else {
      AppendEscaped(out, s->lastError);
    }
    if (!t.Empty()) {
      const FlatNode& root = t.Node(0);
      out += ",\"nodes\":";
      out += std::to_string(t.NodeCount());
      out += ",\"files\":";
      out += std::to_string(root.fileCount);
      uint64_t dirCount = 0;
      for (size_t i = 0; i < t.NodeCount(); ++i) {
        if (t.Node(static_cast<NodeIdx>(i)).flags & ds::kFlagDirectory) ++dirCount;
      }
      out += ",\"dirs\":";
      out += std::to_string(dirCount > 0 ? dirCount - 1 : 0);
      out += ",\"logical\":";
      out += std::to_string(root.logicalSize);
      out += ",\"alloc\":";
      out += std::to_string(root.allocSize);
    }
    out += ",\"issues\":";
    out += std::to_string(s->issueTotal);
    out += ",\"state\":";
    out += std::to_string(s->state.load());
    out.push_back('}');
  }
  return DupToMalloc(out);
}

DS_API char* ds_list_volumes(void) {
#ifdef _WIN32
  return DupToMalloc(ListVolumesJson());
#else
  return DupToMalloc("[]");
#endif
}

DS_API char* ds_get_children(DsHandle h, uint32_t parent, int32_t offset, int32_t limit,
                             uint32_t sortMode) {
  ScannerSession* s = AsSession(h);
  if (!s) return nullptr;
  if (s->state.load() != DS_STATE_COMPLETED) return DupToMalloc(EmptyChildrenJson(parent, "not_ready"));
  const FlatTree& t = s->tree;
  if (t.Empty() || parent >= t.NodeCount()) return DupToMalloc(EmptyChildrenJson(parent, "invalid_node"));

  std::vector<NodeIdx> kids = t.ChildrenSorted(parent, sortMode);
  const int32_t total = static_cast<int32_t>(kids.size());
  const int32_t start = offset < 0 ? 0 : offset;
  int32_t end;
  if (limit <= 0) {
    end = total;
  } else {
    end = start + limit;
    if (end > total) end = total;
  }

  std::string out;
  out.reserve(128 + static_cast<size_t>(end > start ? end - start : 0) * 160);
  out += "{\"parent\":";
  out += std::to_string(parent);
  out += ",\"total\":";
  out += std::to_string(total);
  out += ",\"offset\":";
  out += std::to_string(start);
  out += ",\"items\":[";
  for (int32_t i = start; i < end; ++i) {
    if (i > start) out.push_back(',');
    AppendNodeItem(out, t, kids[static_cast<size_t>(i)], false);
  }
  out += "]}";
  return DupToMalloc(out);
}

DS_API char* ds_get_node_info(DsHandle h, uint32_t node) {
  ScannerSession* s = AsSession(h);
  if (!s) return nullptr;
  if (s->state.load() != DS_STATE_COMPLETED) return DupToMalloc("{\"found\":false,\"error\":\"not_ready\"}");
  const FlatTree& t = s->tree;
  if (t.Empty() || node >= t.NodeCount()) return DupToMalloc("{\"found\":false}");
  const FlatNode& n = t.Node(node);
  std::string out = "{\"found\":true,\"i\":";
  out += std::to_string(node);
  out += ",\"name\":";
  AppendEscaped(out, t.Name(node));
  out += ",\"path\":";
  AppendEscaped(out, t.Path(node));
  out += ",\"dir\":";
  out += (n.flags & ds::kFlagDirectory) ? "true" : "false";
  out += ",\"size\":";
  out += std::to_string(n.logicalSize);
  out += ",\"alloc\":";
  out += std::to_string(n.allocSize);
  out += ",\"files\":";
  out += std::to_string(n.fileCount);
  out += ",\"childCount\":";
  out += std::to_string(n.childCount);
  out += ",\"cat\":";
  out += std::to_string(n.category);
  out += ",\"ext\":";
  AppendEscaped(out, t.ExtensionName(n.extId));
  out += ",\"mtime\":";
  out += std::to_string(FiletimeToUnixMs(n.lastWriteTime));
  out += ",\"flags\":";
  out += std::to_string(static_cast<uint32_t>(n.flags));
  out += ",\"parent\":";
  out += (n.parent == kInvalidNode) ? "-1" : std::to_string(n.parent);
  out.push_back('}');
  return DupToMalloc(out);
}

DS_API char* ds_get_node_path(DsHandle h, uint32_t node) {
  ScannerSession* s = AsSession(h);
  if (!s) return nullptr;
  const FlatTree& t = s->tree;
  if (s->state.load() != DS_STATE_COMPLETED || t.Empty() || node >= t.NodeCount()) {
    return DupToMalloc("");
  }
  return DupToMalloc(t.Path(node));
}

DS_API char* ds_lookup_path_info(DsHandle h, const char* pathUtf8) {
  ScannerSession* s = AsSession(h);
  if (!s || !pathUtf8) return nullptr;
  if (s->state.load() != DS_STATE_COMPLETED) return DupToMalloc("{\"found\":false,\"error\":\"not_ready\"}");
  const FlatTree& t = s->tree;
  const NodeIdx idx = t.ResolvePath(pathUtf8);
  if (idx == kInvalidNode) return DupToMalloc("{\"found\":false}");
  return ds_get_node_info(h, idx);
}

DS_API char* ds_search(DsHandle h, const DsSearchQuery* q) {
  ScannerSession* s = AsSession(h);
  if (!s) return nullptr;
  if (!q) return DupToMalloc("{\"total\":0,\"offset\":0,\"items\":[],\"error\":\"invalid_query\"}");
  if (s->state.load() != DS_STATE_COMPLETED) {
    return DupToMalloc("{\"total\":0,\"offset\":0,\"items\":[],\"error\":\"not_ready\"}");
  }
  const FlatTree& t = s->tree;

  ds::SearchQuery sq;
  if (q->substring) sq.substring = q->substring;
  if (q->extension) sq.extension = q->extension;
  sq.categoryMask = q->categoryMask;
  sq.minSize = q->minSize;
  sq.maxSize = q->maxSize;
  sq.maxMtimeMs = q->maxMtimeMs;
  sq.scope = q->scope;
  sq.flags = q->flags;
  sq.sortMode = q->sortMode;
  sq.offset = q->offset;
  sq.maxResults = q->maxResults;

  ds::SearchResult res;
  t.Search(sq, res);

  std::string out;
  out.reserve(128 + res.hits.size() * 170);
  out += "{\"total\":";
  out += std::to_string(res.totalMatched);
  out += ",\"offset\":";
  out += std::to_string(q->offset);
  out += ",\"items\":[";
  const bool includePath = (q->flags & DS_SEARCH_INCLUDE_PATH) != 0;
  for (size_t i = 0; i < res.hits.size(); ++i) {
    if (i) out.push_back(',');
    AppendNodeItem(out, t, res.hits[i], includePath);
  }
  out += "]}";
  return DupToMalloc(out);
}

DS_API char* ds_get_treemap_slice(DsHandle h, uint32_t node, uint32_t maxDepth,
                                  uint32_t maxChildren, double minFraction) {
  ScannerSession* s = AsSession(h);
  if (!s) return nullptr;
  if (s->state.load() != DS_STATE_COMPLETED) return DupToMalloc("{\"error\":\"not_ready\"}");
  const FlatTree& t = s->tree;
  if (t.Empty() || node >= t.NodeCount()) return DupToMalloc("{\"error\":\"invalid_node\"}");
  if (maxDepth < 1) maxDepth = 1;
  if (maxDepth > 6) maxDepth = 6;
  if (maxChildren < 4) maxChildren = 4;
  if (maxChildren > 128) maxChildren = 128;
  if (minFraction < 0.0) minFraction = 0.0;
  if (minFraction > 1.0) minFraction = 1.0;
  const uint64_t minChildSize =
      static_cast<uint64_t>(static_cast<double>(t.Node(node).logicalSize) * minFraction);
  std::string out;
  out.reserve(4096);
  AppendSliceNode(out, t, node, maxDepth, maxChildren, minChildSize);
  return DupToMalloc(out);
}

DS_API char* ds_get_extension_stats(DsHandle h, uint32_t topN) {
  ScannerSession* s = AsSession(h);
  if (!s) return nullptr;
  if (s->state.load() != DS_STATE_COMPLETED) return DupToMalloc("{\"items\":[],\"error\":\"not_ready\"}");
  const FlatTree& t = s->tree;

  struct Row {
    std::string ext;
    uint64_t logical, alloc, count;
    uint32_t cat;
  };
  std::vector<Row> rows;
  const std::vector<ds::ExtStat>& stats = t.ExtensionStats();
  for (size_t i = 1; i < stats.size(); ++i) {
    if (stats[i].count == 0 || stats[i].logical == 0) continue;
    Row r;
    r.ext = std::string(t.ExtensionName(static_cast<uint32_t>(i)));
    r.logical = stats[i].logical;
    r.alloc = stats[i].alloc;
    r.count = stats[i].count;
    r.cat = FlatTree::ClassifyExtension(r.ext);
    rows.push_back(std::move(r));
  }
  std::sort(rows.begin(), rows.end(), [](const Row& a, const Row& b) {
    if (a.logical != b.logical) return a.logical > b.logical;
    return a.ext < b.ext;
  });
  size_t limit = rows.size();
  if (topN > 0 && limit > topN) limit = topN;
  if (limit > 128) limit = 128;

  std::string out = "{\"items\":[";
  for (size_t i = 0; i < limit; ++i) {
    if (i) out.push_back(',');
    out += "{\"ext\":";
    AppendEscaped(out, rows[i].ext);
    out += ",\"size\":";
    out += std::to_string(rows[i].logical);
    out += ",\"alloc\":";
    out += std::to_string(rows[i].alloc);
    out += ",\"count\":";
    out += std::to_string(rows[i].count);
    out += ",\"cat\":";
    out += std::to_string(rows[i].cat);
    out.push_back('}');
  }
  out += "]}";
  return DupToMalloc(out);
}

DS_API char* ds_get_age_histogram(DsHandle h, uint32_t scope, uint64_t nowMs) {
  ScannerSession* s = AsSession(h);
  if (!s) return nullptr;
  if (s->state.load() != DS_STATE_COMPLETED) {
    return DupToMalloc("{\"error\":\"not_ready\",\"buckets\":[]}");
  }
  const FlatTree& t = s->tree;
  if (t.Empty()) return DupToMalloc("{\"error\":\"empty\",\"buckets\":[]}");
  static const uint32_t kBounds[] = {30, 90, 180, 365, 730, 1825};
  static const char* const kLabels[] = {"1개월 미만", "1~3개월", "3~6개월", "6~12개월",
                                        "1~2년",     "2~5년",    "5년 초과"};
  constexpr size_t kBoundCount = sizeof(kBounds) / sizeof(kBounds[0]);
  const std::vector<ds::AgeBucket> buckets = t.AgeHistogram(scope, nowMs, kBounds, kBoundCount);
  std::string out = "{\"scope\":";
  out += std::to_string(scope);
  out += ",\"nowMs\":";
  out += std::to_string(nowMs);
  out += ",\"bounds\":[";
  for (size_t i = 0; i < kBoundCount; ++i) {
    if (i) out.push_back(',');
    out += std::to_string(kBounds[i]);
  }
  out += "],\"buckets\":[";
  for (size_t i = 0; i < buckets.size(); ++i) {
    if (i) out.push_back(',');
    out += "{\"label\":";
    AppendEscaped(out, i < kBoundCount ? kLabels[i] : kLabels[kBoundCount]);
    out += ",\"maxDays\":";
    out += std::to_string(i < kBoundCount ? kBounds[i] : 0u);
    out += ",\"count\":";
    out += std::to_string(buckets[i].count);
    out += ",\"logical\":";
    out += std::to_string(buckets[i].logical);
    out += ",\"alloc\":";
    out += std::to_string(buckets[i].alloc);
    out.push_back('}');
  }
  out += "]}";
  return DupToMalloc(out);
}

DS_API char* ds_get_scan_issues(DsHandle h, uint32_t offset, uint32_t limit) {
  ScannerSession* s = AsSession(h);
  if (!s) return nullptr;
  if (s->state.load() != DS_STATE_COMPLETED) {
    return DupToMalloc("{\"total\":0,\"offset\":0,\"items\":[],\"error\":\"not_ready\"}");
  }
  std::lock_guard<std::mutex> lk(s->metaMtx);
  const uint64_t total = s->issueTotal;
  const uint64_t stored = static_cast<uint64_t>(s->issues.size());
  const uint64_t start = offset < stored ? offset : stored;
  uint64_t end = limit == 0 ? stored : start + limit;
  if (end > stored) end = stored;
  std::string out = "{\"total\":";
  out += std::to_string(total);
  out += ",\"offset\":";
  out += std::to_string(start);
  out += ",\"items\":[";
  for (uint64_t i = start; i < end; ++i) {
    if (i > start) out.push_back(',');
    const ds::ScanIssue& it = s->issues[static_cast<size_t>(i)];
    out += "{\"path\":";
    AppendEscaped(out, it.path);
    out += ",\"error\":";
    AppendEscaped(out, it.error);
    out += ",\"code\":";
    out += std::to_string(it.code);
    out.push_back('}');
  }
  out += "]}";
  return DupToMalloc(out);
}

DS_API int32_t ds_tag_category_by_names(DsHandle h, const char* basePathUtf8, const char* const* names,
                                        uint32_t count, uint32_t category) {
  ScannerSession* s = AsSession(h);
  if (!s || !basePathUtf8 || !names) return DS_ERR_INVALID_ARG;
  if (s->state.load() != DS_STATE_COMPLETED) return DS_ERR_NOT_READY;
  std::lock_guard<std::mutex> lk(s->treeMtx);
  FlatTree& t = s->tree;
  const NodeIdx base = t.ResolvePath(basePathUtf8);
  if (base == kInvalidNode) return DS_ERR_NOT_FOUND;
  int32_t tagged = 0;
  for (uint32_t i = 0; i < count; ++i) {
    if (!names[i]) continue;
    const NodeIdx c = t.FindChildByName(base, names[i]);
    if (c == kInvalidNode) continue;
    t.TagSubtree(c, category);
    ++tagged;
  }
  return tagged;
}

DS_API void ds_free_buffer(void* p) { std::free(p); }

DS_API char* ds_get_last_error(DsHandle h) {
  ScannerSession* s = AsSession(h);
  if (!s) return DupToMalloc("");
  std::lock_guard<std::mutex> lk(s->metaMtx);
  return DupToMalloc(s->lastError);
}

}  // extern "C"
