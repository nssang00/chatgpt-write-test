// test_flat_tree.cpp — DiskScope flat_tree 단위 테스트 (Linux/Windows 공용, 외부 의존 없음)
//
// 빌드 예 (Linux):
//   g++ -std=c++20 -Iinclude -Isrc src/flat_tree.cpp tests/test_flat_tree.cpp -o test_flat_tree
//   ./test_flat_tree
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "flat_tree.hpp"

using namespace ds;

static int g_pass = 0;
static int g_fail = 0;

#define CHECK(cond)                                                          \
  do {                                                                       \
    if (cond) {                                                              \
      ++g_pass;                                                              \
    } else {                                                                 \
      ++g_fail;                                                              \
      std::printf("  [FAIL] %s:%d  %s\n", __FILE__, __LINE__, #cond);        \
    }                                                                        \
  } while (0)

#define CHECK_EQ_U64(actual, expected)                                       \
  do {                                                                       \
    const uint64_t a_ = static_cast<uint64_t>(actual);                       \
    const uint64_t e_ = static_cast<uint64_t>(expected);                     \
    if (a_ == e_) {                                                          \
      ++g_pass;                                                              \
    } else {                                                                 \
      ++g_fail;                                                              \
      std::printf("  [FAIL] %s:%d  %s == %s  (actual=%llu, expected=%llu)\n",\
                  __FILE__, __LINE__, #actual, #expected,                    \
                  (unsigned long long)a_, (unsigned long long)e_);           \
    }                                                                        \
  } while (0)

#define CHECK_EQ_STR(actual, expected)                                       \
  do {                                                                       \
    const std::string a_ = std::string(actual);                              \
    const std::string e_ = std::string(expected);                            \
    if (a_ == e_) {                                                          \
      ++g_pass;                                                              \
    } else {                                                                 \
      ++g_fail;                                                              \
      std::printf("  [FAIL] %s:%d  %s == %s  (actual=\"%s\", expected=\"%s\")\n", \
                  __FILE__, __LINE__, #actual, #expected, a_.c_str(), e_.c_str()); \
    }                                                                        \
  } while (0)

static const uint64_t MB = 1024ull * 1024ull;

// 공통 테스트 트리 ------------------------------------------------------------
// C:
// ├─ Windows                        (system)
// │   ├─ System32
// │   │   ├─ ntoskrnl.exe   12 MB
// │   │   └─ shell32.dll     8 MB
// │   ├─ WinSxS
// │   │   └─ big.dat        300 MB
// │   └─ Temp                       (temp)
// │       └─ setup.tmp        40 MB
// ├─ Users
// │   └─ me
// │       ├─ Documents
// │       │   ├─ 문서.docx     2 MB
// │       │   └─ 사진.jpg       5 MB
// │       ├─ Downloads
// │       │   ├─ setup.exe    600 MB
// │       │   └─ movie.iso    800 MB
// │       └─ AppData                (appdata)
// │           ├─ Local
// │           │   ├─ Temp           (temp)
// │           │   │   └─ a.tmp   100 MB
// │           │   ├─ node_modules   (dev cache + temp)
// │           │   │   ├─ x.js       10 MB
// │           │   │   └─ pkg
// │           │   │       └─ y.js   20 MB
// │           │   ├─ npm-cache
// │           │   │   └─ cache.zip 150 MB
// │           │   └─ OrphanApp      (뒤에서 orphan 태그)
// │           │       └─ data.bin  70 MB
// │           └─ Roaming
// │               └─ Discord
// │                   └─ Cache
// │                       └─ c.dat  30 MB
// ├─ $Recycle.Bin                   (temp)
// │   └─ deleted.mp4         250 MB
// ├─ README.md                      1 MB
// └─ Makefile                       1 MB  (확장자 없음)

struct Fixture {
  FlatTree tree;
  NodeIdx nWindows = kInvalidNode, nSystem32 = kInvalidNode, nWinSxS = kInvalidNode,
          nWinTemp = kInvalidNode, nUsers = kInvalidNode, nMe = kInvalidNode,
          nDocs = kInvalidNode, nDownloads = kInvalidNode, nAppData = kInvalidNode,
          nLocal = kInvalidNode, nLocalTemp = kInvalidNode, nNodeModules = kInvalidNode,
          nPkg = kInvalidNode, nNpmCache = kInvalidNode, nOrphan = kInvalidNode,
          nRoaming = kInvalidNode, nDiscord = kInvalidNode, nRecycle = kInvalidNode;
  NodeIdx fNtos = kInvalidNode, fShell = kInvalidNode, fBigDat = kInvalidNode,
          fSetupTmp = kInvalidNode, fDocx = kInvalidNode, fJpg = kInvalidNode,
          fSetupExe = kInvalidNode, fIso = kInvalidNode, fAtmp = kInvalidNode,
          fXjs = kInvalidNode, fYjs = kInvalidNode, fCacheZip = kInvalidNode,
          fOrphanBin = kInvalidNode, fCdat = kInvalidNode, fDeletedMp4 = kInvalidNode,
          fReadme = kInvalidNode, fMakefile = kInvalidNode;

  Fixture() {
    FlatTree& t = tree;
    const uint16_t D = kFlagDirectory;
    t.Reset("C:");

    nWindows = t.AddNode(0, "Windows", 0, 0, 0, D);
    nSystem32 = t.AddNode(nWindows, "System32", 0, 0, 0, D);
    fNtos = t.AddNode(nSystem32, "ntoskrnl.exe", 12 * MB, 12 * MB, 1000, 0);
    fShell = t.AddNode(nSystem32, "shell32.dll", 8 * MB, 8 * MB, 1000, 0);
    nWinSxS = t.AddNode(nWindows, "WinSxS", 0, 0, 0, D);
    fBigDat = t.AddNode(nWinSxS, "big.dat", 300 * MB, 301 * MB, 1000, 0);
    nWinTemp = t.AddNode(nWindows, "Temp", 0, 0, 0, D);
    fSetupTmp = t.AddNode(nWinTemp, "setup.tmp", 40 * MB, 40 * MB, 1000, 0);

    nUsers = t.AddNode(0, "Users", 0, 0, 0, D);
    nMe = t.AddNode(nUsers, "me", 0, 0, 0, D);
    nDocs = t.AddNode(nMe, "Documents", 0, 0, 0, D);
    fDocx = t.AddNode(nDocs, "문서.docx", 2 * MB, 2 * MB, 1000, 0);
    fJpg = t.AddNode(nDocs, "사진.jpg", 5 * MB, 5 * MB, 1000, 0);
    nDownloads = t.AddNode(nMe, "Downloads", 0, 0, 0, D);
    fSetupExe = t.AddNode(nDownloads, "setup.exe", 600 * MB, 600 * MB, 1000, 0);
    fIso = t.AddNode(nDownloads, "movie.iso", 800 * MB, 800 * MB, 1000, 0);

    nAppData = t.AddNode(nMe, "AppData", 0, 0, 0, D);
    nLocal = t.AddNode(nAppData, "Local", 0, 0, 0, D);
    nLocalTemp = t.AddNode(nLocal, "Temp", 0, 0, 0, D);
    fAtmp = t.AddNode(nLocalTemp, "a.tmp", 100 * MB, 100 * MB, 1000, 0);
    nNodeModules = t.AddNode(nLocal, "node_modules", 0, 0, 0, D);
    fXjs = t.AddNode(nNodeModules, "x.js", 10 * MB, 10 * MB, 1000, 0);
    nPkg = t.AddNode(nNodeModules, "pkg", 0, 0, 0, D);
    fYjs = t.AddNode(nPkg, "y.js", 20 * MB, 20 * MB, 1000, 0);
    nNpmCache = t.AddNode(nLocal, "npm-cache", 0, 0, 0, D);
    fCacheZip = t.AddNode(nNpmCache, "cache.zip", 150 * MB, 150 * MB, 1000, 0);
    nOrphan = t.AddNode(nLocal, "OrphanApp", 0, 0, 0, D);
    fOrphanBin = t.AddNode(nOrphan, "data.bin", 70 * MB, 70 * MB, 1000, 0);
    nRoaming = t.AddNode(nAppData, "Roaming", 0, 0, 0, D);
    nDiscord = t.AddNode(nRoaming, "Discord", 0, 0, 0, D);
    NodeIdx nCache = t.AddNode(nDiscord, "Cache", 0, 0, 0, D);
    fCdat = t.AddNode(nCache, "c.dat", 30 * MB, 30 * MB, 1000, 0);

    nRecycle = t.AddNode(0, "$Recycle.Bin", 0, 0, 0, D);
    fDeletedMp4 = t.AddNode(nRecycle, "deleted.mp4", 250 * MB, 250 * MB, 1000, 0);

    fReadme = t.AddNode(0, "README.md", 1 * MB, 1 * MB, 1000, 0);
    fMakefile = t.AddNode(0, "Makefile", 1 * MB, 1 * MB, 1000, 0);

    t.Finalize();
  }
};

static uint64_t ExpectedTotal() {
  return (12 + 8 + 300 + 40) * MB            // Windows
         + (2 + 5 + 600 + 800) * MB          // Users (except AppData)
         + (100 + 10 + 20 + 150 + 70 + 30) * MB  // AppData
         + 250 * MB + 1 * MB + 1 * MB;       // Recycle + root files
}

static void TestRollup() {
  std::printf("[TestRollup]\n");
  Fixture fx;
  const FlatTree& t = fx.tree;
  CHECK(t.Finalized());
  CHECK_EQ_U64(t.NodeCount(), 37);
  CHECK_EQ_U64(t.Node(0).logicalSize, ExpectedTotal());
  CHECK_EQ_U64(t.Node(fx.nWindows).logicalSize, 360 * MB);
  CHECK_EQ_U64(t.Node(fx.nSystem32).logicalSize, 20 * MB);
  CHECK_EQ_U64(t.Node(fx.nUsers).logicalSize, (7 + 1400 + 380) * MB);
  CHECK_EQ_U64(t.Node(fx.nLocal).logicalSize, 350 * MB);
  CHECK_EQ_U64(t.Node(fx.nAppData).logicalSize, 380 * MB);
  CHECK_EQ_U64(t.Node(fx.nNodeModules).logicalSize, 30 * MB);
  CHECK_EQ_U64(t.Node(fx.fBigDat).allocSize, 301 * MB);
  CHECK_EQ_U64(t.Node(fx.nWinSxS).allocSize, 301 * MB);
  // 파일 수: root = 전체 파일 수
  CHECK_EQ_U64(t.Node(0).fileCount, 17);
  CHECK_EQ_U64(t.Node(fx.nNodeModules).fileCount, 2);
  CHECK_EQ_U64(t.Node(fx.fBigDat).fileCount, 0);
  // 자식 수
  CHECK_EQ_U64(t.Node(0).childCount, 5);
  CHECK_EQ_U64(t.Node(fx.nWindows).childCount, 3);
  // Finalize 멱등성
  FlatTree& mut = fx.tree;
  mut.Finalize();
  CHECK_EQ_U64(mut.Node(0).logicalSize, ExpectedTotal());
  CHECK_EQ_U64(mut.Node(0).fileCount, 17);
  // Finalize 후 AddNode 금지
  CHECK(mut.AddNode(0, "late.txt", 1, 1, 0, 0) == kInvalidNode);
}

static void TestPathsAndLookup() {
  std::printf("[TestPathsAndLookup]\n");
  Fixture fx;
  const FlatTree& t = fx.tree;
  CHECK_EQ_STR(t.Path(0), "C:");
  CHECK_EQ_STR(t.Path(fx.fBigDat), "C:\\Windows\\WinSxS\\big.dat");
  CHECK_EQ_STR(t.Path(fx.fCdat), "C:\\Users\\me\\AppData\\Roaming\\Discord\\Cache\\c.dat");
  CHECK_EQ_STR(t.Path(fx.fDocx), "C:\\Users\\me\\Documents\\문서.docx");

  CHECK(t.ResolvePath("C:\\Windows\\WinSxS") == fx.nWinSxS);
  CHECK(t.ResolvePath("c:/users/ME/downloads") == fx.nDownloads);
  CHECK(t.ResolvePath("C:\\Users\\me\\AppData\\Local\\OrphanApp\\data.bin") == fx.fOrphanBin);
  CHECK(t.ResolvePath("D:\\Windows") == kInvalidNode);
  CHECK(t.ResolvePath("C:\\Windows\\Nope") == kInvalidNode);
  CHECK(t.ResolvePath("\\\\?\\C:\\README.md") == fx.fReadme);
  CHECK(t.ResolvePath("C:") == 0);

  CHECK(t.FindChildByName(0, "readme.MD") == fx.fReadme);
  CHECK(t.FindChildByName(fx.nLocal, "NODE_MODULES") == fx.nNodeModules);
  CHECK(t.FindChildByName(fx.nLocal, "missing") == kInvalidNode);
}

static void TestCategories() {
  std::printf("[TestCategories]\n");
  Fixture fx;
  const FlatTree& t = fx.tree;
  // system 상속
  CHECK(t.Node(fx.nWindows).category & kCatSystem);
  CHECK(t.Node(fx.nSystem32).category & kCatSystem);
  CHECK(t.Node(fx.fBigDat).category & kCatSystem);
  // 시스템 폴더의 .exe 는 설치파일이 아니다
  CHECK((t.Node(fx.fNtos).category & kCatInstaller) == 0);
  CHECK((t.Node(fx.fShell).category & kCatSystem) != 0);
  // 일반 .exe → 설치파일
  CHECK(t.Node(fx.fSetupExe).category & kCatInstaller);
  CHECK((t.Node(fx.fSetupExe).category & kCatSystem) == 0);
  // iso
  CHECK(t.Node(fx.fIso).category & kCatDiskImage);
  // Temp 상속
  CHECK(t.Node(fx.nWinTemp).category & kCatTempCache);
  CHECK(t.Node(fx.fSetupTmp).category & kCatTempCache);
  CHECK(t.Node(fx.fAtmp).category & kCatTempCache);
  // dev cache
  CHECK(t.Node(fx.nNodeModules).category & kCatDevCache);
  CHECK(t.Node(fx.nNodeModules).category & kCatTempCache);
  CHECK(t.Node(fx.fYjs).category & kCatDevCache);
  // AppData 상속
  CHECK(t.Node(fx.nAppData).category & kCatAppData);
  CHECK(t.Node(fx.fCdat).category & kCatAppData);
  // 일반 캐시 폴더는 dev 가 아니다
  CHECK((t.Node(fx.nNpmCache).category & kCatDevCache) == 0);
  CHECK((t.Node(fx.fCacheZip).category & kCatTempCache) == 0);
  // 미디어 / 문서 / 압축 / 활자
  CHECK(t.Node(fx.fJpg).category & kCatMedia);
  CHECK(t.Node(fx.fDocx).category & kCatDocument);
  CHECK(t.Node(fx.fCacheZip).category & kCatArchive);
  CHECK(t.Node(fx.fMakefile).extId == 0);
  CHECK_EQ_STR(t.ExtensionName(t.Node(fx.fJpg).extId), "jpg");
  CHECK_EQ_STR(t.ExtensionName(t.Node(fx.fNtos).extId), "exe");
  // Recycle.Bin
  CHECK(t.Node(fx.nRecycle).category & kCatTempCache);
  CHECK(t.Node(fx.fDeletedMp4).category & kCatTempCache);
  CHECK(t.Node(fx.fDeletedMp4).category & kCatMedia);
  // ClassifyExtension 정적 함수
  CHECK((FlatTree::ClassifyExtension(".PNG") & kCatMedia) != 0);
  CHECK((FlatTree::ClassifyExtension("msi") & kCatInstaller) != 0);
  CHECK(FlatTree::ClassifyExtension("unknown-ext") == 0);
}

static void TestHardlinkAndInvalid() {
  std::printf("[TestHardlinkAndInvalid]\n");
  FlatTree t;
  t.Reset("D:");
  NodeIdx a = t.AddNode(0, "DirA", 0, 0, 0, kFlagDirectory);
  NodeIdx b = t.AddNode(0, "DirB", 0, 0, 0, kFlagDirectory);
  NodeIdx f1 = t.AddNode(a, "shared.bin", 100 * MB, 100 * MB, 0, 0);
  NodeIdx f2 = t.AddNode(b, "shared.bin", 100 * MB, 100 * MB, 0, kFlagHardlinkDuplicate);
  t.AddNode(b, "own.bin", 10 * MB, 10 * MB, 0, 0);
  t.Finalize();
  CHECK_EQ_U64(t.Node(f1).logicalSize, 100 * MB);   // 원본 표시 크기 유지
  CHECK_EQ_U64(t.Node(f2).logicalSize, 100 * MB);   // 중복 노드도 자기 크기는 표시
  CHECK_EQ_U64(t.Node(a).logicalSize, 100 * MB);
  CHECK_EQ_U64(t.Node(b).logicalSize, 10 * MB);     // 중복은 합산 제외
  CHECK_EQ_U64(t.Node(0).logicalSize, 110 * MB);
  CHECK_EQ_U64(t.Node(0).fileCount, 3);              // 파일 존재 수는 3개로 센다
  // 확장자 통계에서도 중복 제외
  const uint32_t extId = t.ExtensionId("bin");
  CHECK(extId != 0);
  CHECK_EQ_U64(t.ExtensionStats()[extId].logical, 110 * MB);
  CHECK_EQ_U64(t.ExtensionStats()[extId].count, 2);
  // 잘못된 부모는 거부
  CHECK(t.AddNode(999, "x.txt", 1, 1, 0, 0) == kInvalidNode);  // Finalize 이후라도 kInvalidNode
  // Finalize 전에도 잘못된 부모는 kInvalidNode
  FlatTree t2;
  t2.Reset("E:");
  CHECK(t2.AddNode(5, "x.txt", 1, 1, 0, 0) == kInvalidNode);
  CHECK(t2.AddNode(0, "", 1, 1, 0, 0) == kInvalidNode);
}

static void TestSearch() {
  std::printf("[TestSearch]\n");
  Fixture fx;
  const FlatTree& t = fx.tree;

  // 1) 이름 부분 문자열, 대소문자 무시, 파일만
  SearchQuery q;
  q.substring = "readme";
  q.flags = kSearchIncludeFiles;
  SearchResult r;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 1);
  CHECK(!r.hits.empty() && r.hits[0] == fx.fReadme);

  // 2) 한글 부분 문자열
  q = SearchQuery{};
  q.substring = "사진";
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 1);
  CHECK(!r.hits.empty() && r.hits[0] == fx.fJpg);

  // 3) 경로 매치: "recipes" 아님, "documents" 아래 모든 항목(폴더 포함)
  q = SearchQuery{};
  q.substring = "documents";
  q.flags = kSearchMatchPath | kSearchIncludeFiles | kSearchIncludeDirs;
  t.Search(q, r);
  // Documents(dir) + 문서.docx + 사진.jpg
  CHECK_EQ_U64(r.totalMatched, 3);
  CHECK(r.hits.size() == 3 && r.hits[0] == fx.nDocs);  // 크기 내림차순: dir(7MB) > jpg(5MB) > docx(2MB)

  // 4) 경로 매치 + scope 제한: Downloads 안에서 "documents" → 0건
  q.scope = fx.nDownloads;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 0);

  // 5) 확장자 필터 (대문자/점 허용)
  q = SearchQuery{};
  q.extension = ".JPG";
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 1);
  CHECK(!r.hits.empty() && r.hits[0] == fx.fJpg);

  // 6) 존재하지 않는 확장자 → 0건
  q.extension = "xyz123";
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 0);

  // 7) 최소 크기 1GB (파일만, scope=Downloads): setup.exe(600MB) 제외, movie.iso(800MB) 도 1GB 미만 → 0
  q = SearchQuery{};
  q.minSize = 1000 * MB;
  q.flags = kSearchIncludeFiles;
  q.scope = fx.nDownloads;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 0);

  // 전체 트리, minSize 250MB, 파일만 → big.dat 300, setup.exe 600, movie.iso 800, deleted.mp4 250
  q.scope = kInvalidNode;
  q.minSize = 250 * MB;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 4);
  CHECK(r.hits.size() == 4 && r.hits[0] == fx.fIso && r.hits[1] == fx.fSetupExe &&
        r.hits[2] == fx.fBigDat && r.hits[3] == fx.fDeletedMp4);

  // 8) maxSize 상한
  q.maxSize = 400 * MB;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 2);  // big.dat 300, deleted.mp4 250

  // 9) 카테고리: 개발 캐시
  q = SearchQuery{};
  q.categoryMask = kCatDevCache;
  q.flags = kSearchIncludeFiles;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 2);  // x.js, y.js
  q.flags = kSearchIncludeFiles | kSearchIncludeDirs;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 4);  // node_modules, pkg(dir, 상속) + x.js + y.js

  // 10) 카테고리: 임시/캐시 (파일만)
  q = SearchQuery{};
  q.categoryMask = kCatTempCache;
  q.flags = kSearchIncludeFiles;
  t.Search(q, r);
  // setup.tmp, a.tmp, x.js, y.js, c.dat(Discord\Cache 하위), deleted.mp4 = 6
  CHECK_EQ_U64(r.totalMatched, 6);

  // 11) 카테고리: 설치파일
  q = SearchQuery{};
  q.categoryMask = kCatInstaller;
  q.flags = kSearchIncludeFiles;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 1);
  CHECK(!r.hits.empty() && r.hits[0] == fx.fSetupExe);

  // 12) 페이징: 전체 파일 개수 = 17, offset 5, maxResults 4
  q = SearchQuery{};
  q.flags = kSearchIncludeFiles;
  q.sortMode = kSortNameAsc;
  q.maxResults = 4;
  q.offset = 5;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 17);
  CHECK_EQ_U64(r.hits.size(), 4);
  // 이름 오름차순(ASCII 대소문자 무시) 정렬 후 6~9번째: deleted.mp4, Makefile, movie.iso, ntoskrnl.exe
  CHECK(r.hits.size() == 4 && std::string(t.Name(r.hits[0])) == "deleted.mp4" &&
        std::string(t.Name(r.hits[1])) == "Makefile" &&
        std::string(t.Name(r.hits[2])) == "movie.iso" &&
        std::string(t.Name(r.hits[3])) == "ntoskrnl.exe");

  // 13) 직계 자식 이름 오름차순: "$Recycle.Bin", "Makefile", "README.md", "Users", "Windows"
  const std::vector<NodeIdx> rootKids = t.ChildrenSorted(0, kSortNameAsc);
  CHECK(rootKids.size() == 5 && rootKids[0] == fx.nRecycle && rootKids[1] == fx.fMakefile &&
        rootKids[2] == fx.fReadme && rootKids[3] == fx.nUsers && rootKids[4] == fx.nWindows);

  // 13b) includeScopeRoot: scope=root 를 결과에 포함하면 전체 37개 노드가 후보
  q = SearchQuery{};
  q.scope = 0;
  q.flags = kSearchIncludeFiles | kSearchIncludeDirs | kSearchIncludeScopeRoot;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 37);
  CHECK(!r.hits.empty() && r.hits[0] == 0);

  // 14) scope 루트 제외 기본 동작 (includeScopeRoot 없이 scope=Local)
  q = SearchQuery{};
  q.scope = fx.nLocal;
  q.flags = kSearchIncludeFiles | kSearchIncludeDirs;
  t.Search(q, r);
  // Local 아래 재귀: Temp, a.tmp, node_modules, x.js, pkg, y.js, npm-cache, cache.zip, OrphanApp, data.bin = 10
  CHECK_EQ_U64(r.totalMatched, 10);
}

