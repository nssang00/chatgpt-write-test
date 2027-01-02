# DiskScope — PROJECT.md

초고속 디스크 사용량 분석기. **C++20 스캔 코어(`ScannerCore.dll`) + .NET 8 WPF/WebView2 호스트 + React(esbuild) WebUI** 구조.

## 1. 기술 스택

| 계층 | 기술 | 위치 |
|---|---|---|
| 스캔 코어 | C++20, CMake, MSVC x64 (`$MFT` 직접 파싱 + Win32 폴백 + USN 감시) | `core/` |
| 데스크톱 호스트 | .NET 8 WPF, WebView2, P/Invoke, AppData 매핑, ShellActions | `src/DiskScope.App/` |
| WebUI 소스 | **React 19**, **@tanstack/react-table 8**, **@tanstack/react-virtual 3**, **d3-hierarchy 3** | `web-src/src/` |
| 번들러 | **esbuild 0.28** (`build.mjs`, IIFE, `target: chrome110`, minify) | `web-src/build.mjs` |
| WebUI 산출물 | `web/app.js`, `web/styles.css`, `web/index.html`, `web/treemap.js`, `web/sunburst.js`, `web/mock_data.js` | `web/` |
| CI | GitHub Actions `windows-latest` (`diskscope-windows.yml` — 권한상 수정 금지) | `.github/workflows/` |

### 왜 Vite가 아니라 esbuild인가
- WebView2(`diskscope.local`)에 정적 파일 5개(`index.html/app.js/styles.css/treemap.js/sunburst.js`)를 그대로 올리는 구조라 dev server·HMR·플러그인 생태계가 필요 없다.
- esbuild 단일 바이너리로 JSX/TS 없이도 React 번들 + CSS 번들 + 모듈 2개가 **약 0.2초**에 끝나 `run.bat build` 단계에 부담이 없고, Go 바이너리라 Windows CI에서 별도 툴체인 없이 동작한다.
- 산출물을 Git에 커밋하므로 Node가 없는 PC/오프라인에서도 `web/`이 바로 뜬다. Node가 있으면 `run.bat build`가 `npm ci`(최초 1회) → `node web-src/build.mjs`로 재빌드한다.

## 1.1 v3 차별화 기능 (7종)

