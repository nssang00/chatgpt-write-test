# DiskScope — 초고속 디스크 분석기

WizTree / WinDirStat 계열의 디스크 사용량 분석기입니다.
**C++20 스캔 코어(`ScannerCore.dll`)** 가 NTFS `$MFT` 를 직접 파싱해 파일 트리를 만들고,
**.NET 8 WPF + WebView2** 호스트가 **HTML/CSS/Canvas WebUI** 로 QHD 와이드 화면에 맞는
좌우 하이브리드 레이아웃(좌 35% 가상 스크롤 목록 / 우 65% 트리맵 ↔ 선버스트)을 보여 줍니다.

```
┌────────────────────────── DiskScope.App (C# .NET 8 WPF + WebView2) ──────────────────────────┐
│  MainWindow.xaml.cs ── postMessage JSON 브리지 ── web/index.html (WebUI)                      │
│      │  P/Invoke (NativeScanner.cs)              ├─ app.js   (가상 스크롤·선택·액션)           │
│      │  AppDataMapper.cs (레지스트리·Appx·PE·룰)  ├─ treemap.js / sunburst.js (Canvas)         │
│      ▼                                           └─ mock_data.js (브라우저 단독 데모 백엔드)   │
│  ScannerCore.dll                                                                              │
│  ├─ scanner_api.cpp   C ABI (ds_*) + JSON 슬라이스/검색/통계                                  │
│  ├─ flat_tree.cpp     연속 배열 트리 + String Pool + 롤업/검색/분류 (크로스 플랫폼)            │
│  ├─ ntfs_mft_scanner.cpp      $MFT 레코드 직접 파싱 (관리자 + NTFS)                            │
│  ├─ win32_fallback_scanner.cpp 멀티스레드 FindFirstFileExW (비NTFS/비관리자)                   │
│  └─ usn_watcher.cpp    FSCTL_READ_USN_JOURNAL 실시간 변경 감시 (선택)                          │
└────────────────────────────────────────────────────────────────────────────────────────────────┘
```

---

## 1. 폴더 구조

```
DiskScope/
├─ DiskScope.sln
├─ run.bat                            # Windows 빌드·실행 스크립트 (dotnet + 선택적 CMake 코어 빌드)
├─ README.md
├─ core/                              # C++20 스캔 엔진 (CMake)
│  ├─ CMakeLists.txt
│  ├─ include/
│  │  ├─ scanner_api.h                # C ABI (C# P/Invoke 경계)
│  │  └─ flat_tree.hpp                # 크로스 플랫폼 플랫 트리/검색/분류
│  ├─ src/
│  │  ├─ flat_tree.cpp
│  │  ├─ scanner_api.cpp              # 세션·스레드·JSON 직렬화
│  │  ├─ scan_context.hpp / scan_dispatch.cpp
│  │  ├─ ntfs_mft_scanner.hpp/.cpp    # $MFT 직접 파싱 (+FSCTL_ENUM_USN_DATA 사전 집계)
│  │  ├─ win32_fallback_scanner.hpp/.cpp
│  │  ├─ usn_watcher.hpp/.cpp         # 실시간 변경 감시
│  │  └─ win_util.hpp
│  └─ tests/
│     ├─ test_flat_tree.cpp           # 단위 테스트 165건 (Linux/Windows 공용)
│     └─ test_c_api_smoke.cpp         # C ABI 상태/JSON 점검 (비 Windows 빌드용)
├─ src/DiskScope.App/                 # C# .NET 8 WPF 호스트
│  ├─ DiskScope.App.csproj
│  ├─ app.manifest                    # asInvoker + PerMonitorV2 DPI + longPathAware
│  ├─ App.xaml / App.xaml.cs
│  ├─ MainWindow.xaml / MainWindow.xaml.cs   # WebView2 호스팅, diskscope.local 매핑, 메시지 브리지
│  ├─ Interop/NativeScanner.cs        # P/Invoke, 100ms 진행률 폴링
│  ├─ Services/AppDataMapper.cs       # 4단계 AppData↔앱 매핑, 고아 감지
│  ├─ Services/SnapshotStore.cs       # v3 스냅샷 저장소(%LocalAppData%\DiskScope\snapshots)
│  ├─ Services/DuplicateFinder.cs     # v3 2단계 중복 탐지(크기 그룹 → 64KB 앞·뒤 SHA-256)
│  ├─ Services/ShellActions.cs        # 탐색기/클립보드/휴지통/CSV/텍스트 저장/드라이브/관리자 재실행
│  └─ assets/appdata_rules.json       # 내장 룰 DB (41개 규칙, 30+ 앱·개발 캐시)
├─ web-src/                           # WebUI 소스 (esbuild 번들)
│  ├─ package.json / package-lock.json
│  ├─ build.mjs                       # esbuild 스크립트: src → ../web (타이밍/용량 출력)
│  ├─ index.html                      # 템플릿 (부트 스플래시 + mock_data/app.js defer)
│  └─ src/
│     ├─ main.jsx / App.jsx           # React 19: 상태·데이터·키보드·바구니·v3 기능 오케스트레이션
│     ├─ bridge.js / format.js / perf.js
│     ├─ searchQuery.js / snapshotDiff.js / safetyHints.js / exportRows.js  # v3 순수 로직
│     ├─ sunburst.js / treemap.js     # d3-hierarchy layout + Canvas 2D
│     ├─ styles.css                   # 모던 다크 데스크톱 테마
│     └─ components/                  # TopBar, ListPanel(TanStack), ChartPanel, BasketBar, ScanOverlay, ToastHost, TabExtras, IssuesModal
│  └─ test/                           # v3 Node 단위 테스트 (node --test test/)
└─ web/                               # WebUI 산출물 (커밋됨, 일반 브라우저에서도 동작)
   ├─ index.html / styles.css
   ├─ app.js                          # esbuild 번들(React + TanStack Table/Virtual + d3-hierarchy)
   ├─ treemap.js / sunburst.js        # 빌드 산출물 모듈 (window.DiskScopeTreemap / DiskScopeSunburst)
   └─ mock_data.js                    # 데모 백엔드 (C: 1TB · D: 2TB 샘플 트리 + AppData 매핑)
```