static void TestTopChildrenAndStats() {
  std::printf("[TestTopChildrenAndStats]\n");
  Fixture fx;
  const FlatTree& t = fx.tree;

  TopSlice s = t.TopChildren(0, 3);
  CHECK_EQ_U64(s.top.size(), 3);
  CHECK_EQ_U64(s.top[0], fx.nUsers);
  CHECK_EQ_U64(s.top[1], fx.nWindows);
  CHECK_EQ_U64(s.top[2], fx.nRecycle);
  CHECK_EQ_U64(s.restCount, 2);
  CHECK_EQ_U64(s.restLogical, 2 * MB);
  CHECK_EQ_U64(t.Node(s.top[0]).logicalSize + t.Node(s.top[1]).logicalSize +
                   t.Node(s.top[2]).logicalSize + s.restLogical,
               t.Node(0).logicalSize);

  // 자식이 maxCount 이하이면 rest 없음
  TopSlice s2 = t.TopChildren(fx.nWindows, 10);
  CHECK_EQ_U64(s2.top.size(), 3);
  CHECK_EQ_U64(s2.restCount, 0);
  CHECK_EQ_U64(s2.top[0], fx.nWinSxS);

  // ChildrenSorted: 이름순
  std::vector<NodeIdx> kids = t.ChildrenSorted(fx.nLocal, kSortNameAsc);
  CHECK_EQ_U64(kids.size(), 4);
  // "node_modules", "npm-cache", "OrphanApp", "Temp"
  CHECK_EQ_STR(t.Name(kids[0]), "node_modules");
  CHECK_EQ_STR(t.Name(kids[1]), "npm-cache");
  CHECK_EQ_STR(t.Name(kids[2]), "OrphanApp");
  CHECK_EQ_STR(t.Name(kids[3]), "Temp");

  // 확장자 통계: jpg 5MB, mp4 250MB, docx 2MB ...
  const uint32_t idMp4 = t.ExtensionId("mp4");
  CHECK(idMp4 != 0);
  CHECK_EQ_U64(t.ExtensionStats()[idMp4].logical, 250 * MB);
  CHECK_EQ_U64(t.ExtensionStats()[idMp4].count, 1);
  const uint32_t idExe = t.ExtensionId("exe");
  CHECK_EQ_U64(t.ExtensionStats()[idExe].logical, 612 * MB);
  CHECK_EQ_U64(t.ExtensionStats()[idExe].count, 2);
  // 확장자별 합계의 총합 = 루트 총합 - 확장자 없는 파일(Makefile)
  uint64_t sumExt = 0;
  for (size_t i = 1; i < t.ExtensionStats().size(); ++i) sumExt += t.ExtensionStats()[i].logical;
  CHECK_EQ_U64(sumExt + 1 * MB, t.Node(0).logicalSize);
  // 확장자 ID 대소문자/점
  CHECK(t.ExtensionId(".PNG") == 0);   // PNG 파일 없음 → id 없음
  CHECK(t.ExtensionId("JPG") == t.ExtensionId("jpg"));
}

