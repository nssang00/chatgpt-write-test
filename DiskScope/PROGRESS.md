# DiskScope — PROGRESS.md

최신 갱신: 2027-01-02 (KST) — **v4 WizTree형 상하 분할 UI 개편 구현·로컬 검증·Windows CI 그린**.

## 현재 상태 (체크포인트)

### v4 — 이번 라운드에서 완료 (Linux 환경에서 실제 검증)
- [x] **차분한 플랫 유틸리티 디자인(라이트/다크)**: 승인 시안 `downloads/layout-calm-light.png`·`layout-calm-dark.png` 톤 그대로 — 네온/글로우/그라데이션/원색 배지 제거, 얇은 단색 테두리(`#d6d9df`/`#313640`), 플랫 서피스(`#ffffff`/`#1f2228`, 배경 `#f3f4f6`/`#181a1f`), 낮은 채도의 파스텔/슬레이트 트리맵·선버스트 팔레트(`format.js` `THEME_PAL`), 단일 톤 `% 점유` 막대, 작은 SVG 폴더/파일 아이콘, 톤다운 안전도 배지(안전/주의/보호/AppData).
- [x] **상단 슬림 바(44px)**: `DiskScope` 브랜드, 드라이브 선택(`C: · 292 GB`), 검색창(고급 문법·이름/경로 토글 유지), `논리 | 할당` 토글, 테마 토글(`#themeToggle`), `내보내기` 버튼, 다시 스캔/관리자 재실행, 스캔 시간·파일 수·총 용량·읽기 실패 배지.
- [x] **밑줄형 탭 바**: `폴더 트리`·`큰 파일`·`오래된 파일`·`중복 (N)`·`스냅샷`·`앱 (AppData)`·`확장자` + 우측 `#listInfo` 요약 한 줄.
- [x] **테마 토글**: `prefers-color-scheme` 초기값, 사용자 선택 `localStorage['diskscope.theme.v1']` 저장, `html[data-theme]` + CSS 변수 전환, `index.html` 인라인 스크립트로 첫 페인트 전 테마 적용. Canvas 차트도 `getPalette(theme)` 로 라이트/다크 재드로잉.
- [x] **상하 분할 레이아웃**: 목록 상단 **56%** / 차트 하단 **44%** (드래그 리사이저 `#splitResizer`, 더블클릭 56% 초기화, 25–80% 제한).
- [x] **WizTree형 제자리 `▸/▾` 계층 트리 테이블**: `treeModel.js`(순수 평탄화 — 폴더별 `getChildren` 캐시 + 펼침 집합 + **형제끼리 정렬**, 순환 방어, 로딩 표시) + `ListPanel.jsx`(TanStack Table + Virtual 유지). 컬럼 `이름`(들여쓰기 가이드선 + `▸/▾` + SVG 아이콘 + 배지) · `% 점유`(얇은 막대+숫자) · `논리 크기` · `할당 크기` · `수정일` · `파일 수`. caret 클릭/행 더블클릭/`Enter` 로 제자리 펼침·접힘, `→` 첫 자식 이동, `←` 접기. 차트에서 선택한 노드가 접혀 있으면 조상 폴더를 자동으로 펼쳐 드러냄.
- [x] **하단 파노라마 차트**: 기본 **Treemap** ↔ **Sunburst** 토글(시안처럼 Treemap 활성), d3-hierarchy + Canvas 2D, 차분한 팔레트·플랫 라벨·얇은 테두리. 차트 헤더에 클릭 가능한 브레드크럼(`path`)과 `↑ 상위로`, 하단 확장자 범례 유지. 차트 더블클릭 확대·브레드크럼/상위로 복귀, 트리↔차트 양방향 선택 연동.
- [x] **하단 고정 액션 바**: 항상 표시(빈 상태 안내), 담은 항목 수·확보 예정 용량·안전도 배지·칩·`비우기`·플랫한 `휴지통으로 이동` 버튼.
- [x] **v3 기능 전부 유지**: 스냅샷 저장/비교(Diff), 오래된 파일 필터+안전도 카드, 고급 검색, 중복 찾기(`원본 남기고 담기`), 논리/할당 토글+클라우드 스텁, 읽기 실패 배너/모달, CSV/JSON 내보내기, AppData 앱 매핑, esbuild→`web/` 경로. `.github/workflows/diskscope-windows.yml` 무변경.
- [x] Node 단위 테스트 `web-src/test/` **35/35 통과** (`treeModel` 신규 12 포함 — 펼침/접힘·형제 정렬·로딩·순환 방어·루트 합성 — 기존 23 유지).
- [x] WebUI esbuild 재빌드: `app.js` 430.4 KB min / 131.8 KB gz (raw 1,153,548 B), `styles.css` 28.0 KB min / 5.7 KB gz, `esbuild total` 약 250–270 ms.
- [x] Playwright(Chromium 2560×1440) v4 시나리오 **90/90 통과**, 콘솔·페이지 오류 0: 초기 로드·6컬럼·상하 분할 비율(55.7%)·리사이저 드래그/초기화·0·2·3·4단계 제자리 펼침/접힘·더블클릭/Enter/←·형제 정렬(이름/점유/수정일)·테마 토글/localStorage/prefers-color-scheme·고급 검색 4종·논리/할당·클라우드 스텁·읽기 실패 모달·오래된 파일/안전도·중복 6그룹/일괄·개별 담기/필터·스냅샷 Diff 저장/전환/삭제·AppData 펼침·확장자 강조·큰 파일·CSV/JSON 내보내기·Treemap/Sunburst 전환 측정·차트 더블클릭 확대/브레드크럼 복귀·휴지통 이동 후 통계·중복·트리 갱신.
- [x] 가짜 `chrome.webview` 네이티브 호스트 검증 **PASS**, 콘솔 오류 0: 네이티브 모드·관리자 버튼, 트리 펼침(`getChildren` parent), 테마 토글, v3 명령(`getScanIssues/getAgeHistogram/findDuplicates/listSnapshots/loadSnapshot/saveExport`) 모두 확인.
- [x] 로딩/전환 계측(3회 중앙값, 2560×1440): DOMContentLoaded 34.8 ms · FCP 28 ms · React 마운트 66.5 ms · 데이터 준비 1,607.9 ms · 트리 행 준비 1,624.6 ms · Treemap 첫 렌더 1,632.6 ms(데모 1,500 ms 스캔 포함) · Sunburst 전환 4.3 ms · Treemap 복귀 전환 4.5 ms · Users 폴더 펼침 53.0 ms · 탭 준비: 오래된 파일 87.1 ms, 중복 +141.4 ms, 스냅샷 Diff +520.2 ms.
- [x] 새 스크린샷: `downloads/diskscope-v4-light.png`, `downloads/diskscope-v4-dark.png` (1440×900, DPR 2 — 계층 펼침·바구니 2개·선택 행 포함).