| # | 기능 | 위치 | 요약 |
|---|---|---|---|
| 1 | **스냅샷 저장·비교(Diff)** | `web-src/src/snapshotDiff.js`, `components/TabExtras.jsx(DiffExtras)`, `src/DiskScope.App/Services/SnapshotStore.cs`, `web/mock_data.js` | 현재 스캔 상위 항목(폴더 100MB+·파일 10MB+)을 경량 JSON 스냅샷으로 저장. 기준 스냅샷과 경로 기준 비교 → `증가/감소/신규/삭제됨`, `+12.4 GB`/`-3.1 GB` 델타, 증가 큰 순 정렬. 네이티브는 `%LocalAppData%\DiskScope\snapshots\{id}.json`(브리지: `listSnapshots/saveSnapshot/loadSnapshot/deleteSnapshot`), 데모는 `localStorage` + 기본 샘플 스냅샷(`sample-2026-12-02`). |
| 2 | **오래된 파일 탭 + 삭제 안전도** | `web-src/src/safetyHints.js`, `App.jsx(old 탭)`, `core` 검색 `maxMtimeMs`·`ds_get_age_histogram`, `components/TabExtras.jsx(OldExtras)` | `30/90/180/365일+` 미수정 파일 크기순 + 7구간 연령대 분포 막대(`ds_get_age_histogram` — C++ `FlatTree::AgeHistogram`). 삭제 안전도 `안전/주의/보호/사용자 데이터` 배지 + 선택 항목 설명 카드(pagefile/hiberfil/swapfile/WinSxS/SoftwareDistribution/Installer/$Recycle.Bin/CrashDumps/Temp/WSL·Docker vhdx/Windows.old/AppData 캐시 규칙 등). |
| 3 | **고급 검색 문법** | `web-src/src/searchQuery.js`, `web-src/test/searchQuery.test.mjs`, `App.jsx` | 공백 구분 Everything식 필터: `>500MB` `>1GB` `<10MB`, `*.iso` 글로브, `ext:zip`, `age:180d`/`age:1y`, `-Windows` `-path:ProgramData` `-ext:tmp`, 일반 문자열 AND. 순수 파서/매처를 Node 단위 테스트로 검증, 백엔드 `search`(minSize/maxSize/extension/maxMtime) 사전 가지치기 + JS 후필터. |
| 4 | **초고속 중복 파일 탐지** | `web-src/src/App.jsx(dup 탭)`, `components/TabExtras.jsx(DupExtras)`, `src/DiskScope.App/Services/DuplicateFinder.cs`, `web/mock_data.js` | 동일 크기(기본 1MB+, 10/100MB 필터) 파일 그룹화 → 앞 64KB+뒤 64KB SHA-256 부분 해시(네이티브는 실제 파일 I/O 병렬, C++ 검색 후보 경로 사용) → 중복 그룹·회수 가능 용량(데모 6그룹·10.84 GB). 그룹별 **원본 1개 남기고 나머지 일괄 바구니 담기** + 개별 사본 담기. |
| 5 | **논리 vs 할당 크기 토글 + 클라우드 표시** | `core/include/flat_tree.hpp`(`kFlagCloudRecall`/`kFlagOffline`), `ntfs_mft_scanner.cpp`, `win32_fallback_scanner.cpp`(스파스/압축 실제 할당 `GetCompressedFileSizeW`), `scanner_api.h`(`DS_FLAG_*`), `TopBar.jsx`, `App.jsx` | 상단 `논리/할당` 토글 시 목록·정렬·%·차트(선버스트/트리맵 슬라이스 변환)·요약 배지·바구니·Diff 가 일관되게 전환. `☁ 클라우드`(온라인 전용 스텁, 할당 0) / `스파스` / `하드링크 중복` 배지. |
| 6 | **읽기 실패 배너·모달** | `core/src/win32_fallback_scanner.cpp`(스캔 중 건너뛴 폴더 기록), `scan_context.hpp(ScanIssue)`, `scanner_api.h(ds_get_scan_issues)`, `components/IssuesModal.jsx`, `TopBar.jsx` | 권한 오류 등으로 건너뛴 폴더 수를 `ds_get_scan_issues`(최대 200개 저장+전체 수)로 집계 → 상단 `⚠ 읽기 실패 N개 · 상세 보기` → 모달 목록 + 비관리자면 `관리자로 다시 재스캔` 버튼. |
| 7 | **결과 내보내기 (CSV/JSON)** | `web-src/src/exportRows.js`, `TopBar.jsx`(내보내기 메뉴), `MainWindow.xaml.cs(saveExport)`, `ShellActions.cs(WriteTextFile)`, `mock_data.js(saveExport)` | 현재 보이는 목록을 CSV(UTF-8 BOM, CRLF) 또는 JSON으로 저장. 네이티브는 저장 대화상자(`SaveFileDialog`), 데모는 Blob 다운로드. |

