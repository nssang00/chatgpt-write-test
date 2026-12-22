# VAL DASH Handoff — 2026-12-13 (KST)

## 상태
- 작업 브랜치: feat/valdash-android-login-probe-20261124
- PR: https://github.com/nssang00/chatgpt-write-test/pull/46
- 마지막 앱 소스 커밋: 0f82e2bd101de98e8c835938f4ff82dd566aa0b3 (v1.3.6, versionCode 11)
- 빌드/단위 테스트 성공: https://github.com/nssang00/chatgpt-write-test/actions/runs/48943217063
- 개인 상점 실기기 조회: 실패. 2026-12-13 사용자 화면에서 STOREFRONT / HTTP_ERROR / INVALID_HEADERS (400), 서버가 명시한 헤더 확인되지 않음, PUBLIC_CLIENT_VERSION=release-13.11-shipping-8-6022148.
- 이전 v1.3.3~v1.3.5에서도 동일 오류. OkHttp 전환으로 해결되지 않음.

## 확인된 사실과 한계
- 오류 단계에 도달했다는 것은 코드상 앞선 계정, Entitlements, 공개 버전 조회와 로컬 형식 검사가 완료되었음을 뜻한다. 서버의 토큰 권한, 플랫폼 및 버전 허용 여부는 입증하지 않는다.
- 2026-12-13 공개 버전 API(https://valorant-api.com/v1/version)는 사용자 화면과 동일한 값을 반환했다. 실제 KR 서버 요구 버전과의 일치는 미확인.
- v1.3.6 SafeHeaderDiagnostic은 제한된 JSON 키와 허용 목록만 검사한다. NOT_PROVIDED는 파서가 이름을 확인하지 못했다는 뜻이지, 서버 원문에 상세 정보가 전혀 없다는 증거가 아니다.
- 첨부 GO VAL 구버전 DEX 9개의 문자열 검사에서 classes6/7/9에 플랫폼 및 버전 헤더 명칭, classes2/3/4에 getStorefront, classes5에 riotClientVersionAtAuth 문자열 확인. 이것은 실제 네트워크 전송 또는 서버 승인 증거가 아니다.
- GO VAL 공식 업데이트 페이지(https://www.yeestudio.co.kr/updates/)는 2026-12-12 v5.9.74 프로덕션을 표시. 기존 DEX는 구버전이며 최신 실제 요청 동작은 미검증.
- 개발사 공식 홈페이지(https://yeestudio.co.kr/ProjectAWeb/)는 Riot 제품 등록 심사 중이라고 명시.
- Riot 공식 문서(https://developer.riotgames.com/docs/valorant)는 온라인 상점 추적을 미승인 사례로 명시하고 공식 RSO에 Production API Key를 요구한다. 승인된 상점 조회 API/헤더 규격 미확인.

## 다음 검증 및 중단 조건
1. 같은 계정 및 같은 지역에서 최신 GO VAL과 공식 게임 클라이언트의 개인 상점이 정상인지 사용자가 확인. 비밀번호, 쿠키, 토큰, 인증 URL을 전달하지 않는다.
2. 두 앱의 정상/실패 여부, GO VAL 앱 버전, 테스트 시각만 기록. GO VAL 성공만으로 VAL DASH의 특정 헤더 문제를 확정하지 않는다.
3. 공식적으로 허용된 접근 방식이나 서버 측의 구체적 오류 근거가 확보되기 전에는 동일한 요청을 반복하는 진단 APK나 다른 클라이언트의 식별값을 복제하는 변경을 만들지 않는다.
4. 공개 스킨 도감과 로컬 관심 목록 등 독립 기능은 유지한다. 개인 상점 성공을 표시하지 않는다.

이 문서는 이전 세션의 실기기 결과와 현재 검토 내용을 재개하기 위한 기록이다. 이번 커밋에는 앱 코드 변경이나 새 APK가 없다.

## v1.3.7 변경 (2026-12-13)
- 사용자 요청에 따라 앱 안전성 수정판 작성: versionCode 12. 400 INVALID_HEADERS/401/403 시 인증 메모리 폐기, 동일 세션 재조회 차단, 진단 보존, 조회 중복 차단 및 서브프레임 리디렉션 제한.
- 기존 플랫폼, 인증 요청 및 상점 요청 값 유지. 서버 거부 해결 근거는 확보되지 않았으며 새 실기기 테스트는 미실시. CI 결과는 해당 커밋의 Actions에서 확인.

## v1.3.8 변경 (2026-12-14)
- 사용자 제공 GO_VAL_DEX_only.zip의 9개 DEX에서 헤더 문자열 및 ValorantAccount.riotClientVersionAtAuth 필드 재확인. 구버전 DEX의 PC/Windows 식별 문자열 존재는 확인했으나 실제 요청에서의 사용 및 서버 수락 여부는 미확인.
- v1.3.7 실기기에서도 INVALID_HEADERS (400) 재현. 앱 세션 종료 안내 확인.
- 계정별 불변 AccountSession 모델과 공개 버전 관측 이력 추가(versionCode 13). 기존 실제 요청, 플랫폼/UA, 토큰 권한 및 인증 방식은 그대로 유지. 새 빌드 및 단위 테스트 상태는 해당 커밋 Actions로 확인. 서버 오류 해결판은 아님.

## v1.3.9 (2026-12-15)
- v1.3.8 실기기에서도 INVALID_HEADERS (400). GO VAL과 VAL DASH PCAP 원본 및 DEX ZIP에서 Geo 호스트 문자열 존재 여부를 재확인. 두 캡처 모두 KR 게임 서버 문자열 포함. Geo 요청/응답 및 오류와의 인과관계는 미확인.
- 선택 shard 고정 및 userinfo의 선택적 region 관측값 분리, 지역 관련 안전 진단 및 합성 테스트 추가. versionCode 14. 새 Geo 요청이나 플랫폼/인증 변경 없음. 실제 개인 상점 해결 여부 미검증이며 근본 해결로 간주하지 않음.

## 2026-12-15 — v1.3.9 실기기 및 요청 검증
- 사용자 화면: STOREFRONT / HTTP_ERROR / INVALID_HEADERS (400), 공개 버전 release-13.11-shipping-8-6022148, shard kr, 계정 응답 지역 미제공, Geo 검증 미수행.
- 실제 요청 생성 코드의 동작 보존 분리와 로컬 합성 요청 테스트 추가. 기존 제한된 오류 파서는 잘린/미지원 구조와 헤더 정보 부재를 구분하지 못하는 것을 합성 테스트로 기록. 실제 서버 응답 내용 및 서버 승인 조건은 미확인.
- 새 앱 버전 또는 사용자 재설치 요청 없음. CI 결과는 해당 커밋 Actions로 확인. 원인 가설을 검증할 새로운 서버 측 근거 없이 재빌드 반복하지 않음.

## v1.4.0 (2026-12-15)
- 사용자 요청으로 오류 관측 개선 APK 제작. versionCode 15. 응답 절단 여부, 제한된 JSON 분석 상태, 메시지 필드 존재 여부를 안전한 코드로 표시. 실제 서버의 거부 원인과 개인 상점 성공은 미확인. 실제 요청 변경 없음. CI 결과는 해당 Actions에서 확인.

## v1.4.1 (2026-12-18)
- v1.4.0 실기기에서 JSON 파싱 성공, NO_RECOGNIZED_HEADER_FIELDS, 메시지 필드 존재. 최종 종합 디버그 버전 요청으로 Download/VALDASH에 제한된 진단 TXT 저장 기능 및 수동 내보내기 추가. versionCode 16.
- 서버 오류 메시지는 허용 어휘만 기록하며 그 외는 마스킹. 실제 요청 변경 없음. CI 및 실기기 검증은 별도. 로그에서 새로운 직접 근거가 나오지 않으면 동일 요청의 APK 반복 제작을 중단하는 방향.

## v1.4.2 (2026-12-22)
- 사용자 제공 MD와 비교하여 JSON POST 바디를 UTF-8 문자열 대신 동일한 2바이트 JSON으로 구성하고 Content-Type을 정확히 application/json으로 고정. 자체 User-Agent 및 앱/진단 버전을 1.4.2로 통일 (versionCode 17).
- 동적 버전 조회, Base64, 기존 인증 및 Android 플랫폼 식별을 유지. PC 식별값으로 변경하지 않음. 모의 서버 테스트에서 정확한 Content-Type, 길이, 바디 확인 강화.
- 개인 상점 서버 허용 조건 및 오류 해소는 미검증. 기존 접근 거부 시 세션 종료 정책 유지. CI는 새 커밋에서 확인.

## v1.4.3 (2026-12-22)
- MD 데이터 처리 반영: Rewards ItemID 우선, 야시장 할인 파싱, 공개 한국어 카탈로그 일괄 조회 및 앱 화면 생명주기 내 24시간 캐시. 합성 응답 테스트 추가.
- 앱 버전 1.4.3, versionCode 18. 기존 인증/플랫폼 및 서버 거부 시 세션 종료 유지. 실제 개인 상점 접근 오류 해결판 아님. 지갑 조회는 추가하지 않음.