### 검증 대기 / Windows 실기 미검증 (Linux 제작 환경 한계)
- [x] **GitHub Actions `windows-latest` 실행 #53270605232 (success, 2027-01-02 08:11:57Z→08:13:45Z, 전체 약 1분 48초 / 잡 1분 43초)** — 커밋 `274896c`:
  - C++ MSVC Release 빌드 성공(`ScannerCore.dll` 174,592 B), `ctest` 2/2 통과: `flat_tree_unit` **165/165** (`결과: 통과 165, 실패 0`) · `c_api_smoke_windows` **24/24** (`passed=24 failed=0`).
  - `dotnet restore` 4.05 s · `dotnet build (Release, x64)` 9 s, **0 Error(s)** / 2 Warning(s)(기존 `MainWindow.xaml.cs` 미대기 호출 경고) — C# 변경 없음.
  - `run.bat build` 클린 트리 검증 성공: `[TIMING] npm ci 8,374 ms` · `esbuild 281 ms`(내부 `esbuild total 212.4 ms`: app.js 92.2, treemap.js 8.1, sunburst.js 6.5, css 8, html 1.1) · `cmake configure 4 ms`(실패 후 폴백) `cmake configure (fallback) 2,245 ms` · `cmake build 12,006 ms` · `dotnet build 1,734 ms` · **`run.bat build total 29,616 ms`**.
  - 산출물 검증·아티팩트 업로드 성공(`DiskScope.exe` 153,088 B, `web/app.js` 440,773 B, `web/styles.css` 28,004 B, `web/index.html` 1,149 B, `web/treemap.js` 12,677 B, `web/sunburst.js` 12,202 B, `appdata_rules.json` 15,643 B; 아티팩트 7,546,938 B, ID 18454622889).
  - 실행 URL: https://github.com/nssang00/chatgpt-write-test/actions/runs/53270605232
