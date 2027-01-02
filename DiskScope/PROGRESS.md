# DiskScope — PROGRESS.md

최신 갱신: 2027-01-02 (KST) — WebUI v2 (esbuild + React + Baobab/DaisyDisk) 및 CI/로딩 측정 작업.

## 현재 상태 (체크포인트)

### 완료 (Linux 환경에서 실제 검증)
- [x] `web-src/` 신설: React 19 + `@tanstack/react-table` 8 + `@tanstack/react-virtual` 3 + `d3-hierarchy` 3, esbuild 0.28(`build.mjs`).
- [x] 4컬럼 Baobab 테이블(컬러 점·% 막대·크기·파일 수·정렬), 가상 스크롤, AppData 신뢰도/고아 배지.
- [x] 기본 Sunburst(`d3.partition`) ↔ Treemap(`d3.treemap`) 토글, Canvas 2D 렌더, 호버 툴팁, 양방향 하이라이트, 더블클릭 줌, 중앙 원 상위 이동.
- [x] 탭 4종(`폴더 트리`/`큰 파일`/`앱(AppData)`/`확장자`) + 즉시 검색(이름/경로) + 브레드크럼.
- [x] ncdu식 키보드: ↑↓, Enter/→, ←/Backspace, d/Space 바구니, Ctrl+F, F5, Esc.
- [x] 하단 DaisyDisk 바구니: 확보 예정 용량/안전도, 개별 제외, 비우기, 휴지통 이동(확인 → `moveToRecycleBin` → 데모 갱신/네이티브 재스캔).
- [x] 기존 WebView2 브리지 계약 100% 유지 — 가짜 `chrome.webview` 호스트로 네이티브 경로(`mode:native`, 관리자 버튼, 스캔 진행률) 확인, 콘솔 오류 0.
- [x] 데모(mock_data.js) 자동 폴백, 콘솔/페이지 오류 0.
- [x] `web/` 산출물 커밋 대상 생성(필수 5파일: `index.html`, `app.js`, `treemap.js`, `sunburst.js`, `styles.css` + 기존 `mock_data.js`).
- [x] `run.bat`: `build_web`(Node/npm 있으면 `npm ci` + `node web-src/build.mjs`, 없으면 커밋된 산출물 사용), `[TIMING] npm ci / esbuild / cmake configure / cmake build / dotnet build / run.bat build total` 출력, PowerShell 오버헤드 보정.
- [x] Playwright(Chromium 2560×1440) 로딩/렌더 시간 측정 + 상호작용 시나리오(키보드·탭·검색·차트·바구니·휴지통) 통과.
- [x] 미리보기 스크린샷: `downloads/diskscope-v2-sunburst.png`(바구니 담은 기본 Sunburst), `downloads/diskscope-v2-treemap.png`(Treemap 토글).
- [x] `downloads/DiskScope-src.zip` 갱신(node_modules 제외, `DiskScope/` 프리픽스, testzip 통과).

### 검증 대기 / 미검증 (Linux 제작 환경 한계)
- [x] **GitHub Actions `windows-latest`** 실행 **#53253583603 (success)**: `run.bat build` 안 `npm ci`(15.0 s, 10 packages) + esbuild(Windows, `app.js` 68 ms·총 161.5 ms) → cmake(기본 제너레이터 2.0 s + 빌드 8.4 s) → ctest 2/2 통과 → dotnet build(1.25 s) → 산출물 검증(필수 5파일 + `DiskScope.exe/DiskScope.dll/ScannerCore.dll/assets`)·아티팩트 업로드 성공. `run.bat build total 31,386 ms`, 실행 전체 약 2분 2초(잡 1분 57초, `Verify run.bat build from clean tree` 37초).
- [ ] 실제 Windows 10/11에서 WPF + WebView2 (`diskscope.local`) 렌더링·입력(휠/포인터/키보드), `confirm` 대화상자, `ShellActions.MoveToRecycleBin` 실파일 이동.
- [x] Windows에서의 `run.bat` 배치 타이밍(PowerShell `TimeOfDay` 파싱, `%ERRORLEVEL%` 처리) — CI에서 정상 동작 확인(`run.bat build total 31,386 ms`).
- [x] Playwright 로딩 계측(중앙값 3회): DOMContentLoaded 43.3 ms · load 43.8 ms · FCP 160 ms · React 마운트 96.5 ms · Sunburst 첫 렌더 1,659.4 ms(데모 스캔 1,500 ms 포함) · Treemap 전환 7.9 ms.
- [ ] `ScannerCore.dll` 실제 `$MFT` 스캔 결과와 새 UI의 큰 트리(수십만 노드) 렌더 성능.

### 알려진 제약 / 참고
- `@tanstack/react-table`은 API 안정성을 위해 v8.21.3 고정(v9는 차기 검토).
- 차트 레이아웃은 뷰 전환 시 백엔드 재호출 없이 캐시된 두 슬라이스(Sunburst depth 5 / Treemap depth 6)를 즉시 사용한다.
- `web-src/node_modules`는 저장소·zip에 포함하지 않는다. CI는 `npm ci`로 설치(lockfile v3, `@esbuild/win32-x64` 포함 확인).
- 앱 번들은 React+TanStack+d3 포함 min 372 KB / gzip 114 KB 수준.

## 다음 작업 후보
1. 실제 Windows 데스크톱(WebView2 런타임)에서의 대형 트리 드로잉 성능·입력 반응 측정 및 필요 시 가상화/디바운스 튜닝.
2. 휴지통 이동 후 네이티브 재스캔 UX(진행률 오버레이 유지 시간) 다듬기.
3. `usn_watcher` 실시간 변경을 새 UI의 `dataRev` 갱신에 연결(선택).
4. 확장자 탭에서 확장자별 큰 파일 드릴다운, 바구니 CSV/경로 복사 재도입 검토.