## 2. UX 설계 (v4 — 차분한 WizTree형 상하 분할 + 라이트/다크 테마)
- **상단 슬림 바(44px)**: `DiskScope` 브랜드, 드라이브 선택, 즉시 검색(이름↔경로, 고급 문법), `논리 | 할당` 토글, 테마 토글(`prefers-color-scheme` 초기값 + `localStorage` 저장), 내보내기(CSV/JSON) 메뉴, 다시 스캔/관리자 재실행, 스캔·파일 수·총 용량·읽기 실패 배지.
- **밑줄형 탭 바**: `폴더 트리`(기본) · `큰 파일` · `오래된 파일` · `중복 (N)` · `스냅샷` · `앱 (AppData)` · `확장자` + 우측 한 줄 요약(`#listInfo`).
- **상하 분할(목록 56% / 차트 44%)**: 드래그 리사이저(`#splitResizer`, 더블클릭 56% 초기화).
- **WizTree형 제자리 펼침 트리**: `treeModel.js` 가 폴더별 `getChildren` 캐시와 펼침 집합으로 깊이 우선 평탄화(형제끼리 정렬). 6컬럼 `이름`(들여쓰기 가이드선 + `▸/▾` + SVG 아이콘 + 톤다운 배지) · `% 점유`(단일 톤 막대) · `논리 크기` · `할당 크기` · `수정일` · `파일 수`. TanStack Table(정렬) + TanStack Virtual(가상 스크롤). caret/더블클릭/Enter 로 제자리 펼침·접힘.
- **하단 파노라마 차트**: 기본 **Treemap** ↔ **Sunburst** (`d3-hierarchy` + Canvas 2D), 차분한 저채도 팔레트(라이트/다크 각각), 클릭 가능한 차트 브레드크럼·`↑ 상위로`, 더블클릭 확대, 트리/목록과 양방향 선택. 하단 확장자 범례 클릭 → 강조.
- **하단 고정 액션 바**: 담은 항목의 `N개 항목 · X.XX GB 확보 예정`·안전도 배지·칩, `비우기`, 플랫한 `휴지통으로 이동`(확인 → `moveToRecycleBin` → 데모 즉시 갱신 / 네이티브 자동 재스캔).
- **키보드(ncdu 스타일)**: `↑/↓` 이동, `Enter`/`→` 폴더 펼치기(펼쳐진 폴더에서 `→` 첫 자식), `←` 접기/상위, `d`/`Space` 담기/빼기, `Ctrl+F` 검색, `F5` 재스캔, `Esc` 해제.
- **브리지 계약 유지**: `window.chrome.webview.postMessage({id, cmd, payload})` / `{id, ok, data}` / `scanProgress` 이벤트, `getChildren·search·getTreemapSlice·getExtensionStats·getAppDataMap·getNodePath·moveToRecycleBin·restartAsAdmin` 등 기존 C# `MainWindow.xaml.cs` 명령을 그대로 사용. `ScannerCore.dll`이 없거나 브라우저 단독 실행이면 `mock_data.js` 데모 백엔드로 자동 전환.

## 3. 빌드 · 테스트 명령

```bat
rem 전체 빌드 (WebUI esbuild → C++ 코어 → .NET) + 단계별 [TIMING]
run.bat build

rem 빌드 후 실행 / 정리 / 데모(코어 없이)
run.bat
run.bat clean
run.bat demo
```

```bash
# WebUI만 재번들 (web-src/node_modules 필요: 최초 `npm ci`)
cd web-src
npm ci            # 최초 1회 (Node 18+, npm 9+; package-lock.json 고정)
node build.mjs    # web/ 산출물 + [TIMING] esbuild, [SIZE] raw/min/gzip 출력

# 브라우저에서 WebUI 단독 미리보기 (데모 백엔드)
python -m http.server 8080   # web/ 폴더에서 → http://127.0.0.1:8080/index.html

# C++ 코어 (Linux 교차 검증: zig c++ / Windows: MSVC)
cmake -S core -B core/build -A x64 && cmake --build core/build --config Release
ctest --test-dir core/build -C Release --output-on-failure
```

`run.bat build`가 출력하는 `[TIMING]` 라인: `npm ci`(최초), `esbuild`(build.mjs 내부에 파일별 `esbuild app.js/treemap.js/sunburst.js/css`·`esbuild total` 포함), `cmake configure`, `cmake build`, `dotnet build`, `run.bat build total`. PowerShell 호출 오버헤드는 실측 보정한다.