static void TestOrphanTagging() {
  std::printf("[TestOrphanTagging]\n");
  Fixture fx;
  FlatTree& t = fx.tree;
  const NodeIdx base = t.ResolvePath("C:\\Users\\me\\AppData\\Local");
  CHECK(base == fx.nLocal);
  const NodeIdx target = t.FindChildByName(base, "orphanapp");
  CHECK(target == fx.nOrphan);
  t.TagSubtree(target, kCatOrphanAppData);
  CHECK(t.Node(fx.nOrphan).category & kCatOrphanAppData);
  CHECK(t.Node(fx.fOrphanBin).category & kCatOrphanAppData);
  CHECK((t.Node(fx.nLocalTemp).category & kCatOrphanAppData) == 0);

  SearchQuery q;
  q.categoryMask = kCatOrphanAppData;
  q.flags = kSearchIncludeFiles | kSearchIncludeDirs;
  SearchResult r;
  t.Search(q, r);
  // OrphanApp(dir 70MB) + data.bin(70MB)
  CHECK_EQ_U64(r.totalMatched, 2);
  CHECK(r.hits.size() == 2);

  // 태그 재적용은 새 노드만 센다
  const size_t before = t.TagCount();
  t.TagSubtree(target, kCatOrphanAppData);
  CHECK(t.TagCount() == before);
  // 반환: 없음
  CHECK(t.ResolvePath("C:\\Users\\me\\AppData\\Local\\OrphanApp") == fx.nOrphan);
}