---

## 2. 빌드 방법

### 한 번에 빌드·실행 — `run.bat`
저장소 루트의 `run.bat` 을 더블클릭하거나 명령 프롬프트에서 실행하면 내부 `dotnet` 으로 빌드한 뒤 바로 실행합니다.
(UTF-8, CRLF, `chcp 65001`)

| 명령 | 동작 |
|---|---|
| `run.bat` | 빌드 후 실행 (기본값) |
| `run.bat build` | 빌드만 수행 (WebUI esbuild 재번들 → C++ 코어 → `dotnet build`) + 단계별 `[TIMING]` 출력 |
| `run.bat clean` | `core\build`, `src\DiskScope.App\bin`, `src\DiskScope.App\obj` 삭제 |
| `run.bat demo` | C++ 코어 없이 데모 데이터로 실행 |
| `run.bat help` | 사용법 출력 |

- 먼저 `dotnet --version` 으로 SDK를 확인합니다. 없으면 .NET 8 SDK 설치 안내를 출력하고 `pause` 후 종료합니다.
- **WebUI(esbuild)**: `node`/`npm` 이 있으면 `web-src/` 에서 (node_modules 없을 때 최초 1회 `npm ci`) `node web-src/build.mjs` 로 `web/app.js·styles.css·index.html·treemap.js·sunburst.js` 를 재번들합니다(실패 시 빌드 중단). Node가 없으면 커밋된 `web/` 산출물을 그대로 사용합니다. `[TIMING] esbuild … ms`, `[SIZE] raw/min/gzip` 이 로그에 출력됩니다.
- `cmake` 가 PATH에 있으면 `core\build` 에 `ScannerCore.dll` (Release, x64)을 먼저 빌드합니다
  (`Visual Studio 17 2022` 제너레이터, 구성 실패 시 기본 제너레이터로 재시도).
  `cmake` 가 없거나 C++ 빌드가 실패해도 **중단하지 않고**
  `C++ 코어 빌드를 건너뜁니다. 데모 모드로 실행되거나 기존 ScannerCore.dll을 사용합니다.` 안내만 출력한 뒤 .NET 빌드로 계속합니다.
- 이어서 `dotnet build "DiskScope.sln" -c Release -p:Platform=x64` 를 실행하고
  `src\DiskScope.App\bin\x64\Release\net8.0-windows10.0.19041.0\DiskScope.exe` 를 찾아 실행합니다.
  `core\build\bin\Release\ScannerCore.dll` 이 있고 출력 폴더에 없으면 복사합니다(csproj도 자동 복사).
- `run.bat demo`: 이 앱은 `--demo` 같은 명령줄 인자를 해석하지 않으므로 인자를 붙이지 않고,
  출력 폴더의 `ScannerCore.dll` 을 실행 중에 `ScannerCore.dll.bak` 으로 잠시 옮겨 두었다가 앱이 끝나면 되돌립니다.
  그러면 앱이 자동으로 `mock_data.js` 데모 백엔드로 동작합니다. (이전 실행이 비정상 종료돼 `.bak` 이 남으면 다음 실행 때 자동 복구)
- 빌드 실패, `DiskScope.exe` 없음, `dotnet` 없음, 앱 비정상 종료 시에는 한국어 안내 후 `pause` 로 창을 유지합니다.

### 요구 사항
- Windows 10 1909+ / Windows 11 (x64)
- Visual Studio 2022 (Desktop development with C++, .NET desktop development) + CMake 3.20+
- .NET 8 SDK
- Microsoft Edge WebView2 Runtime (Windows 11 기본 포함. NuGet `Microsoft.Web.WebView2` 는 SDK 바인딩만 제공)

