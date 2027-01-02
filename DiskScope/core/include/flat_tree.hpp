// flat_tree.hpp — DiskScope 스캔 코어의 크로스 플랫폼 컴팩트 플랫 트리
//
// 설계 원칙
//  * 파일/폴더마다 힙 객체를 만들지 않는다. 모든 노드는 연속 배열(FlatNode)에 들어가고
//    이름은 단일 UTF-8 문자열 풀(pool_)에 오프셋/길이로 저장한다.
//  * 부모는 항상 자식보다 인덱스가 작다(부모가 먼저 추가됨) → 롤업은 인덱스 역순 1회 순회로 끝난다.
//  * 이 헤더/구현은 Windows 헤더에 의존하지 않으므로 Linux에서도 단위 테스트가 그대로 돈다.
//
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace ds {

using NodeIdx = uint32_t;
inline constexpr NodeIdx kInvalidNode = 0xFFFFFFFFu;

// ---------------------------------------------------------------------------
// 노드 플래그
// ---------------------------------------------------------------------------
enum NodeFlags : uint16_t {
  kFlagNone = 0u,
  kFlagDirectory = 1u << 0,
  kFlagReparsePoint = 1u << 1,  // 심볼릭 링크/정션 — 하위로 내려가지 않는다
  kFlagHidden = 1u << 2,
  kFlagSystem = 1u << 3,
  kFlagHardlinkDuplicate = 1u << 4,  // 같은 파일의 추가 하드링크: 표시만 하고 크기 합산에서 제외
  kFlagUnreadable = 1u << 5,
  kFlagResident = 1u << 6,      // NTFS 상주(resident) $DATA
  kFlagCompressed = 1u << 7,
  kFlagSparse = 1u << 8,
  kFlagCloudRecall = 1u << 9,   // OneDrive 등 온라인 전용 스텁 (FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS/OPEN)
  kFlagOffline = 1u << 10,      // 오프라인 속성 (FILE_ATTRIBUTE_OFFLINE)
};

// 노드 플래그의 JSON 노출용 비트 (scanner_api.h 의 DS_FLAG_* 와 동일 값)
inline constexpr uint16_t kExposedCloudRecall = kFlagCloudRecall;
inline constexpr uint16_t kExposedOffline = kFlagOffline;

// ---------------------------------------------------------------------------
// 노드 분류 비트 (스마트 필터 칩이 그대로 사용)
//   상위 폴더의 비트를 자식이 물려받고, 이름/확장자 규칙이 비트를 더한다.
// ---------------------------------------------------------------------------
enum NodeCategory : uint32_t {
  kCatNone = 0u,
  kCatInstaller = 1u << 0,   // 설치 관리자/패키지 (.exe .msi .msix .appx .cab …)
  kCatTempCache = 1u << 1,   // 임시/캐시 (Temp, Cache, $Recycle.Bin, *.tmp *.log …)
  kCatDevCache = 1u << 2,    // 개발 캐시 (node_modules, .npm, .gradle, .cargo, pip …)
  kCatAppData = 1u << 3,     // AppData 하위 전체
  kCatSystem = 1u << 4,      // Windows 시스템 영역
  kCatMedia = 1u << 5,       // 사진/영상/음악
  kCatArchive = 1u << 6,     // 압축 파일
  kCatDiskImage = 1u << 7,   // ISO/VHD/WIM 등 디스크 이미지
  kCatDocument = 1u << 8,    // 문서
  kCatDevBuild = 1u << 9,    // 빌드 산출물 (.obj .pdb .o .class …)
  kCatOrphanAppData = 1u << 10,  // 설치 목록에 없는 AppData 잔여 폴더 (C# AppDataMapper가 태깅)
};

// 렌더링 정렬 모드
enum SortMode : uint32_t {
  kSortSizeDesc = 0,
  kSortNameAsc = 1,
  kSortAllocDesc = 2,
  kSortMtimeDesc = 3,
};

// 검색 플래그
enum SearchFlags : uint32_t {
  kSearchIncludeFiles = 1u << 0,
  kSearchIncludeDirs = 1u << 1,
  kSearchMatchPath = 1u << 2,      // 부분 문자열을 이름이 아니라 전체 경로(조상 이름 포함)와 비교
  kSearchIncludeScopeRoot = 1u << 3,
  kSearchIncludePath = 1u << 4,    // 결과 항목에 "path" 필드 포함 (C ABI 쪽에서 사용)
};

// ---------------------------------------------------------------------------
// 연속 배열 노드 — 72 bytes (x64)
// ---------------------------------------------------------------------------
struct FlatNode {
  uint64_t logicalSize;    // 파일: 논리 크기, 폴더: Finalize 후 하위 합계
  uint64_t allocSize;      // 디스크 할당 크기 (폴더는 Finalize 후 합계)
  uint64_t lastWriteTime;  // 100ns 틱 (1601-01-01 UTC 기준, Windows FILETIME). 0 = 미상
  uint32_t parent;         // kInvalidNode = 루트
  uint32_t firstChild;     // kInvalidNode = 없음
  uint32_t lastChild;      // 빌드 중 O(1) append용
  uint32_t nextSibling;
  uint32_t prevSibling;
  uint32_t nameOffset;     // pool_ 내 바이트 오프셋
  uint32_t nameLen;        // UTF-8 바이트 길이
  uint32_t extId;          // 확장자 ID (0 = 없음)
  uint32_t category;       // NodeCategory 비트 마스크
  uint32_t childCount;     // 직계 자식 수
  uint32_t fileCount;      // Finalize 후: 하위 파일 수 (재귀)
  uint16_t depth;          // 루트 0
  uint16_t flags;          // NodeFlags
};

struct ExtStat {
  uint32_t extId = 0;
  uint64_t logical = 0;
  uint64_t alloc = 0;
  uint64_t count = 0;
};

struct SearchQuery {
  std::string substring;       // UTF-8 부분 문자열 (비우면 무조건 일치)
  std::string extension;       // "exe" / ".exe" / 비움
  uint32_t categoryMask = 0;   // 0 = 전체 허용. 아니면 (node.category & mask) != 0
  uint64_t minSize = 0;        // logicalSize 하한
  uint64_t maxSize = 0;        // 0 = 상한 없음
  uint64_t maxMtimeMs = 0;     // 0 = 제한 없음. 아니면 이 시각(ms) 이전에 수정된 항목만 (mtime 미상=0 은 제외)
  NodeIdx scope = kInvalidNode;  // kInvalidNode = 전체 트리(루트부터)
  uint32_t flags = kSearchIncludeFiles | kSearchIncludeDirs;
  uint32_t sortMode = kSortSizeDesc;
  uint32_t offset = 0;
  uint32_t maxResults = 500;   // 0 = 제한 없음
};

struct SearchResult {
  uint64_t totalMatched = 0;
  std::vector<NodeIdx> hits;   // 페이징·정렬이 적용된 결과
};

struct TopSlice {
  std::vector<NodeIdx> top;    // logicalSize 내림차순 상위 N
  uint64_t restLogical = 0;    // 나머지 항목의 논리 크기 합
  uint64_t restAlloc = 0;
  uint32_t restCount = 0;
};

// 연령대 분포 한 구간 (마지막 구간은 상한 없음)
struct AgeBucket {
  uint32_t maxDays = 0;   // 이 일수 미만이 이 구간에 들어간다 (0 = 상한 없음)
  uint64_t count = 0;
  uint64_t logical = 0;
  uint64_t alloc = 0;
};

// ---------------------------------------------------------------------------
// FlatTree
// ---------------------------------------------------------------------------
class FlatTree {
 public:
  FlatTree();

  // 트리를 비우고 루트 노드(볼륨 이름, 예: "C:")를 만든다. 영문/UTF-8.
  void Reset(std::string_view rootName);
  bool Empty() const { return nodes_.empty(); }

  // 노드 추가. parent는 이미 존재해야 하며 Finalize 전에만 호출한다.
  // flags: kFlagDirectory 등. 폴더 크기는 항상 0으로 두고 Finalize에서 합산한다.
  NodeIdx AddNode(NodeIdx parent, std::string_view utf8Name, uint64_t logicalSize,
                  uint64_t allocSize, uint64_t lastWriteTime, uint16_t flags);

  // 하위 크기/파일 수 롤업 + 확장자 통계 계산. 두 번 호출해도 결과가 같다.
  void Finalize();

  size_t NodeCount() const { return nodes_.size(); }
  bool Finalized() const { return finalized_; }
  const FlatNode& Node(NodeIdx i) const { return nodes_[i]; }
  std::string_view Name(NodeIdx i) const {
    const FlatNode& n = nodes_[i];
    return std::string_view(pool_.data() + n.nameOffset, n.nameLen);
  }
  // "C:\Users\me\Documents" 형태의 전체 경로
  std::string Path(NodeIdx i) const;

  // ---- 확장자 ----
  static uint32_t ClassifyExtension(std::string_view ext);  // "." 유무/대소문자 무관 → 카테고리 비트
  uint32_t ExtensionId(std::string_view ext) const;         // 없으면 0
  std::string_view ExtensionName(uint32_t extId) const;
  const std::vector<ExtStat>& ExtensionStats() const { return extStats_; }

  // ---- 자식 목록 ----
  std::vector<NodeIdx> ChildrenSorted(NodeIdx parent, uint32_t sortMode) const;
  TopSlice TopChildren(NodeIdx parent, uint32_t maxCount) const;

  // ---- 검색 ----
  void Search(const SearchQuery& q, SearchResult& out) const;

  // ---- 연령대 분포 (파일 수정 시각 기준, scope 서브트리의 파일만) ----
  // boundsDays: 오름차순 경계 일수 (예: 30, 90, 180, 365, 730, 1825). 마지막 버킷은 무제한.
  // 반환 벡터 크기 = boundCount + 1.
  std::vector<AgeBucket> AgeHistogram(NodeIdx scope, uint64_t nowMs, const uint32_t* boundsDays,
                                      size_t boundCount) const;

  // ---- 경로/태그 ----
  NodeIdx FindChildByName(NodeIdx parent, std::string_view name) const;  // ASCII 대소문자 무시
  NodeIdx ResolvePath(std::string_view path) const;  // "C:\Users\..." 또는 "C:/Users/..."
  void TagSubtree(NodeIdx node, uint32_t categoryMask);
  size_t TagCount() const { return tagCount_; }
  // 노드 플래그 비트 추가 (예: 읽기 실패 표시). Finalize 전후 모두 허용.
  void AddNodeFlags(NodeIdx node, uint16_t addFlags);

  // 마지막 분류 결과 (테스트용)
  static uint32_t ClassifyChild(uint32_t parentCategory, std::string_view name, bool isDir,
                                uint32_t depth);
  // FILETIME(100ns, 1601) ↔ unix ms 변환 (mtime 미상/범위 밖은 0)
  static uint64_t FiletimeToUnixMs(uint64_t filetime);
  static uint64_t UnixMsToFiletime(uint64_t unixMs);

 private:
  uint32_t FindOrAddExtension(std::string_view extLower);
  uint32_t ParseNameExtension(std::string_view name, std::string& extLowerOut) const;
  void SortNodes(std::vector<NodeIdx>& v, uint32_t sortMode) const;
  bool LessNodes(NodeIdx a, NodeIdx b, uint32_t sortMode) const;

  std::vector<FlatNode> nodes_;
  std::string pool_;
  std::vector<std::string> extNames_;                 // extId → 소문자 확장자 (0은 "")
  std::unordered_map<std::string, uint32_t> extIndex_;
  std::vector<ExtStat> extStats_;
  bool finalized_ = false;
  size_t tagCount_ = 0;
};

}  // namespace ds
