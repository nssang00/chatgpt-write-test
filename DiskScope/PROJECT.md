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

## 2. UX 설계 (Baobab + DaisyDisk 하이브리드)
- **기본 뷰**: Baobab식 미니멀 4컬럼 테이블 — `폴더/이름`(차트와 1:1 컬러 점 + AppData 신뢰도/고아 배지) · `%`(막대+수치) · `크기` · `파일 수`. TanStack Table(정렬·헤더) + TanStack Virtual(가상 스크롤) 사용.
- **우측 차트**: 기본 **Sunburst**(d3 `partition()`), 토글로 **Treemap**(d3 `treemap()`/Squarified). 레이아웃은 d3-hierarchy, 그리기는 고속 Canvas 2D. 양방향 연동(호버/선택 하이라이트, 더블클릭 줌인, 중앙 원 클릭 상위 이동).
- **탭**: `폴더 트리`(기본) · `큰 파일` · `앱(AppData)` · `확장자` + 즉시 검색(이름/경로) + 브레드크럼.
- **키보드(ncdu 스타일)**: `↑/↓` 이동, `Enter`/`→` 하위 진입(또는 그룹 펼치기·확장자 강조), `←`/`Backspace` 상위 이동, `d`/`Space` 삭제 바구니 담기/빼기, `Ctrl+F` 검색, `F5` 재스캔, `Esc` 해제/상위.
- **하단 DaisyDisk 바구니**: 담은 항목의 `N개 항목 · X.XX GB 확보 예정`·안전도 배지 확인, 칩별 개별 제외, `비우기`, `휴지통으로 이동`(확인 대화상자 → `moveToRecycleBin` 브리지 → 데모는 즉시 갱신, 네이티브는 자동 재스캔).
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
│     ├─ main.jsx / App.jsx        # 상태·데이터 로딩·키보드·바구니 오케스트레이션
│     ├─ bridge.js                 # WebView2 postMessage 브리지 + 데모 폴백
│     ├─ format.js                 # 팔레트/포맷/안전도 (차트·목록 공용)
│     ├─ sunburst.js / treemap.js  # d3-hierarchy 레이아웃 + Canvas 2D 렌더러
│     ├─ perf.js                   # 로딩 단계 Performance mark
│     ├─ styles.css                # 모던 다크 데스크톱 톤
│     └─ components/               # TopBar, ListPanel(TanStack), ChartPanel/ChartCanvas, BasketBar, ScanOverlay, ToastHost
└─ web/                            # esbuild 산출물 (커밋됨) + mock_data.js(데모 백엔드)
```