static void TestLargeTreeRollup() {
  std::printf("[TestLargeTreeRollup]\n");
  FlatTree t;
  t.Reset("C:");
  // 20개 폴더 × 5000 파일 = 100,000 노드
  const int kDirs = 20, kFiles = 5000;
  for (int d = 0; d < kDirs; ++d) {
    NodeIdx dir = t.AddNode(0, "dir_" + std::to_string(d), 0, 0, 0, kFlagDirectory);
    for (int f = 0; f < kFiles; ++f) {
      t.AddNode(dir, "file_" + std::to_string(f) + (f % 2 ? ".bin" : ".txt"), 1000 + f, 4096,
                0, 0);
    }
  }
  t.Finalize();
  CHECK_EQ_U64(t.NodeCount(), 1 + kDirs + kDirs * kFiles);
  uint64_t expected = 0;
  for (int f = 0; f < kFiles; ++f) expected += 1000 + f;
  CHECK_EQ_U64(t.Node(1).logicalSize, expected);
  CHECK_EQ_U64(t.Node(0).logicalSize, expected * kDirs);
  CHECK_EQ_U64(t.Node(0).fileCount, kDirs * kFiles);

  SearchQuery q;
  q.substring = "file_4999";
  q.flags = kSearchIncludeFiles;
  q.maxResults = 100000;
  SearchResult r;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, kDirs);
  CHECK(r.hits.size() == static_cast<size_t>(kDirs));
}