## 4. 실행 환경 · 권한
- 대상: Windows 10 1909+ / 11 x64, .NET 8 SDK, Visual Studio 2022 C++ 빌드 도구, CMake 3.20+, WebView2 Runtime. WebUI 재빌드 시에만 Node.js/npm 필요(없으면 커밋된 `web/` 사용).
- 앱은 `asInvoker`로 실행되며 관리자 권한 없이 Win32 폴백 스캔, 관리자면 `$MFT` 고속 경로. 휴지통 이동은 `Microsoft.VisualBasic.FileIO` 복구 가능 삭제.
- **저장소/권한 주의**: `nssang00/chatgpt-write-test`의 GitHub App 연결에는 `workflows` 권한이 없어 `.github/workflows/diskscope-windows.yml`을 수정·푸시할 수 없다. 워크플로는 그대로 두고 `DiskScope/**` 소스와 `run.bat` 안에서 esbuild·타이밍이 동작하도록 설계했다. 워크플로가 확인하는 필수 산출물(`DiskScope.exe`, `DiskScope.dll`, `ScannerCore.dll`, `assets/appdata_rules.json`, `web/index.html`, `web/app.js`, `web/treemap.js`, `web/sunburst.js`, `web/styles.css`)은 항상 존재해야 한다.
- `web-src/node_modules/`는 `.gitignore`로 제외(커밋·zip 제외). `web-src/package-lock.json`은 커밋한다.
- `src/DiskScope.App/Services/SnapshotStore.cs`(스냅샷 저장소), `Services/DuplicateFinder.cs`(2단계 해시 중복 탐지)는 v3에서 추가됐다. 중복 후보 검색(`SearchCandidatesJson`)은 UI 스레드에서, 실제 해싱은 `Task.Run` 병렬로 수행한다.

## 5. 주요 파일
```
DiskScope/
├─ PROJECT.md / PROGRESS.md / README.md
├─ run.bat                         # WebUI esbuild + C++ 코어 + .NET 빌드/실행, [TIMING] 출력
├─ core/                           # C++20 스캔 코어 (CMake)
├─ src/DiskScope.App/              # .NET 8 WPF + WebView2 호스트, 브리지/ShellActions
├─ web-src/                        # WebUI 소스 (esbuild)
│  ├─ package.json / package-lock.json
│  ├─ build.mjs                    # esbuild 번들 스크립트 → ../web/
│  ├─ index.html                   # 템플릿(부트 스플래시 + mock_data/app.js defer)
│  └─ src/
│     ├─ main.jsx / App.jsx        # 상태·데이터 로딩·키보드·바구니·v3/v4 오케스트레이션
│     ├─ treeModel.js              # v4 제자리 펼침 트리 평탄화·형제 정렬 (순수, node --test)
│     ├─ bridge.js                 # WebView2 postMessage 브리지 + 데모 폴백
│     ├─ format.js                 # v4 라이트/다크 테마 팔레트·포맷·안전도 (차트·목록 공용)
│     ├─ searchQuery.js            # v3 고급 검색 파서/매처 (순수, node --test)
│     ├─ snapshotDiff.js           # v3 스냅샷 빌드·Diff (순수)
│     ├─ safetyHints.js            # v3 삭제 안전도 규칙·설명 (순수)
│     ├─ exportRows.js             # v3 CSV(UTF-8 BOM)/JSON 변환 (순수)
│     ├─ sunburst.js / treemap.js  # d3-hierarchy 레이아웃 + Canvas 2D 렌더러
│     ├─ perf.js                   # 로딩 단계 Performance mark
│     ├─ styles.css                # v4 차분한 플랫 유틸리티 (라이트/다크 CSS 변수)
│     └─ components/               # TopBar, TabBar, ListPanel(TanStack 트리), ChartPanel/ChartCanvas, BasketBar, ScanOverlay, ToastHost, TabExtras(Old/Diff/Dup), IssuesModal
│  └─ test/                        # v3 Node 단위 테스트 (node --test)
└─ web/                            # esbuild 산출물 (커밋됨) + mock_data.js(데모 백엔드)
```
