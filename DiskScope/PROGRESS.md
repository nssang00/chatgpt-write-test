# DiskScope — PROGRESS.md

최신 갱신: 2027-01-02 (KST) — **v3 차별화 기능 7종 전체 구현·로컬 검증·CI 그린**.

## 현재 상태 (체크포인트)

### v3 — 이번 라운드에서 완료 (Linux 환경에서 실제 검증)
- [x] **1. 스냅샷 저장·비교(Diff)**: `snapshotDiff.js`(순수) + `스냅샷` 탭(`DiffExtras`)·기준 선택·저장/삭제·순변화/증가/감소/신규/삭제 요약·증가 큰 순 정렬·`+X GB`/`-X GB` 델타. Native `SnapshotStore.cs`(`%LocalAppData%\DiskScope\snapshots\`, 브리지 `listSnapshots/saveSnapshot/loadSnapshot/deleteSnapshot`), Demo `localStorage` + 기본 샘플 스냅샷(`sample-2026-12-02`, 421항목, 변동 110건).
- [x] **2. 오래된 파일 탭 + 삭제 안전도**: `30/90/180/365일+` 필터, 7구간 연령대 분포 막대(코어 `FlatTree::AgeHistogram` + `ds_get_age_histogram`, 데모 동일 모양), `safetyHints.js` 규칙(시스템 15종 + AppData 캐시/개발/IDE/UWP + 클라우드/스파스, `안전/주의/보호/사용자 데이터`) → 행 배지 + 선택 항목 설명 카드.
- [x] **3. 고급 검색 문법**: `searchQuery.js` — `>500MB`/`<10MB`, `*.iso`/`report_*.pdf`, `ext:zip,7z`, `age:180d`/`age:1y`, `-Windows`/`-path:ProgramData`/`-ext:tmp`, 따옴표 구문, 텍스트 AND. C ABI `DsSearchQuery.maxMtimeMs` 추가로 나이 필터를 코어에서 사전 처리.
- [x] **4. 중복 파일 탐지**: `중복` 탭 — 1MB/10MB/100MB 필터, 동일 크기 → 앞·뒤 64KB SHA-256 부분 해시(데모는 내용 ID 결정적 해시), 그룹 6개·회수 10.84GB, `원본 남기고 담기` 일괄 바구니 + 개별 사본 담기, 휴지통 이동 후 그룹 재계산. Native `DuplicateFinder.cs`(C++ 검색 후보 → `Task.Run` 병렬 실제 파일 해시).
- [x] **5. 논리/할당 토글 + 클라우드 배지**: 상단 `논리/할당` 토글이 목록·정렬·%·차트 슬라이스·요약 배지·바구니·Diff 에 일관 적용(데모 총 논리 288 GB ↔ 할당 279 GB). 코어 `kFlagCloudRecall/kFlagOffline`($MFT `$FILE_NAME` RECALL_ON_DATA_ACCESS/OPEN/OFFLINE, Win32 속성), 스파스/압축 실제 할당(Win32 `GetCompressedFileSizeW`). `☁ 클라우드`/`스파스`/`하드링크 중복` 배지.
- [x] **6. 읽기 실패 배너·모달**: Win32 폴백 스캐너가 권한 오류 등 건너뛴 폴더를 `ScanIssue`로 기록(최대 200개+전체 수) → `ds_get_scan_issues` → `⚠ 읽기 실패 N개 · 상세 보기` → 모달 목록 + 비관리자 `관리자로 다시 스캔` 버튼. 실패 시 `getVolumeStats.issues` 필드.
- [x] **7. 내보내기 CSV/JSON**: `exportRows.js`(UTF-8 BOM CSV·JSON·파일명) + `TopBar` 내보내기 메뉴 → Native `saveExport`(SaveFileDialog→`WriteTextFile`), Demo Blob 다운로드. CSV 16.5KB·JSON 40.9KB(110행 Diff 기준) 생성 확인.
- [x] Node 단위 테스트 `web-src/test/` **23/23 통과**: `searchQuery`(8), `snapshotDiff`(5), `safetyHints`(6), `exportRows`(4).
- [x] C++ 테스트 **165 + 23 통과**: `test_flat_tree`(신규 `TestAllocCloudFlags`, `TestSearchMaxMtime`, `TestAgeHistogram` 포함 165), `test_c_api_smoke`(신규 `ds_get_scan_issues`·`ds_get_age_histogram`·`issues` 필드 23).
- [x] WebUI esbuild 재빌드: `app.js` 421.3 KB min / 128.6 KB gz (raw 1,134,984 B), `styles.css` 27.0 KB min / 5.8 KB gz, `esbuild total` 약 290–360 ms.
- [x] Playwright(Chromium 2560×1440) **58/58 통과**, 콘솔·페이지 오류 0: 초기 로드·7탭·읽기 실패 배지/모달·오래된 파일 필터/연령대 막대/안전도 카드(보호 pagefile)·고급 검색 5종·논리/할당 전환·클라우드 0B/4.20GB·중복 6그룹/회수 10.84GB/일괄·개별 담기/필터·스냅샷 샘플 비교/저장/전환/삭제·CSV/JSON 내보내기·중복 사본 휴지통 이동 후 재계산·콘솔 오류 0.
- [x] 가짜 `chrome.webview` 네이티브 호스트로 v3 경로(`getScanIssues/getAgeHistogram/listSnapshots/loadSnapshot/findDuplicates/saveExport`) 검증 **PASS**, 콘솔 오류 0.
- [x] 로딩/전환 계측(3회 중앙값): DOMContentLoaded 33.7 ms(이전 43.3) · FCP 56 ms(이전 160) · React 마운트 70.7 ms(이전 96.5) · Sunburst 첫 렌더 1,633.9 ms(이전 1,659.4, 데모 1,500 ms 스캔 포함) · Treemap 전환 9.2 ms(이전 7.9) · 탭 준비: 오래된 파일 72.7 ms, 중복 +65.5 ms, 스냅샷 Diff +380 ms.
- [x] 새 미리보기 스크린샷: `downloads/diskscope-v3-diff-age.png`(오래된 파일 탭 + 연령대 분포 + 보호 pagefile 안전도 카드 + 배지), `downloads/diskscope-v3-duplicates.png`(중복 탭 그룹·원본/사본·바구니 2개).

### v2에서 이어지는 완료 항목 (Linux 검증)
- [x] `web-src/` React 19 + `@tanstack/react-table` 8 + `@tanstack/react-virtual` 3 + `d3-hierarchy` 3, esbuild 0.28(`build.mjs`), Vite 미사용.
- [x] 4컬럼 Baobab 테이블(가상 스크롤), Sunburst↔Treemap Canvas 2D, 브레드크럼, ncdu 키보드, 하단 DaisyDisk 바구니·휴지통 이동.
- [x] `run.bat` `[TIMING]` 출력(Windows CI에서 `run.bat build total 31,386 ms` 확인 — #53253583603, #53253889794).
- [x] `downloads/DiskScope-src.zip` 갱신(node_modules 제외, `DiskScope/` 프리픽스, testzip OK).

### 검증 대기 / Windows 실기 미검증 (Linux 제작 환경 한계)
- [x] **GitHub Actions `windows-latest` 실행 #53256775037 (success, 2027-01-02 05:54:19Z→05:56:05Z, 전체 약 1분 46초 / 잡 1분 43초)** — 커밋 `29e580e`:
  - C++ MSVC Release 빌드 성공(`ScannerCore.dll` 174,592 B), `ctest` 2/2 통과: `flat_tree_unit` **165/165** · `c_api_smoke_windows` **24/24**.
  - `dotnet restore` 12 s · `dotnet build (Release, x64)` 9 s, **0 Error(s)** — v3 C#(`NativeScanner` 신규 P/Invoke·`SnapshotStore`·`DuplicateFinder`·`MainWindow` 신규 명령·`ShellActions.WriteTextFile`) 포함 컴파일 성공.
  - `run.bat build` 클린 트리 검증 성공: `[TIMING] npm ci 9,116 ms` · `esbuild 320 ms`(내부 `esbuild total 221.2 ms`, app.js 98.7 ms) · `cmake configure 32 ms`(실패 후 폴백) `cmake configure (fallback) 2,132 ms` · `cmake build 11,129 ms` · `dotnet build 1,720 ms` · **`run.bat build total 29,152 ms`**.
  - 산출물 검증·아티팩트 업로드 성공(`DiskScope.exe` 153,088 B, `web/app.js` 431,434 B, 필수 9파일).
  - 참고: 최초 v3 실행 #53256664463은 Windows 전용 스모크 테스트의 해제 후 접근(use-after-free) 1건으로 실패 → 테스트만 수정(`29e580e`) 후 통과.
- [ ] Windows 10/11에서 WPF + WebView2(`diskscope.local`) 렌더링·입력·`confirm` 대화상자·휴지통 실이동.
- [ ] Windows 실기에서 v3 네이티브 경로: `SnapshotStore` 파일 저장/목록/삭제, `DuplicateFinder` 실제 파일 부분 해시(이번에 C# 컴파일만 CI에서 확인), `getScanIssues`/`getAgeHistogram`, `SaveFileDialog` 내보내기, Win32 폴백의 스파스 할당 `GetCompressedFileSizeW`·클라우드 속성 비트, `$MFT` 경로의 클라우드 스텁 플래그.
- [ ] `ScannerCore.dll` 실제 대용량 `$MFT` 스캔에서 `ds_get_age_histogram`/`ds_get_scan_issues` 응답 시간.
- [ ] 하드링크 중복(`kFlagHardlinkDuplicate`)은 코어 플래그·배지·합산 제외는 구현돼 있으나, 스캐너가 실제로 세는 단계는 아직 미구현(Win32/MFT 모두 파일당 1노드).

## 알려진 제약 / 참고
- `@tanstack/react-table` v8.21.3 고정. 차트 레이아웃은 캐시된 두 슬라이스(Sunburst depth 5 / Treemap depth 6) 사용.
- `web-src/node_modules`는 저장소·zip 미포함(CI는 `npm ci`, lockfile v3).
- `ds_get_scan_issues`는 최대 200개 경로만 저장하고 전체 수(`total`)는 별도로 센다.
- 앱 번들 421 KB min / 128.6 KB gz (React+TanStack+d3+v3 로직 포함).
- 데모 스냅샷은 `localStorage` 키 `diskscope.snapshots.v1` 에 저장. 샘플 스냅샷은 삭제 불가.

## 다음 작업 후보
1. Windows 실기에서 v3 네이티브 기능(스냅샷/중복/내보내기/읽기 실패) 실파일 검증 및 대용량 트리 반응 튜닝.
2. `kFlagHardlinkDuplicate` 실제 계수(MFT $FILE_NAME 참조 수/파일 ID 세션) 구현.
3. `usn_watcher` 실시간 변경을 `dataRev` 갱신·스냅샷 비교에 연결.
4. 스냅샷 자동 주기 저장(스케줄) 및 Diff CSV 내보내기 프리셋.