static void TestAllocCloudFlagsAndAddFlags() {
  std::printf("[TestAllocCloudFlags]\n");
  FlatTree t;
  t.Reset("C:");
  const uint64_t now = 1767225600000ull;  // 2026-01-01
  const uint64_t day = 86400000ull;
  const uint64_t ftNow = FlatTree::UnixMsToFiletime(now);
  NodeIdx dir = t.AddNode(0, "OneDrive", 0, 0, ftNow, kFlagDirectory);
  NodeIdx cloud = t.AddNode(dir, "cloud.psd", 800 * MB, 0, ftNow - 10 * day * 10000ull, kFlagCloudRecall);
  NodeIdx off = t.AddNode(dir, "offline.bin", 100 * MB, 100 * MB, ftNow, kFlagOffline);
  NodeIdx sparse = t.AddNode(0, "sparse.vhdx", 1000 * MB, 8 * MB, ftNow, kFlagSparse);
  t.Finalize();
  CHECK((t.Node(cloud).flags & kFlagCloudRecall) != 0);
  CHECK((t.Node(off).flags & kFlagOffline) != 0);
  CHECK((t.Node(sparse).flags & kFlagSparse) != 0);
  // 논리 vs 할당: 클라우드 스텁(alloc 0) + 스파스(alloc 8MB)
  CHECK_EQ_U64(t.Node(dir).logicalSize, 900 * MB);
  CHECK_EQ_U64(t.Node(dir).allocSize, 100 * MB);
  CHECK_EQ_U64(t.Node(0).logicalSize, 1900 * MB);
  CHECK_EQ_U64(t.Node(0).allocSize, 108 * MB);
  CHECK_EQ_U64(FlatTree::FiletimeToUnixMs(t.Node(cloud).lastWriteTime), now - 10 * day);
  CHECK_EQ_U64(FlatTree::FiletimeToUnixMs(0), 0);
  t.AddNodeFlags(sparse, kFlagUnreadable);
  CHECK((t.Node(sparse).flags & kFlagUnreadable) != 0);
}

