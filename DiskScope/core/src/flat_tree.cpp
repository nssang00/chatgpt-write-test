// flat_tree.cpp — DiskScope 컴팩트 플랫 트리 구현 (크로스 플랫폼, 표준 C++20만 사용)
#include "flat_tree.hpp"

#include <algorithm>
#include <cstring>

namespace ds {
namespace {

inline char LowerCh(char c) { return (c >= 'A' && c <= 'Z') ? static_cast<char>(c + 32) : c; }

// a(임의) 와 bLower(이미 소문자) 를 ASCII 대소문자 무시 비교
inline bool EqILower(std::string_view a, std::string_view bLower) {
  if (a.size() != bLower.size()) return false;
  for (size_t i = 0; i < a.size(); ++i) {
    if (LowerCh(a[i]) != bLower[i]) return false;
  }
  return true;
}

inline std::string LowerCopy(std::string_view s) {
  std::string out(s);
  for (char& c : out) c = LowerCh(c);
  return out;
}

// hay 안에 needleLower(소문자)가 있는지 (ASCII 대소문자 무시)
bool ContainsLower(std::string_view hay, std::string_view needleLower) {
  if (needleLower.empty()) return true;
  if (needleLower.size() > hay.size()) return false;
  const size_t last = hay.size() - needleLower.size();
  for (size_t i = 0; i <= last; ++i) {
    size_t j = 0;
    while (j < needleLower.size() && LowerCh(hay[i + j]) == needleLower[j]) ++j;
    if (j == needleLower.size()) return true;
  }
  return false;
}

int CompareNamesI(std::string_view a, std::string_view b) {
  const size_t n = std::min(a.size(), b.size());
  for (size_t i = 0; i < n; ++i) {
    const unsigned char x = static_cast<unsigned char>(LowerCh(a[i]));
    const unsigned char y = static_cast<unsigned char>(LowerCh(b[i]));
    if (x != y) return x < y ? -1 : 1;
  }
  if (a.size() == b.size()) return 0;
  return a.size() < b.size() ? -1 : 1;
}

// ---------------------------------------------------------------------------
// 폴더 이름 규칙 (소문자, 규칙이 더하는 비트만 — 부모 비트는 상속됨)
// ---------------------------------------------------------------------------
const std::unordered_map<std::string_view, uint32_t>& DirRules() {
  using namespace std::literals;
  constexpr uint32_t kDev = kCatDevCache | kCatTempCache;
  static const std::unordered_map<std::string_view, uint32_t> k = {
      // AppData
      {"appdata"sv, kCatAppData},
      // Windows 시스템
      {"winsxs"sv, kCatSystem},        {"system32"sv, kCatSystem},
      {"syswow64"sv, kCatSystem},      {"$winreagent"sv, kCatSystem},
      {"$windows.~bt"sv, kCatSystem},  {"boot"sv, kCatSystem},
      // 임시 / 일반 캐시
      {"temp"sv, kCatTempCache},           {"tmp"sv, kCatTempCache},
      {"cache"sv, kCatTempCache},          {"caches"sv, kCatTempCache},
      {"temporary internet files"sv, kCatTempCache},
      {"inetcache"sv, kCatTempCache},      {"$recycle.bin"sv, kCatTempCache},
      {"crashdumps"sv, kCatTempCache},     {"webcache"sv, kCatTempCache},
      {"gpucache"sv, kCatTempCache},       {"code cache"sv, kCatTempCache},
      {"service worker"sv, kCatTempCache}, {"crashpad"sv, kCatTempCache},
      {"d3dscache"sv, kCatTempCache},      {"dxcache"sv, kCatTempCache},
      {"glcache"sv, kCatTempCache},        {"logs"sv, kCatTempCache},
      {"wer"sv, kCatTempCache},            {"cachestorage"sv, kCatTempCache},
      {"shadercache"sv, kCatTempCache},    {"download cache"sv, kCatTempCache},
      // 개발 캐시
      {"node_modules"sv, kDev},       {".npm"sv, kDev},
      {".gradle"sv, kDev},            {".cargo"sv, kDev},
      {".nuget"sv, kDev},             {".m2"sv, kDev},
      {".pub-cache"sv, kDev},         {"__pycache__"sv, kDev},
      {".pytest_cache"sv, kDev},      {".mypy_cache"sv, kDev},
      {".yarn"sv, kDev},              {".pnpm-store"sv, kDev},
      {"pnpm-store"sv, kDev},         {".deno"sv, kDev},
      {".bun"sv, kDev},               {".parcel-cache"sv, kDev},
      {".next"sv, kDev},              {".nuxt"sv, kDev},
      {".sass-cache"sv, kDev},        {"bower_components"sv, kDev},
      {".dart_tool"sv, kDev},         {".terraform"sv, kDev},
      {".ivy2"sv, kDev},              {".sbt"sv, kDev},
      {".cache"sv, kDev},
  };
  return k;
}

// ---------------------------------------------------------------------------
// 확장자 규칙 (소문자, 점 없음)
// ---------------------------------------------------------------------------
const std::unordered_map<std::string_view, uint32_t>& ExtRules() {
  using namespace std::literals;
  static const std::unordered_map<std::string_view, uint32_t> k = {
      // 설치 관리자 / 패키지
      {"exe"sv, kCatInstaller}, {"msi"sv, kCatInstaller}, {"msix"sv, kCatInstaller},
      {"msixbundle"sv, kCatInstaller}, {"appx"sv, kCatInstaller}, {"appxbundle"sv, kCatInstaller},
      {"msp"sv, kCatInstaller}, {"msu"sv, kCatInstaller}, {"cab"sv, kCatInstaller},
      // 디스크 이미지
      {"iso"sv, kCatDiskImage}, {"img"sv, kCatDiskImage}, {"vhd"sv, kCatDiskImage},
      {"vhdx"sv, kCatDiskImage}, {"wim"sv, kCatDiskImage}, {"esd"sv, kCatDiskImage},
      {"dmg"sv, kCatDiskImage},
      // 영상
      {"mp4"sv, kCatMedia}, {"mkv"sv, kCatMedia}, {"avi"sv, kCatMedia}, {"mov"sv, kCatMedia},
      {"wmv"sv, kCatMedia}, {"webm"sv, kCatMedia}, {"flv"sv, kCatMedia}, {"mpg"sv, kCatMedia},
      {"mpeg"sv, kCatMedia}, {"m4v"sv, kCatMedia}, {"ts"sv, kCatMedia}, {"m2ts"sv, kCatMedia},
      {"3gp"sv, kCatMedia},
      // 음악
      {"mp3"sv, kCatMedia}, {"flac"sv, kCatMedia}, {"wav"sv, kCatMedia}, {"aac"sv, kCatMedia},
      {"m4a"sv, kCatMedia}, {"ogg"sv, kCatMedia}, {"wma"sv, kCatMedia}, {"opus"sv, kCatMedia},
      // 사진
      {"jpg"sv, kCatMedia}, {"jpeg"sv, kCatMedia}, {"png"sv, kCatMedia}, {"gif"sv, kCatMedia},
      {"bmp"sv, kCatMedia}, {"webp"sv, kCatMedia}, {"heic"sv, kCatMedia}, {"heif"sv, kCatMedia},
      {"tif"sv, kCatMedia}, {"tiff"sv, kCatMedia}, {"raw"sv, kCatMedia}, {"cr2"sv, kCatMedia},
      {"nef"sv, kCatMedia}, {"arw"sv, kCatMedia}, {"dng"sv, kCatMedia}, {"psd"sv, kCatMedia},
      {"svg"sv, kCatMedia},
      // 압축
      {"zip"sv, kCatArchive}, {"7z"sv, kCatArchive}, {"rar"sv, kCatArchive}, {"tar"sv, kCatArchive},
      {"gz"sv, kCatArchive}, {"tgz"sv, kCatArchive}, {"xz"sv, kCatArchive}, {"bz2"sv, kCatArchive},
      {"zst"sv, kCatArchive}, {"lz4"sv, kCatArchive}, {"zipx"sv, kCatArchive}, {"alz"sv, kCatArchive},
      {"jar"sv, kCatArchive | kCatDevBuild},
      // 문서
      {"pdf"sv, kCatDocument}, {"doc"sv, kCatDocument}, {"docx"sv, kCatDocument},
      {"xls"sv, kCatDocument}, {"xlsx"sv, kCatDocument}, {"ppt"sv, kCatDocument},
      {"pptx"sv, kCatDocument}, {"hwp"sv, kCatDocument}, {"hwpx"sv, kCatDocument},
      {"txt"sv, kCatDocument}, {"md"sv, kCatDocument}, {"csv"sv, kCatDocument},
      {"rtf"sv, kCatDocument}, {"odt"sv, kCatDocument},
      // 빌드 산출물
      {"obj"sv, kCatDevBuild}, {"pdb"sv, kCatDevBuild}, {"ilk"sv, kCatDevBuild},
      {"lib"sv, kCatDevBuild}, {"o"sv, kCatDevBuild}, {"a"sv, kCatDevBuild},
      {"class"sv, kCatDevBuild}, {"pyc"sv, kCatDevBuild}, {"pyo"sv, kCatDevBuild},
      {"dylib"sv, kCatDevBuild}, {"exp"sv, kCatDevBuild}, {"ipdb"sv, kCatDevBuild},
      // 임시/캐시 성격의 파일
      {"tmp"sv, kCatTempCache}, {"temp"sv, kCatTempCache}, {"log"sv, kCatTempCache},
      {"dmp"sv, kCatTempCache}, {"mdmp"sv, kCatTempCache}, {"part"sv, kCatTempCache},
      {"crdownload"sv, kCatTempCache}, {"bak"sv, kCatTempCache}, {"old"sv, kCatTempCache},
      {"chk"sv, kCatTempCache}, {"gid"sv, kCatTempCache}, {"etl"sv, kCatTempCache},
      // 시스템 바이너리
      {"sys"sv, kCatSystem}, {"dll"sv, kCatSystem}, {"mui"sv, kCatSystem},
      {"drv"sv, kCatSystem}, {"ocx"sv, kCatSystem}, {"cpl"sv, kCatSystem},
  };
  return k;
}

}  // namespace

// ---------------------------------------------------------------------------
// FlatTree
// ---------------------------------------------------------------------------
FlatTree::FlatTree() {
  nodes_.reserve(1 << 16);
  pool_.reserve(1 << 22);
  extIndex_.reserve(256);
}

void FlatTree::Reset(std::string_view rootName) {
  nodes_.clear();
  pool_.clear();
  extNames_.clear();
  extIndex_.clear();
  extStats_.clear();
  finalized_ = false;
  tagCount_ = 0;

  extNames_.emplace_back();  // extId 0 = 확장자 없음
  extStats_.emplace_back();

  FlatNode root{};
  root.parent = kInvalidNode;
  root.firstChild = kInvalidNode;
  root.lastChild = kInvalidNode;
  root.nextSibling = kInvalidNode;
  root.prevSibling = kInvalidNode;
  root.nameOffset = 0;
  root.nameLen = static_cast<uint32_t>(rootName.size());
  root.depth = 0;
  root.flags = kFlagDirectory;
  root.category = kCatNone;
  pool_.assign(rootName.begin(), rootName.end());
  nodes_.push_back(root);
  if (pool_.capacity() < (1u << 20)) pool_.reserve(1u << 20);
}

uint32_t FlatTree::ClassifyChild(uint32_t parentCategory, std::string_view name, bool isDir,
                                 uint32_t depth) {
  uint32_t cat = parentCategory;
  if (isDir) {
    if (name.size() <= 48) {
      const std::string low = LowerCopy(name);
      const auto& rules = DirRules();
      const auto it = rules.find(low);
      if (it != rules.end()) cat |= it->second;
    }
    // 최상위 "Windows" 폴더만 시스템으로 본다 (사용자 폴더 이름 오탐 방지)
    if (depth == 1 && EqILower(name, "windows")) cat |= kCatSystem;
  } else {
    const size_t dot = name.rfind('.');
    if (dot != std::string_view::npos && dot > 0 && dot + 1 < name.size() &&
        name.size() - dot - 1 <= 16) {
      const std::string ext = LowerCopy(name.substr(dot + 1));
      const auto& rules = ExtRules();
      const auto it = rules.find(ext);
      if (it != rules.end()) cat |= it->second;
    }
    // Windows 시스템 폴더 안의 .exe 는 "설치파일"로 보지 않는다
    if ((parentCategory & kCatSystem) != 0) cat &= ~static_cast<uint32_t>(kCatInstaller);
  }
  return cat;
}

uint32_t FlatTree::ClassifyExtension(std::string_view ext) {
  if (!ext.empty() && ext.front() == '.') ext.remove_prefix(1);
  if (ext.empty() || ext.size() > 16) return 0u;
  const std::string low = LowerCopy(ext);
  const auto& rules = ExtRules();
  const auto it = rules.find(low);
  return it == rules.end() ? 0u : it->second;
}

uint32_t FlatTree::FindOrAddExtension(std::string_view extLower) {
  auto it = extIndex_.find(std::string(extLower));
  if (it != extIndex_.end()) return it->second;
  const uint32_t id = static_cast<uint32_t>(extNames_.size());
  extNames_.emplace_back(extLower);
  extIndex_.emplace(std::string(extLower), id);
  return id;
}

uint32_t FlatTree::ExtensionId(std::string_view ext) const {
  if (!ext.empty() && ext.front() == '.') ext.remove_prefix(1);
  if (ext.empty() || ext.size() > 16) return 0;
  const auto it = extIndex_.find(LowerCopy(ext));
  return it == extIndex_.end() ? 0 : it->second;
}

std::string_view FlatTree::ExtensionName(uint32_t extId) const {
  if (extId >= extNames_.size()) return {};
  return extNames_[extId];
}

NodeIdx FlatTree::AddNode(NodeIdx parent, std::string_view utf8Name, uint64_t logicalSize,
                          uint64_t allocSize, uint64_t lastWriteTime, uint16_t flags) {
  if (finalized_ || nodes_.empty() || parent >= nodes_.size() || utf8Name.empty()) {
    return kInvalidNode;
  }
  if (nodes_.size() >= static_cast<size_t>(kInvalidNode)) return kInvalidNode;  // 40억 노드 상한
  if (pool_.size() + utf8Name.size() > 0xF0000000ull) return kInvalidNode;

  const bool isDir = (flags & kFlagDirectory) != 0;
  if (isDir) {
    logicalSize = 0;
    allocSize = 0;
  }

  uint32_t extId = 0;
  if (!isDir) {
    const size_t dot = utf8Name.rfind('.');
    if (dot != std::string_view::npos && dot > 0 && dot + 1 < utf8Name.size() &&
        utf8Name.size() - dot - 1 <= 16) {
      extId = FindOrAddExtension(LowerCopy(utf8Name.substr(dot + 1)));
    }
  }

  const uint32_t parentCat = nodes_[parent].category;
  uint32_t depth32 = static_cast<uint32_t>(nodes_[parent].depth) + 1u;
  if (depth32 > 0xFFFFu) depth32 = 0xFFFFu;
  const uint32_t cat = ClassifyChild(parentCat, utf8Name, isDir, depth32);

  FlatNode n{};
  n.logicalSize = logicalSize;
  n.allocSize = allocSize;
  n.lastWriteTime = lastWriteTime;
  n.parent = parent;
  n.firstChild = kInvalidNode;
  n.lastChild = kInvalidNode;
  n.nextSibling = kInvalidNode;
  n.prevSibling = kInvalidNode;
  n.nameOffset = static_cast<uint32_t>(pool_.size());
  n.nameLen = static_cast<uint32_t>(utf8Name.size());
  n.extId = extId;
  n.category = cat;
  n.childCount = 0;
  n.fileCount = 0;
  n.depth = static_cast<uint16_t>(depth32);
  n.flags = flags;

  pool_.append(utf8Name.data(), utf8Name.size());

  const NodeIdx idx = static_cast<NodeIdx>(nodes_.size());
  nodes_.push_back(n);  // 재할당될 수 있으므로 이후 부모 참조는 인덱스로 다시 얻는다

  FlatNode& p = nodes_[parent];
  if (p.lastChild == kInvalidNode) {
    p.firstChild = idx;
  } else {
    nodes_[p.lastChild].nextSibling = idx;
    nodes_[idx].prevSibling = p.lastChild;
  }
  p.lastChild = idx;
  p.childCount += 1;
  return idx;
}

void FlatTree::Finalize() {
  if (nodes_.empty() || finalized_) return;

  // 폴더 누적값 초기화 (안전을 위해 다시 0으로)
  for (size_t i = 0; i < nodes_.size(); ++i) {
    if (nodes_[i].flags & kFlagDirectory) {
      nodes_[i].logicalSize = 0;
      nodes_[i].allocSize = 0;
    }
    nodes_[i].fileCount = 0;
  }

  // 부모 인덱스 < 자식 인덱스 이므로 역순 한 번이면 bottom-up 롤업이 끝난다
  for (size_t i = nodes_.size(); i-- > 1;) {
    FlatNode& n = nodes_[i];
    FlatNode& p = nodes_[n.parent];
    if ((n.flags & kFlagHardlinkDuplicate) == 0) {
      p.logicalSize += n.logicalSize;
      p.allocSize += n.allocSize;
    }
    p.fileCount += (n.flags & kFlagDirectory) ? n.fileCount : 1u;
  }

  // 확장자 통계 (하드링크 중복 제외 — 합계와 일치)
  extStats_.assign(extNames_.size(), ExtStat{});
  for (size_t i = 0; i < extStats_.size(); ++i) extStats_[i].extId = static_cast<uint32_t>(i);
  for (size_t i = 1; i < nodes_.size(); ++i) {
    const FlatNode& n = nodes_[i];
    if ((n.flags & kFlagDirectory) || n.extId == 0) continue;
    if (n.flags & kFlagHardlinkDuplicate) continue;
    ExtStat& s = extStats_[n.extId];
    s.logical += n.logicalSize;
    s.alloc += n.allocSize;
    s.count += 1;
  }
  finalized_ = true;
}

std::string FlatTree::Path(NodeIdx i) const {
  if (i >= nodes_.size()) return {};
  std::vector<NodeIdx> chain;
  chain.reserve(32);
  for (NodeIdx a = i; a != kInvalidNode; a = nodes_[a].parent) {
    chain.push_back(a);
    if (chain.size() > nodes_.size()) break;  // 손상 방지
  }
  std::string out;
  out.reserve(64);
  for (auto it = chain.rbegin(); it != chain.rend(); ++it) {
    if (!out.empty()) out.push_back('\\');
    const std::string_view nm = Name(*it);
    out.append(nm.data(), nm.size());
  }
  return out;
}

bool FlatTree::LessNodes(NodeIdx a, NodeIdx b, uint32_t sortMode) const {
  const FlatNode& na = nodes_[a];
  const FlatNode& nb = nodes_[b];
  switch (sortMode) {
    case kSortNameAsc: {
      const int c = CompareNamesI(Name(a), Name(b));
      if (c != 0) return c < 0;
      return a < b;
    }
    case kSortAllocDesc:
      if (na.allocSize != nb.allocSize) return na.allocSize > nb.allocSize;
      break;
    case kSortMtimeDesc:
      if (na.lastWriteTime != nb.lastWriteTime) return na.lastWriteTime > nb.lastWriteTime;
      break;
    case kSortSizeDesc:
    default:
      if (na.logicalSize != nb.logicalSize) return na.logicalSize > nb.logicalSize;
      break;
  }
  const int c = CompareNamesI(Name(a), Name(b));
  if (c != 0) return c < 0;
  return a < b;
}

void FlatTree::SortNodes(std::vector<NodeIdx>& v, uint32_t sortMode) const {
  if (v.size() < 2) return;
  std::sort(v.begin(), v.end(),
            [this, sortMode](NodeIdx x, NodeIdx y) { return LessNodes(x, y, sortMode); });
}

std::vector<NodeIdx> FlatTree::ChildrenSorted(NodeIdx parent, uint32_t sortMode) const {
  std::vector<NodeIdx> v;
  if (parent >= nodes_.size()) return v;
  const uint32_t cnt = nodes_[parent].childCount;
  v.reserve(cnt);
  for (NodeIdx c = nodes_[parent].firstChild; c != kInvalidNode; c = nodes_[c].nextSibling) {
    v.push_back(c);
  }
  SortNodes(v, sortMode);
  return v;
}

TopSlice FlatTree::TopChildren(NodeIdx parent, uint32_t maxCount) const {
  TopSlice out;
  if (parent >= nodes_.size()) return out;
  std::vector<NodeIdx> all;
  all.reserve(nodes_[parent].childCount);
  for (NodeIdx c = nodes_[parent].firstChild; c != kInvalidNode; c = nodes_[c].nextSibling) {
    all.push_back(c);
  }
  if (all.size() <= maxCount) {
    SortNodes(all, kSortSizeDesc);
    out.top = std::move(all);
    return out;
  }
  std::partial_sort(all.begin(), all.begin() + maxCount, all.end(),
                    [this](NodeIdx x, NodeIdx y) { return LessNodes(x, y, kSortSizeDesc); });
  out.top.assign(all.begin(), all.begin() + maxCount);
  for (size_t i = maxCount; i < all.size(); ++i) {
    out.restLogical += nodes_[all[i]].logicalSize;
    out.restAlloc += nodes_[all[i]].allocSize;
    out.restCount += 1;
  }
  return out;
}

void FlatTree::Search(const SearchQuery& q, SearchResult& out) const {
  out.totalMatched = 0;
  out.hits.clear();
  if (nodes_.empty()) return;

  const std::string needle = LowerCopy(q.substring);

  bool hasExt = false;
  uint32_t extIdFilter = 0;
  if (!q.extension.empty()) {
    extIdFilter = ExtensionId(q.extension);
    if (extIdFilter == 0) return;  // 트리에 존재하지 않는 확장자
    hasExt = true;
  }

  const NodeIdx scope = (q.scope != kInvalidNode && q.scope < nodes_.size()) ? q.scope : 0;
  const bool matchPath = (q.flags & kSearchMatchPath) != 0;
  const bool wantFiles = (q.flags & kSearchIncludeFiles) != 0;
  const bool wantDirs = (q.flags & kSearchIncludeDirs) != 0;
  const bool includeScope = (q.flags & kSearchIncludeScopeRoot) != 0;

  struct Frame {
    NodeIdx node;
    bool pathMatched;
  };
  std::vector<Frame> stack;
  stack.reserve(256);

  bool scopePathMatched = needle.empty();
  if (matchPath && !needle.empty()) {
    for (NodeIdx a = scope; a != kInvalidNode; a = nodes_[a].parent) {
      if (ContainsLower(Name(a), needle)) {
        scopePathMatched = true;
        break;
      }
    }
  }
  stack.push_back({scope, scopePathMatched});

  while (!stack.empty()) {
    const Frame f = stack.back();
    stack.pop_back();
    const NodeIdx idx = f.node;
    const FlatNode& n = nodes_[idx];
    const bool isDir = (n.flags & kFlagDirectory) != 0;

    bool candidate;
    if (matchPath) {
      candidate = f.pathMatched;
    } else {
      candidate = needle.empty() || ContainsLower(Name(idx), needle);
    }
    if (idx == scope && !includeScope) candidate = false;
    if (candidate) {
      if (isDir ? !wantDirs : !wantFiles) candidate = false;
    }
    if (candidate && hasExt) {
      if (isDir || n.extId != extIdFilter) candidate = false;
    }
    if (candidate && q.categoryMask != 0) {
      if ((n.category & q.categoryMask) == 0) candidate = false;
    }
    if (candidate && n.logicalSize < q.minSize) candidate = false;
    if (candidate && q.maxSize != 0 && n.logicalSize > q.maxSize) candidate = false;
    if (candidate && q.maxMtimeMs != 0) {
      // 수정 시각이 미상(0)이거나 기준보다 최근이면 제외
      const uint64_t ms = n.lastWriteTime == 0 ? 0 : FiletimeToUnixMs(n.lastWriteTime);
      if (ms == 0 || ms > q.maxMtimeMs) candidate = false;
    }
    if (candidate) out.hits.push_back(idx);

    for (NodeIdx c = n.firstChild; c != kInvalidNode; c = nodes_[c].nextSibling) {
      bool cpm = f.pathMatched;
      if (matchPath && !cpm && !needle.empty()) cpm = ContainsLower(Name(c), needle);
      stack.push_back({c, cpm});
    }
  }

  out.totalMatched = out.hits.size();
  SortNodes(out.hits, q.sortMode);
  if (q.offset > 0) {
    if (q.offset >= out.hits.size()) {
      out.hits.clear();
    } else {
      out.hits.erase(out.hits.begin(), out.hits.begin() + static_cast<std::ptrdiff_t>(q.offset));
    }
  }
  if (q.maxResults != 0 && out.hits.size() > q.maxResults) out.hits.resize(q.maxResults);
}

NodeIdx FlatTree::FindChildByName(NodeIdx parent, std::string_view name) const {
  if (parent >= nodes_.size() || name.empty()) return kInvalidNode;
  const std::string low = LowerCopy(name);
  for (NodeIdx c = nodes_[parent].firstChild; c != kInvalidNode; c = nodes_[c].nextSibling) {
    if (EqILower(Name(c), low)) return c;
  }
  return kInvalidNode;
}

NodeIdx FlatTree::ResolvePath(std::string_view path) const {
  if (nodes_.empty()) return kInvalidNode;
  if (path.rfind("\\\\?\\", 0) == 0) path.remove_prefix(4);
  // "\\?\Volume{..}" 같은 경로는 지원하지 않는다
  if (path.rfind("\\\\.\\", 0) == 0) path.remove_prefix(4);

  NodeIdx cur = 0;
  bool first = true;
  size_t i = 0;
  while (i < path.size()) {
    while (i < path.size() && (path[i] == '\\' || path[i] == '/')) ++i;
    const size_t start = i;
    while (i < path.size() && path[i] != '\\' && path[i] != '/') ++i;
    if (i == start) break;
    const std::string_view seg = path.substr(start, i - start);
    if (first) {
      const std::string_view rootName = Name(0);
      std::string_view rn = rootName;
      if (rn.size() == 2 && rn[1] == ':' && seg.size() == 1 && EqILower(seg, LowerCopy(rn.substr(0, 1)))) {
        first = false;
        continue;
      }
      if (EqILower(seg, LowerCopy(rn))) {
        first = false;
        continue;
      }
      return kInvalidNode;
    }
    cur = FindChildByName(cur, seg);
    if (cur == kInvalidNode) return kInvalidNode;
  }
  return first ? kInvalidNode : cur;
}

uint64_t FlatTree::FiletimeToUnixMs(uint64_t filetime) {
  constexpr uint64_t kEpoch = 116444736000000000ull;  // 1970-01-01 (100ns)
  if (filetime < kEpoch) return 0;
  return (filetime - kEpoch) / 10000ull;
}

uint64_t FlatTree::UnixMsToFiletime(uint64_t unixMs) {
  constexpr uint64_t kEpoch = 116444736000000000ull;
  return unixMs * 10000ull + kEpoch;
}

std::vector<AgeBucket> FlatTree::AgeHistogram(NodeIdx scope, uint64_t nowMs,
                                              const uint32_t* boundsDays, size_t boundCount) const {
  std::vector<AgeBucket> out;
  out.assign(boundCount + 1, AgeBucket{});
  for (size_t i = 0; i < boundCount; ++i) out[i].maxDays = boundsDays ? boundsDays[i] : 0;
  out[boundCount].maxDays = 0;  // 마지막 구간 = 상한 없음
  if (nodes_.empty()) return out;
  NodeIdx root = (scope != kInvalidNode && scope < nodes_.size()) ? scope : 0;

  std::vector<NodeIdx> stack;
  stack.reserve(256);
  stack.push_back(root);
  while (!stack.empty()) {
    const NodeIdx idx = stack.back();
    stack.pop_back();
    const FlatNode& n = nodes_[idx];
    if (n.flags & kFlagDirectory) {
      for (NodeIdx c = n.firstChild; c != kInvalidNode; c = nodes_[c].nextSibling) stack.push_back(c);
      continue;
    }
    if (n.flags & kFlagHardlinkDuplicate) continue;
    uint64_t ageDays = 0;
    if (n.lastWriteTime != 0) {
      const uint64_t ms = FiletimeToUnixMs(n.lastWriteTime);
      if (ms != 0 && nowMs > ms) ageDays = (nowMs - ms) / 86400000ull;
    }
    size_t bucket = boundCount;
    for (size_t i = 0; i < boundCount; ++i) {
      if (boundsDays[i] != 0 && ageDays < boundsDays[i]) {
        bucket = i;
        break;
      }
    }
    out[bucket].count += 1;
    out[bucket].logical += n.logicalSize;
    out[bucket].alloc += n.allocSize;
  }
  return out;
}

void FlatTree::AddNodeFlags(NodeIdx node, uint16_t addFlags) {
  if (node < nodes_.size()) nodes_[node].flags |= addFlags;
}

void FlatTree::TagSubtree(NodeIdx node, uint32_t categoryMask) {
  if (node >= nodes_.size() || categoryMask == 0) return;
  std::vector<NodeIdx> stack;
  stack.push_back(node);
  while (!stack.empty()) {
    const NodeIdx i = stack.back();
    stack.pop_back();
    if ((nodes_[i].category & categoryMask) != categoryMask) {
      nodes_[i].category |= categoryMask;
      ++tagCount_;
    }
    for (NodeIdx c = nodes_[i].firstChild; c != kInvalidNode; c = nodes_[c].nextSibling) {
      stack.push_back(c);
    }
  }
}

}  // namespace ds
