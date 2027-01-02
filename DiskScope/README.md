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
│     ├─ test_flat_tree.cpp           # 단위 테스트 139건 (Linux/Windows 공용)
│     └─ test_c_api_smoke.cpp         # C ABI 상태/JSON 점검 (비 Windows 빌드용)
├─ src/DiskScope.App/                 # C# .NET 8 WPF 호스트
│  ├─ DiskScope.App.csproj
│  ├─ app.manifest                    # asInvoker + PerMonitorV2 DPI + longPathAware
│  ├─ App.xaml / App.xaml.cs
│  ├─ MainWindow.xaml / MainWindow.xaml.cs   # WebView2 호스팅, diskscope.local 매핑, 메시지 브리지
│  ├─ Interop/NativeScanner.cs        # P/Invoke, 100ms 진행률 폴링
│  ├─ Services/AppDataMapper.cs       # 4단계 AppData↔앱 매핑, 고아 감지
│  ├─ Services/ShellActions.cs        # 탐색기/클립보드/휴지통/CSV/드라이브/관리자 재실행
│  └─ assets/appdata_rules.json       # 내장 룰 DB (41개 규칙, 30+ 앱·개발 캐시)
├─ web-src/                           # WebUI 소스 (esbuild 번들)
│  ├─ package.json / package-lock.json
│  ├─ build.mjs                       # esbuild 스크립트: src → ../web (타이밍/용량 출력)
│  ├─ index.html                      # 템플릿 (부트 스플래시 + mock_data/app.js defer)
│  └─ src/
│     ├─ main.jsx / App.jsx           # React 19: 상태·데이터·키보드·바구니
│     ├─ bridge.js / format.js / perf.js
│     ├─ sunburst.js / treemap.js     # d3-hierarchy layout + Canvas 2D
│     ├─ styles.css                   # 모던 다크 데스크톱 테마
│     └─ components/                  # TopBar, ListPanel(TanStack), ChartPanel, BasketBar, ScanOverlay, ToastHost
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
가상의 C: 1TB 드라이브(약 10,800개 파일, 268GB 사용)로 검색·필터·줌·휴지통 이동까지 모두 동작합니다.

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

### 4.6 WebUI 레이아웃 (v2 — Baobab + DaisyDisk 하이브리드)
- **상단 슬림 바**: 드라이브 선택기, 즉시 검색(이름↔경로 토글), 스캔 시간·방식/파일 수/총 용량 배지, 다시 스캔, 관리자 재실행.
- **브레드크럼 바**: 클릭으로 상위 이동, `↑↓` 이동 · `Enter/→` 진입 · `←/Backspace` 상위 · `Space/D` 바구니 안내.
- **좌측 52% (Baobab 테이블)**: 탭 `폴더 트리`(기본) · `큰 파일` · `앱(AppData)` · `확장자`. 4컬럼 `폴더/이름`(차트와 1:1 컬러 점 + 신뢰도/고아 배지) · `%`(막대) · `크기` · `파일 수`. TanStack Table(헤더 정렬) + TanStack Virtual(가상 스크롤).
- **우측 48% (차트)**: 기본 **Sunburst**(`d3.partition`) ↔ **Treemap**(`d3.treemap` Squarified) 토글, High-DPI Canvas 2D. 호버 툴팁·선택/호버 하이라이트·더블클릭 줌인·중앙 원 클릭 상위 이동, 목록과 양방향 연동. 하단 확장자 범례 클릭 → 강조.
- **하단 DaisyDisk 바구니**: 지울 항목을 담으면 `N개 항목 · X.XX GB 확보 예정` 과 안전도 배지를 표시. 칩별 ✕ 제외, `비우기`, `휴지통으로 이동`(확인 → `moveToRecycleBin` → 데모 즉시 갱신 / 네이티브 자동 재스캔).
- **키보드(ncdu 스타일)**: `↑/↓`, `Enter/→` 진입, `←/Backspace` 상위, `d`/`Space` 담기/빼기, `Ctrl+F` 검색, `F5` 재스캔, `Esc` 해제/상위.
- 빌드: `web-src/` → esbuild(`build.mjs`) → `web/`. 산출물은 Git에 커밋되어 Node 없이도 동작.

### 4.7 실시간 변경 감시 (`usn_watcher.cpp`, 선택)
`UsnWatcher::Start("C:")` → `FSCTL_QUERY_USN_JOURNAL` (없으면 64MB 로 생성) → `Poll()` 이
`FSCTL_READ_USN_JOURNAL` 로 CREATE/DELETE/RENAME/DATA 변경 이벤트를 UTF-8 이름과 함께 돌려줍니다.
현재 UI 에는 연결되어 있지 않고, 증분 리프레시용 API 로만 제공됩니다.