static void TestSearchMaxMtime() {
  std::printf("[TestSearchMaxMtime]\n");
  FlatTree t;
  t.Reset("C:");
  const uint64_t now = 1767225600000ull;
  const uint64_t day = 86400000ull;
  NodeIdx dir = t.AddNode(0, "Videos", 0, 0, FlatTree::UnixMsToFiletime(now), kFlagDirectory);
  NodeIdx oldFile = t.AddNode(dir, "old.mp4", 100 * MB, 100 * MB, FlatTree::UnixMsToFiletime(now - 400 * day), 0);
  t.AddNode(dir, "recent.mp4", 200 * MB, 200 * MB, FlatTree::UnixMsToFiletime(now - 10 * day), 0);
  t.AddNode(dir, "unknown.mp4", 300 * MB, 300 * MB, 0, 0);
  t.Finalize();

  SearchQuery q;
  q.flags = kSearchIncludeFiles;
  q.maxResults = 100;
  q.maxMtimeMs = now - 180 * day;
  SearchResult r;
  t.Search(q, r);
  CHECK_EQ_U64(r.totalMatched, 1);
  CHECK(r.hits.size() == 1 && r.hits[0] == oldFile);

  // maxMtime 0 = 제한 없음 → 최신/미상 포함 전체 파일
  q.maxMtimeMs = 0;
  SearchResult all;
  t.Search(q, all);
  CHECK_EQ_U64(all.totalMatched, 3);
}