### (1) C++ 스캔 코어 → `ScannerCore.dll`
```powershell
cmake -S core -B core\build -G "Visual Studio 17 2022" -A x64
cmake --build core\build --config Release
```
결과물: `core\build\bin\Release\ScannerCore.dll` (C# 프로젝트가 자동으로 출력 폴더로 복사)

> 단위 테스트(선택): `ctest --test-dir core\build -C Release --output-on-failure`

### (2) C# WPF 호스트
```powershell
dotnet build DiskScope.sln -c Release -p:Platform=x64
# 또는 Visual Studio 2022 에서 DiskScope.sln 열고 Debug|x64 / Release|x64 로 빌드
```
결과물: `src\DiskScope.App\bin\x64\Release\net8.0-windows10.0.19041.0\DiskScope.exe`
- 출력 폴더에 `web\*.html|css|js`, `assets\appdata_rules.json`, `ScannerCore.dll` 이 함께 복사됩니다.
- `dotnet run --project src\DiskScope.App -c Release` 로도 실행할 수 있습니다 (소스 트리의 `web\` 를 직접 찾음).

### (3) 실행
```powershell
.\src\DiskScope.App\bin\x64\Release\net8.0-windows10.0.19041.0\DiskScope.exe
```

### WebUI만 브라우저에서 미리보기 (네이티브 코어 없이)
```powershell
cd web
python -m http.server 8080
# 브라우저에서 http://localhost:8080/index.html
```
`window.chrome.webview` 가 없으면 `mock_data.js` 데모 백엔드가 자동 선택되어
가상의 C: 1TB 드라이브(약 10,800개 파일, 논리 288 GB / 할당 279 GB)로 검색·필터·줌·중복·스냅샷 Diff·휴지통 이동까지 모두 동작합니다.
WebUI 순수 로직 단위 테스트: `cd web-src && npm test` (Node 18+, `node --test test/`).

---

## 3. 관리자 권한 · `$MFT` 테스트 주의사항

- `app.manifest` 는 **`asInvoker`** 로 실행됩니다. 관리자 권한 없이도 정상 동작합니다.
  - **관리자 + NTFS**: `\\.\C:` 볼륨 핸들로 `FSCTL_GET_NTFS_VOLUME_DATA` → `$MFT` 레코드 직접 파싱 (초고속 경로).
  - **비관리자 / 비NTFS(exFAT·FAT32·ReFS·네트워크)**: 자동으로 멀티스레드 Win32 폴백
    (`FindFirstFileExW(FindExInfoBasic, FIND_FIRST_EX_LARGE_FETCH)`)으로 전환됩니다. 상단 배지에
    `⏱ … · Win32 폴더 순회` 로 표시됩니다.
- 관리자 권한이 필요하면 UI 오른쪽 위 **`관리자 재실행`** 버튼(UAC `runas`)을 누릅니다. 비관리자 상태일 때만 보입니다.
- `$MFT` 경로의 주의점
  - `$MFT` 레코드 0~23 은 NTFS 메타파일(`$MFT`, `$LogFile`, `$Bitmap`, `$Extend` 등)이라 트리에서 제외합니다.
    따라서 트리의 총합은 볼륨 사용량보다 `$MFT`·`$UsnJrnl` 등 메타 크기만큼 작을 수 있습니다.
  - 레코드는 USA(Update Sequence Array) fixup 검증을 통과한 것만 사용하고, 삭제(미사용) 레코드·확장 레코드는 건너뜁니다.
  - `$MFT` 자체가 조각난 경우: 레코드 0 의 `$DATA` 런리스트로 extent 맵을 만들어 레코드 번호 → 디스크 위치를 계산합니다.
  - 하드링크는 대표 이름 하나만 노드로 만들고 나머지 링크는 합산에서 제외합니다.
  - 정션/심볼릭 링크(재분석 지점)는 노드만 만들고 하위로 내려가지 않습니다 (순환·이중 계산 방지).
  - `DS_SCAN_FLAG_USN_PREPASS` 를 켜면 `FSCTL_ENUM_USN_DATA` 로 활성 레코드 수를 먼저 집계합니다(선택 기능).
- **휴지통 이동**: `Microsoft.VisualBasic.FileIO.FileSystem.DeleteDirectory/DeleteFile(..., SendToRecycleBin)`
  으로 복구 가능한 휴지통으로 보냅니다. 이동 후에는 트리가 실제 디스크와 달라지므로 자동 재스캔합니다.
- 관리자 권한 없이도 `$MFT` 를 직접 읽고 싶다면 `SeBackupPrivilege` 등을 별도로 구현해야 합니다(현재 미포함).

---

## 4. 주요 설계

### 4.1 `flat_tree` — 파일별 힙 할당 없는 연속 배열 트리
- `FlatNode` 72바이트 × 노드 수 + 단일 UTF-8 String Pool. 100만 노드 ≈ 72MB 수준.
- 부모 인덱스 < 자식 인덱스 불변식 → **역순 1회 순회**로 하위 크기·파일 수 롤업 완료.
- `extId` 로 확장자 인터닝, `category` 비트로 스마트 필터를 코어에서 직접 처리.
- 하드링크 중복(`kFlagHardlinkDuplicate`)은 표시 크기는 유지하되 롤업·확장자 통계에서 제외.
- 검색: 이름/경로 부분 문자열(ASCII 대소문자 무시), 확장자, 카테고리 마스크, 크기 범위, scope 서브트리,
  정렬(크기/이름/할당/수정시각), 페이징. 경로 매치는 DFS 중 조상 일치 플래그를 전파해 O(n) 1패스.

### 4.2 카테고리 비트 (스마트 필터 칩)
| 비트 | 의미 | 예 |
|---|---|---|
| `0x1` INSTALLER | 설치 관리자·패키지 | `.exe .msi .msix .appx .cab` (Windows 시스템 폴더의 exe 제외) |
| `0x2` TEMP | 임시/캐시 | `Temp`, `Cache`, `Code Cache`, `GPUCache`, `DXCache`, `$Recycle.Bin`, `*.tmp *.log *.dmp` |
| `0x4` DEV | 개발 캐시 | `node_modules`, `.npm`, `.gradle`, `.cargo`, `.nuget`, `pip`, `npm-cache`, `_cacache` … |
| `0x8` APPDATA | AppData 하위 | `AppData` 폴더부터 상속 |
| `0x10` SYSTEM | Windows 시스템 | 최상위 `Windows`, `WinSxS`, `System32`, `*.dll *.sys *.mui` |
| `0x20` MEDIA | 사진·영상·음악 | `mp4 mkv jpg png mp3 flac …` |
| `0x40` ARCHIVE | 압축 | `zip 7z rar tar gz …` |
| `0x80` DISKIMAGE | 디스크 이미지 | `iso vhd vhdx wim esd` |
| `0x100` DOCUMENT | 문서 | `pdf docx xlsx hwp …` |
| `0x200` DEVB | 빌드 산출물 | `obj pdb ilc class pyc jar …` |
| `0x400` ORPHAN | 고아 AppData | C# `AppDataMapper` 가 `ds_tag_category_by_names` 로 태깅 |

### 4.3 C ABI (`core/include/scanner_api.h`)
```
ds_create / ds_destroy
ds_scan_start(h, "C:", {flags, threadCount}) / ds_scan_cancel / ds_scan_wait
ds_get_progress(h, DsProgress*)        # 100ms 폴링: state/percent/items/bytes/elapsed
ds_get_current_path(h, buf, len)
ds_list_volumes()                       # JSON
ds_get_volume_stats(h)                  # JSON: mode, logical, alloc, files, dirs, elapsedMs …
ds_get_children(h, parent, offset, limit, sort)      # 직계 자식 페이징 JSON
ds_search(h, DsSearchQuery*)            # {total, offset, items[]}
ds_get_treemap_slice(h, node, maxDepth, maxChildren, minFraction)  # 중첩 슬라이스 JSON
ds_get_extension_stats(h, topN)         # 확장자 Top-N JSON
ds_get_node_info / ds_get_node_path / ds_lookup_path_info
ds_tag_category_by_names(h, basePath, names[], count, category)
ds_free_buffer(p) / ds_get_last_error(h)
```
**전체 트리 JSON 덤프는 제공하지 않습니다.** 모든 응답은 현재 노드의 직계 자식, 줌인 깊이(≤6단계, `minFraction`
가지치기로 화면에 보일 만한 큰 타일만 더 깊이 펼침), Top-N 통계, 검색 페이지로 한정됩니다.

### 4.4 JS ↔ C# 메시지 프로토콜 (`MainWindow.xaml.cs`)
- JS→C#: `{ "id":1, "cmd":"search", "payload":{…} }`
- C#→JS: `{ "id":1, "ok":true, "data":{…} }` / `{ "id":1, "ok":false, "error":"…" }`
- 이벤트: `{ "event":"scanProgress", "data":{ state, errorCode, percent, itemsScanned, filesScanned, dirsScanned, bytesSeen, elapsedMs, path, error? } }`
- `cmd`: `init`, `listVolumes`, `scanStart`, `scanCancel`, `getVolumeStats`, `getChildren`, `search`,
  `getTreemapSlice`, `getExtensionStats`, `getNodeInfo`, `getNodePath`, `getAppDataMap`,
  `openInExplorer`, `copyPath`, `moveToRecycleBin`, `exportCsv`, `restartAsAdmin`
- WebView2: `SetVirtualHostNameToFolderMapping("diskscope.local", webRoot, Allow)` → `https://diskscope.local/index.html`
- `ScannerCore.dll` 이 없으면 `init` 이 `{mode:"demo", native:false}` 를 돌려 주고 WebUI 는 `mock_data.js` 로 계속 동작합니다.

### 4.5 AppData 4단계 매핑 (`AppDataMapper.cs`)
1. **설치 목록**: `HKLM/HKCU\Software\Microsoft\Windows\CurrentVersion\Uninstall\*` (32/64비트 뷰),
   `%LOCALAPPDATA%\Programs\*`, UWP `PackageManager.FindPackagesForUser`.
2. **PE 보조 매칭**: `FileVersionInfo.ProductName / CompanyName`.
3. **내장 룰 DB** `assets/appdata_rules.json`: 41개 규칙 (Chrome·Edge·Firefox·Discord·Slack·VS Code·Visual Studio·
   JetBrains·Docker·Riot Games·Steam·Epic·NVIDIA/AMD 셰이더 캐시·npm·Yarn·pnpm·pip·Gradle·Cargo·NuGet·Maven·
   Temp·CrashDumps·InetCache·WER·KakaoTalk·Teams·Spotify·Adobe·Zoom·OBS·Battle.net·EA·Ubisoft·Notion·Postman·Unity 등).
   패턴은 `%ENV%` 확장 + 세그먼트 단위 `*` 와일드카드. 각 규칙에 안전도 `safe`/`caution`/`data` 와 안내문.
4. **앱별 합산 + 신뢰도 + 고아 감지**
   - `exact`: 설치 목록(레지스트리/Programs/UWP) 또는 PE 이름과 일치.
   - `inferred`: 룰 패턴으로만 매칭(설치 목록에 없음).
   - `unknown`/`orphan`: `%LOCALAPPDATA%`·`%APPDATA%` 최상위 폴더 중 어떤 규칙·설치 앱으로도 설명되지 않는 잔여 폴더
     → 코어 트리에 `DS_CAT_ORPHAN_APPDATA` 태깅 → 스마트 필터 `고아 AppData` 로 즉시 조회.
- 크기는 파일시스템 재순회 없이 코어 트리에서 `ds_lookup_path_info` 로 가져옵니다.

### 4.6 WebUI 레이아웃 (v4 — 차분한 WizTree형 상하 분할 + 라이트/다크 테마)
- **상단 슬림 바(44px)**: 드라이브 선택, 즉시 검색(이름↔경로 토글, 고급 문법), **논리/할당 크기 토글**, **테마 토글**(`prefers-color-scheme` 초기값 + `localStorage['diskscope.theme.v1']` 저장), 스캔 시간·파일 수·총 용량 배지, **읽기 실패 배지**, **내보내기(CSV/JSON) 메뉴**, 다시 스캔, 관리자 재실행.
- **밑줄형 탭 바**: 탭 `폴더 트리`(기본) · `큰 파일` · `오래된 파일` · `중복 (N)` · `스냅샷` · `앱 (AppData)` · `확장자` + 우측 한 줄 요약(`#listInfo`).
- **상하 분할 본문(목록 56% / 차트 44%)**: 드래그 리사이저(`#splitResizer`)로 높이 조절, 더블클릭으로 56% 초기화.
- **WizTree형 제자리 `▸/▾` 계층 트리**: `treeModel.js` 가 폴더별 `getChildren` 캐시와 펼침 집합으로 깊이 우선 평탄화(형제끼리 정렬). 6컬럼 `이름`(들여쓰기 가이드선 + `▸/▾` + 작은 SVG 아이콘 + 톤다운 배지) · `% 점유`(단일 톤 얇은 막대+숫자) · `논리 크기` · `할당 크기` · `수정일` · `파일 수`. TanStack Table(정렬) + TanStack Virtual(가상 스크롤). caret/더블클릭/`Enter` 로 제자리 펼침·접힘, `→` 첫 자식, `←` 접기 — 열을 펼쳐도 목록이 통째로 바뀌지 않아 형제 폴더끼리 바로 비교할 수 있다.
- **하단 파노라마 차트**: 기본 **Treemap**(`d3.treemap` Squarified) ↔ **Sunburst**(`d3.partition`) 토글, High-DPI Canvas 2D. 라이트/다크 각각 차분한 저채도 팔레트(`THEME_PAL`). 차트 헤더의 클릭 가능한 브레드크럼·`↑ 상위로`, 더블클릭 확대, 트리/목록과 양방향 선택 연동, 하단 확장자 범례 클릭 → 강조.
- **하단 고정 액션 바**: 지울 항목을 담으면 `N개 항목 · X.XX GB 확보 예정` 과 안전도 배지를 표시(빈 상태 안내 포함 항상 표시). 칩별 ✕ 제외, `비우기`, 플랫한 `휴지통으로 이동`(확인 → `moveToRecycleBin` → 데모 즉시 갱신 / 네이티브 자동 재스캔).
- **키보드(ncdu 스타일 + WizTree 펼침)**: `↑/↓` 이동, `Enter`/`→` 폴더 펼치기, `←` 접기/상위, `d`/`Space` 담기/빼기, `Ctrl+F` 검색, `F5` 재스캔, `Esc` 해제.
- 빌드: `web-src/` → esbuild(`build.mjs`) → `web/`. 산출물은 Git에 커밋되어 Node 없이도 동작.

### 4.7 실시간 변경 감시 (`usn_watcher.cpp`, 선택)
`UsnWatcher::Start("C:")` → `FSCTL_QUERY_USN_JOURNAL` (없으면 64MB 로 생성) → `Poll()` 이
`FSCTL_READ_USN_JOURNAL` 로 CREATE/DELETE/RENAME/DATA 변경 이벤트를 UTF-8 이름과 함께 돌려줍니다.
현재 UI 에는 연결되어 있지 않고, 증분 리프레시용 API 로만 제공됩니다.

### 4.8 v3 차별화 기능 7종
1. **스냅샷 저장·비교(Diff)** — `스냅샷` 탭. 현재 스캔의 상위 항목(폴더 100MB+, 파일 10MB+)을 경량 JSON 스냅샷으로 만든다(`snapshotDiff.js`). 기준 스냅샷과 경로(대소문자 무시)로 비교해 `증가/감소/신규/삭제됨`, `+12.4 GB`/`-3.1 GB` 델타, 증가 큰 순 정렬, 순변화·건수 요약. 저장은 네이티브 `SnapshotStore`(`%LocalAppData%\DiskScope\snapshots\{id}.json`, 브리지 `listSnapshots/saveSnapshot/loadSnapshot/deleteSnapshot`), 데모는 `localStorage` + 기본 샘플(`2026-12-02 기준 (샘플)`). 논리/할당 모드에 따라 같은 스냅샷도 다르게 비교된다.
2. **오래된 파일 + 삭제 안전도** — `오래된 파일` 탭에서 `30/90/180/365일+` 미수정 파일을 크기순으로 표시하고, 상단에 7구간 연령대 분포 막대(QDirStat식, 코어 `FlatTree::AgeHistogram` / `ds_get_age_histogram`)를 그린다. `safetyHints.js` 가 `pagefile.sys`·`hiberfil.sys`·`swapfile.sys`·`WinSxS`·`SoftwareDistribution`·`Installer`·`$Recycle.Bin`·`CrashDumps`·`Temp`·`System Volume Information`·`Windows.old`·WSL/Docker `vhdx`·`ProgramData\Package Cache`·AppData 캐시/개발/IDE/UWP 규칙·클라우드 스텁·스파스까지 `안전/주의/보호/사용자 데이터` 등급과 한 줄 설명(재생성 여부)을 배지와 선택 항목 카드로 보여 준다.
3. **고급 검색 문법(Everything식)** — `searchQuery.js`(순수 모듈, `node --test`): 크기 `>500MB` `>=1GB` `<10MB`, 글로브 `*.iso` `report_*.pdf`, `ext:zip` `ext:mp4,mkv`, 나이 `age:180d` `age:1y`, 제외 `-Windows` `-path:ProgramData` `-ext:tmp`, 따옴표 구문, 일반 텍스트 AND. 코어 `DsSearchQuery.maxMtimeMs`로 나이 필터를 스캔 결과에서 먼저 거른다.
4. **중복 파일 탐지** — `중복` 탭. 동일 크기(1MB/10MB/100MB 필터) 그룹 → 앞 64KB+뒤 64KB SHA-256 부분 해시 → 중복 그룹·회수 가능 용량. 그룹별 `원본 남기고 담기`(인덱스 0 원본 유지, 나머지 사본 일괄 바구니)와 개별 사본 담기. 네이티브 `Services/DuplicateFinder.cs` 가 C++ 검색 후보 경로로 실제 파일 I/O 해싱을 `Task.Run` 병렬 수행. 데모(`mock_data.js`)에는 실제 중복 세트 6그룹(회수 10.84 GB)이 들어 있다.
5. **논리 크기 vs 할당 크기** — 상단 `논리/할당` 토글이 목록·정렬·%·Sunburst/Treemap 슬라이스·요약 배지·바구니·Diff 에 일관 적용된다. 코어는 `kFlagCloudRecall`/`kFlagOffline`(`$FILE_NAME` RECALL_ON_DATA_ACCESS/OPEN/OFFLINE, Win32 속성)과 스파스/압축 실제 할당(Win32 `GetCompressedFileSizeW`)을 지원하고 `DS_FLAG_*` 로 노출한다. 목록에 `☁ 클라우드`·`스파스`·`하드링크 중복` 배지를 표시한다.
6. **읽기 실패 배너·모달** — Win32 폴백 스캐너가 권한 오류 등으로 건너뛴 폴더를 `ScanIssue{path,error,code}`로 기록(최대 200개 저장 + 전체 수) → `ds_get_scan_issues`/`getVolumeStats.issues` → 상단 `⚠ 읽기 실패 N개 · 상세 보기` → 모달 목록과 비관리자 `관리자로 다시 스캔` 버튼.
7. **결과 내보내기** — `exportRows.js` 가 현재 보이는 목록을 CSV(UTF-8 BOM, CRLF, 인용 이스케이프) 또는 JSON(메타·행 수 포함)으로 변환. 네이티브는 `saveExport` 명령이 `SaveFileDialog` 로 저장(`ShellActions.WriteTextFile`), 데모는 Blob 다운로드.

순수 모듈 단위 테스트: `cd web-src && npm test` (= `node --test test/`) → `searchQuery`·`snapshotDiff`·`safetyHints`·`exportRows`·`treeModel`(v4 제자리 트리 평탄화/정렬) 35개.

---

## 5. 검증 상태

이 프로젝트는 **Linux 제작 환경**에서 작성되었습니다. 가능한 검증과 Windows에서 확인해야 할 항목을 구분합니다.

### Linux에서 실제로 수행해 통과한 것
| 항목 | 방법 | 결과 |
|---|---|---|
| `flat_tree` 단위 테스트 | zig 0.17 `zig c++` + CMake/Ninja | **165/165 통과** (기존 139 + v3: 클라우드/스파스 플래그·할당 합계·`maxMtimeMs` 검색·연령대 분포·`AddNodeFlags`) |
| Node 단위 테스트 (v4) | `node --test web-src/test/` | **35/35 통과** (v3 23 + `treeModel` 12 — 펼침/접힘·형제 정렬·로딩·순환 방어·루트 합성) |
| Playwright v4 시나리오 | 2560×1440, 상하 분할·리사이저·제자리 `▸/▾` 트리·정렬·테마 토글·v3 기능 전수·차트 전환·휴지통 | **90/90 통과**, 콘솔/페이지 오류 0 |
| Playwright v4 네이티브 브리지(모의) | 가짜 `chrome.webview` 호스트 + 트리 펼침(`getChildren`)·테마 토글·v3 명령 | **PASS**, 콘솔 오류 0 |
| v4 로딩 계측 | 3회 중앙값, 2560×1440 | DOMContentLoaded 34.8 ms · FCP 28 ms · React 마운트 66.5 ms · 트리 행 준비 1,624.6 ms · Treemap 첫 렌더 1,632.6 ms(데모 스캔 1,500 ms 포함) · Sunburst 전환 4.3 ms · Treemap 전환 4.5 ms · Users 펼침 53.0 ms · 탭 old 87.1 ms / dup +141.4 ms / diff +520.2 ms |
| Node 단위 테스트 (v3) | `node --test web-src/test/` | **23/23 통과** (`searchQuery` 8 · `snapshotDiff` 5 · `safetyHints` 6 · `exportRows` 4) |
| C ABI 스모크 (v3) | `test_c_api_smoke` | **23/23 통과** (`ds_get_scan_issues`·`ds_get_age_histogram`·`issues` 필드 포함) |
| Playwright v3 시나리오 | 2560×1440, 7탭·고급검색·논리/할당·중복·스냅샷·모달·내보내기·휴지통 | **58/58 통과**, 콘솔/페이지 오류 0 |
| Playwright v3 네이티브 브리지(모의) | 가짜 `chrome.webview` 호스트가 v3 명령까지 응답 | **PASS**, 콘솔 오류 0 |
| v3 로딩 계측 | 3회 중앙값 | DOMContentLoaded 33.7 ms · FCP 56 ms · Sunburst 첫 렌더 1,633.9 ms · Treemap 전환 9.2 ms · 탭 준비 old 72.7 ms / dup +65.5 ms / diff +380 ms |
| `scanner_api.cpp` 크로스 컴파일 | 비 Windows 스텁 스캐너로 `ScannerCore` 정적 라이브러리 빌드 | **경고 0, 빌드 성공** |
| C ABI 스모크 | `test_c_api_smoke` (상태 전이, not_ready 거절, 인자 검증, list_volumes) | **통과** |
| JS 문법 | Playwright 번들 Node v26 `node --check` (mock_data/treemap/sunburst/app.js) | **4/4 통과** |
| `appdata_rules.json` | `python3 -m json.tool` | **통과** (규칙 41개) |
| XAML/XML | `xml.etree.ElementTree` 파싱 | 통과 |
| WebUI 런타임 | Playwright Chromium 헤드리스(2560×1440)로 실제 로드·스크린샷 | 콘솔/페이지 오류 0 |
| WebUI 인터랙션 | 자동화 시나리오: 트리 확장, 칩 6종, 탭 3종, 검색(이름/경로), 트리맵 더블클릭 줌·Esc, 타일 선택, 복사, 선버스트 호버/줌, AppData 그룹 펼침·선택, 고아 필터, 휴지통 이동(확인 대화상자 수락) 후 통계 갱신 | 모두 확인 |
| JS↔C# 브리지 경로(모의) | `window.chrome.webview` 를 흉내낸 가짜 호스트가 `postMessage` 명령(`init/scanStart/search/getAppDataMap/getTreemapSlice/…`)에 응답 → JS 네이티브 브리지 코드 전체 실행 | 콘솔 오류 0, 전 기능 동작 |
| DLL 없음 폴백 | 가짜 호스트가 `init → {mode:"demo", native:false}` 응답 | JS 가 mock 백엔드로 자동 전환, 스캔·검색·선택 정상 |

### GitHub Actions `windows-latest`에서 확인된 것 (v4 #53270605232 success)
- 실행 URL: https://github.com/nssang00/chatgpt-write-test/actions/runs/53270605232 (2027-01-02 08:11:57Z→08:13:45Z, 전체 약 1분 48초 / 잡 1분 43초, 커밋 `274896c`).
- C++ MSVC Release 빌드(`ScannerCore.dll` 174,592 B) 및 `ctest` 2/2: `flat_tree_unit` 165/165 · `c_api_smoke_windows` 24/24.
- `dotnet restore` 4.05 s, `dotnet build` 0 Error(s) — C# 변경 없음(v3 코드 그대로 컴파일).
- `run.bat build` 클린 트리 검증: `npm ci` 8,374 ms · `esbuild` 281 ms(내부 total 212.4 ms, app.js 92.2 ms) · `cmake configure (fallback)` 2,245 ms · `cmake build` 12,006 ms · `dotnet build` 1,734 ms · **`run.bat build total 29,616 ms`**, 산출물 9파일 검증·아티팩트(7,546,938 B) 업로드 성공.

### GitHub Actions `windows-latest`에서 확인된 것 (v3 #53256775037 success)
- C++ MSVC Release 빌드(`ScannerCore.dll` 174,592 B) 및 `ctest` 2/2: `flat_tree_unit` 165/165 · `c_api_smoke_windows` 24/24.
- `dotnet build` 0 Error — v3 C#(`NativeScanner` P/Invoke 확장, `SnapshotStore`, `DuplicateFinder`, `MainWindow` 신규 브리지 명령, `ShellActions.WriteTextFile`) 포함 컴파일.
- `run.bat build` 클린 트리 검증: `npm ci` 9,116 ms, esbuild 320 ms, cmake build 11,129 ms, dotnet build 1,720 ms, `run.bat build total 29,152 ms`, 산출물 9파일 검증·아티팩트 업로드 성공.

### Windows 실기에서 아직 확인해야 하는 것 (미검증)
- WPF + WebView2에서 v4 렌더링: 라이트/다크 테마·차분한 트리맵/선버스트 캔버스·한글 글꼴, `localStorage` 테마 유지.
- `getChildren(parent)` 기반 제자리 트리 펼침의 대용량 폴더 응답성(현재 요청 limit 3000)과 실제 `childCount` 일치 여부.
- 실제 NTFS 볼륨 `$MFT`/Win32 폴백 스캔과 v3 코어 기능(`ds_get_age_histogram`, `ds_get_scan_issues`, `maxMtimeMs` 검색, 클라우드/스파스 플래그)의 실데이터 동작.
- WPF + WebView2 호스트 실행, `diskscope.local` 가상 호스트 매핑, 실제 메시지 브리지 왕복.
- `AppDataMapper` 의 레지스트리·UWP `PackageManager`·PE 매칭.
- 탐색기 열기(`/select,`), 클립보드, 휴지통 이동(실제 파일), `SaveFileDialog` 내보내기, UAC 관리자 재실행.
- Windows 실기 `SnapshotStore` 파일 저장/목록/삭제 및 `DuplicateFinder` 실제 파일 부분 해시.

---

## 6. 알려진 제한 / 참고
- `$MFT` 스캐너는 무명 기본 `$DATA` 스트림만 크기로 셉니다(명명된 스트림·`$ATTRIBUTE_LIST` 확장 레코드 미반영).
- 압축(NTFS 압축)·희소 파일은 `allocSize`(할당 크기)를 그대로 표시합니다.
- Win32 폴백의 `allocSize` 는 기본적으로 클러스터 크기 올림 근사이며, 스파스/압축 파일만 `GetCompressedFileSizeW` 로 실제 할당을 조회합니다 (`$MFT` 경로는 정확한 allocated size).
- AppData 매핑은 현재 사용자(실행 계정)의 `%LOCALAPPDATA%`/`%APPDATA%` 기준이며, 시스템 드라이브가 아닌 볼륨을 스캔하면 빈 맵을 돌려줍니다.
- `usn_watcher` 는 API 만 제공하며 UI 실시간 갱신에는 아직 연결되어 있지 않습니다.
- v3 중복 탐지는 2단계(부분 해시: 앞 64KB+뒤 64KB)로 빠르게 걸러내며, 전체 파일 해시는 하지 않습니다(같은 크기·앞뒤 64KB가 같은 극히 드문 파일은 오탐 가능).
- 하드링크 중복 플래그(`DS_FLAG_HARDLINK_DUPLICATE`)는 노출·합산 제외·배지까지 구현됐고, 스캐너의 실제 계수는 다음 작업입니다.
- WebUI 데모(`mock_data.js`)의 드라이브/파일 수·용량은 시연용 합성 데이터입니다.