---

## 5. 검증 상태

이 프로젝트는 **Linux 제작 환경**에서 작성되었습니다. 가능한 검증과 Windows에서 확인해야 할 항목을 구분합니다.

### Linux에서 실제로 수행해 통과한 것
| 항목 | 방법 | 결과 |
|---|---|---|
| `flat_tree` 단위 테스트 | `g++` 대신 zig 0.17 `zig c++ -std=c++20` (clang 22) + CMake/Ninja | **139/139 통과** (롤업·하드링크·경로·카테고리·검색 14종·Top-N·확장자 통계·고아 태깅·10만 노드) |
| `scanner_api.cpp` 크로스 컴파일 | 비 Windows 스텁 스캐너로 `ScannerCore` 정적 라이브러리 빌드 | **경고 0, 빌드 성공** |
| C ABI 스모크 | `test_c_api_smoke` (상태 전이, not_ready 거절, 인자 검증, list_volumes) | **통과** |
| JS 문법 | Playwright 번들 Node v26 `node --check` (mock_data/treemap/sunburst/app.js) | **4/4 통과** |
| `appdata_rules.json` | `python3 -m json.tool` | **통과** (규칙 41개) |
| XAML/XML | `xml.etree.ElementTree` 파싱 | 통과 |
| WebUI 런타임 | Playwright Chromium 헤드리스(2560×1440)로 실제 로드·스크린샷 | 콘솔/페이지 오류 0 |
| WebUI 인터랙션 | 자동화 시나리오: 트리 확장, 칩 6종, 탭 3종, 검색(이름/경로), 트리맵 더블클릭 줌·Esc, 타일 선택, 복사, 선버스트 호버/줌, AppData 그룹 펼침·선택, 고아 필터, 휴지통 이동(확인 대화상자 수락) 후 통계 갱신 | 모두 확인 |
| JS↔C# 브리지 경로(모의) | `window.chrome.webview` 를 흉내낸 가짜 호스트가 `postMessage` 명령(`init/scanStart/search/getAppDataMap/getTreemapSlice/…`)에 응답 → JS 네이티브 브리지 코드 전체 실행 | 콘솔 오류 0, 전 기능 동작 |
| DLL 없음 폴백 | 가짜 호스트가 `init → {mode:"demo", native:false}` 응답 | JS 가 mock 백엔드로 자동 전환, 스캔·검색·선택 정상 |

### Windows에서 빌드·확인해야 하는 것 (미검증)
- `ScannerCore.dll` MSVC Release 빌드 및 실제 NTFS 볼륨 `$MFT` 스캔 (관리자/비관리자 폴백 모두).
- WPF + WebView2 호스트 실행, `diskscope.local` 가상 호스트 매핑, 실제 메시지 브리지 왕복.
- `AppDataMapper` 의 레지스트리·UWP `PackageManager`·PE 매칭.
- 탐색기 열기(`/select,`), 클립보드, 휴지통 이동(실제 파일), CSV 저장 대화상자, UAC 관리자 재실행.
- Win32 폴백 스캐너와 `usn_watcher` 는 Windows 헤더 전용 코드라 컴파일 검증만 가능한 상태(미컴파일).
- `run.bat` 은 Windows `cmd.exe` 에서 실제 실행해 보지 않았습니다(CRLF·라벨/변수 정적 검사만 수행).

---

## 6. 알려진 제한 / 참고
- `$MFT` 스캐너는 무명 기본 `$DATA` 스트림만 크기로 셉니다(명명된 스트림·`$ATTRIBUTE_LIST` 확장 레코드 미반영).
- 압축(NTFS 압축)·희소 파일은 `allocSize`(할당 크기)를 그대로 표시합니다.
- Win32 폴백의 `allocSize` 는 클러스터 크기 올림 근사입니다 (`$MFT` 경로는 정확한 allocated size).
- AppData 매핑은 현재 사용자(실행 계정)의 `%LOCALAPPDATA%`/`%APPDATA%` 기준이며, 시스템 드라이브가 아닌 볼륨을 스캔하면 빈 맵을 돌려줍니다.
- `usn_watcher` 는 API 만 제공하며 UI 실시간 갱신에는 아직 연결되어 있지 않습니다.
- WebUI 데모(`mock_data.js`)의 드라이브/파일 수·용량은 시연용 합성 데이터입니다.