static void TestAgeHistogram() {
  std::printf("[TestAgeHistogram]\n");
  FlatTree t;
  t.Reset("C:");
  const uint64_t now = 1767225600000ull;
  const uint64_t day = 86400000ull;
  NodeIdx dir = t.AddNode(0, "Files", 0, 0, 0, kFlagDirectory);
  t.AddNode(dir, "a.bin", 10 * MB, 10 * MB, FlatTree::UnixMsToFiletime(now - 5 * day), 0);
  t.AddNode(dir, "b.bin", 20 * MB, 20 * MB, FlatTree::UnixMsToFiletime(now - 60 * day), 0);
  t.AddNode(dir, "c.bin", 30 * MB, 30 * MB, FlatTree::UnixMsToFiletime(now - 300 * day), 0);
  t.AddNode(dir, "d.bin", 40 * MB, 40 * MB, FlatTree::UnixMsToFiletime(now - 4000 * day), 0);
  t.AddNode(dir, "e.bin", 50 * MB, 50 * MB, 0, 0);  // 수정 시각 미상 → 최근 구간
  t.Finalize();
  const uint32_t bounds[] = {30, 90, 180, 365, 730, 1825};
  const std::vector<AgeBucket> h = t.AgeHistogram(0, now, bounds, 6);
  CHECK_EQ_U64(h.size(), 7);
  CHECK_EQ_U64(h[0].count, 2);
  CHECK_EQ_U64(h[0].logical, 60 * MB);
  CHECK_EQ_U64(h[1].count, 1);
  CHECK_EQ_U64(h[1].logical, 20 * MB);
  CHECK_EQ_U64(h[2].count, 0);
  CHECK_EQ_U64(h[3].count, 1);
  CHECK_EQ_U64(h[3].logical, 30 * MB);
  CHECK_EQ_U64(h[6].count, 1);
  CHECK_EQ_U64(h[6].logical, 40 * MB);
  CHECK_EQ_U64(h[6].maxDays, 0);
  const std::vector<AgeBucket> scoped = t.AgeHistogram(dir, now, bounds, 6);
  CHECK_EQ_U64(scoped[0].count, 2);
  // 파일만 집계 (폴더 제외): 총 파일 수 = 5
  uint64_t totalCount = 0;
  for (const auto& b : h) totalCount += b.count;
  CHECK_EQ_U64(totalCount, 5);
}

int main() {
  std::printf("DiskScope flat_tree unit tests\n");
  TestRollup();
  TestPathsAndLookup();
  TestCategories();
  TestHardlinkAndInvalid();
  TestSearch();
  TestTopChildrenAndStats();
  TestOrphanTagging();
  TestLargeTreeRollup();
  TestAllocCloudFlagsAndAddFlags();
  TestSearchMaxMtime();
  TestAgeHistogram();
  std::printf("\n결과: 통과 %d, 실패 %d\n", g_pass, g_fail);
  return g_fail == 0 ? 0 : 1;
}