- [ ] Windows 10/11에서 WPF + WebView2(`diskscope.local`) 렌더링·글꼴·입력·`confirm` 대화상자·휴지통 실이동.
- [ ] Windows 실기에서 v3/v4 네이티브 경로: `getChildren(parent)` 트리 펼침의 대용량 폴더 응답성, `SnapshotStore` 파일 저장/목록/삭제, `DuplicateFinder` 실제 파일 부분 해시, `getScanIssues`/`getAgeHistogram`, `SaveFileDialog` 내보내기, Win32 폴백 스파스/클라우드 속성.
- [ ] `ScannerCore.dll` 실제 대용량 `$MFT` 스캔에서 `ds_get_age_histogram`/`ds_get_scan_issues` 응답 시간.
- [ ] 하드링크 중복(`kFlagHardlinkDuplicate`) 실제 계수(스캐너 파일당 1노드 — 코어 플래그·배지·합산 제외만 구현).
- [ ] Windows WebView2에서 `localStorage` 테마 유지 및 첫 페인트 전 테마 적용 확인.

### v3 (이전 라운드 — 로컬·Windows CI #53256775037 그린)
- [x] 스냅샷 저장·비교(Diff), 오래된 파일+삭제 안전도, 고급 검색 문법, 중복 파일 탐지, 논리/할당 토글+클라우드 스텁, 읽기 실패 배너/모달, CSV/JSON 내보내기.
- [x] C++ 테스트 165 + 24 통과, Node 23/23, Playwright v3 58/58, CI `run.bat build total 29,152 ms`·아티팩트 업로드 성공.
- [x] `downloads/DiskScope-src.zip`(node_modules 제외, `DiskScope/` 프리픽스).

## 알려진 제약 / 참고
- `@tanstack/react-table` v8.21.3, `@tanstack/react-virtual` 3 고정. 차트 레이아웃은 캐시된 두 슬라이스(Sunburst depth 5 / Treemap depth 6) 사용.
- 트리 탭은 폴더를 펼칠 때마다 `getChildren(parent, 0, 3000, 0)` 을 1회 호출해 캐시한다(검색 중에는 기존처럼 전체 검색 결과 평면 목록).
- `web-src/node_modules`는 저장소·zip 미포함(CI는 `npm ci`, lockfile v3).
- `ds_get_scan_issues`는 최대 200개 경로만 저장하고 전체 수(`total`)는 별도로 센다.
- 앱 번들 430 KB min / 131.8 KB gz (React+TanStack+d3+v3/v4 로직 포함).
- 데모 스냅샷은 `localStorage` 키 `diskscope.snapshots.v1`, 테마 선택은 `diskscope.theme.v1` 에 저장.
- 데모 스냅샷 샘플(`sample-2026-12-02`)은 삭제 불가.

## 다음 작업 후보
1. Windows 실기에서 v4 제자리 트리(대용량 폴더 펼침)·테마·차트 렌더 검증 및 폴더 자식 페이지네이션(3000개 초과) 대응.
2. `kFlagHardlinkDuplicate` 실제 계수(MFT $FILE_NAME 참조 수/파일 ID 세션) 구현.
3. `usn_watcher` 실시간 변경을 `dataRev` 갱신·트리/스냅샷 비교에 연결.
4. 스냅샷 자동 주기 저장(스케줄) 및 Diff CSV 내보내기 프리셋.
