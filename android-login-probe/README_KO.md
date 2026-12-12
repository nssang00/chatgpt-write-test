# VAL DASH Android WebView 로그인 진단 (v0.9)

## 목적
GO VAL 5.9.12 APK의 정적 분석에서 Android WebView 기반 로그인 구성이 확인됨에 따라, **일반 Android WebView에서 Riot 계정 관리 사이트 로그인이 가능한지** 확인하는 시험 앱입니다.

이 프로젝트는 GO VAL 소스코드를 복사하지 않습니다. GO VAL 특유의 User-Agent 사칭, 로그인 유지 체크박스 강제 변경, 세션 쿠키/토큰 추출, OAuth 토큰 수신, 내부 상점 API 호출을 구현하지 않습니다.

**중요한 비교 한계**: GO VAL은 `auth.riotgames.com/authorize` 인증 요청과 `playvalorant.com/opt_in` 완료 리디렉션을 사용했지만, 이 진단 앱은 `https://account.riotgames.com/`만 열어 계정 사이트 로그인 가능 여부를 비교합니다. 이 테스트에 성공해도 GO VAL의 인증 흐름이나 개인 상점 조회를 재현했다는 뜻이 아닙니다.

## GitHub Actions로 APK 빌드
1. 저장소의 Pull Request 또는 브랜치 Actions에서 `VAL DASH Android Login Probe APK` 실행을 확인합니다.
2. 빌드 성공 시 Actions 실행 페이지의 **Artifacts**에서 `valdash-android-login-probe-debug-apk` ZIP을 내려받습니다.
3. ZIP 안의 `app-debug.apk`를 Android 기기에 설치합니다. 디버그 서명 APK이며 Play Store에 게시할 배포본이 아닙니다.
4. 앱을 실행해 `공식 Riot 계정 페이지 열기`를 누르고 ID/비밀번호를 **Riot가 제공하는 웹 페이지에서 직접** 입력합니다.
5. 로그인 결과를 화면으로 직접 확인하고 `로그인 성공 표시` 또는 `로그인 실패 표시`를 눌러 기록합니다.
6. `진단 JSON 복사` 버튼으로 결과를 복사해 ChatGPT에 붙여넣습니다.

## 진단 제한 / 개인정보
- 진단에는 이벤트 단계, **라이엇 도메인 호스트명**, 메인 프레임 HTTP 오류 코드, 네트워크 오류 코드와 사용자가 직접 표시한 결과만 포함됩니다.
- **비밀번호, 쿠키값, access token, ID token, 응답 본문, 전체 URL 경로·파라미터·fragment, HTML/폼 입력값은 조회·저장·전송하지 않습니다.**
- 제3자 쿠키는 기본 차단 상태이며 토글로 시험할 수 있습니다.
- `앱 로그인 데이터 초기화`는 이 앱 WebView의 저장 데이터만 지웁니다. GO VAL 및 Chrome 로그인은 건드리지 않습니다.
- Github Actions Secrets에 Riot 계정 정보를 등록할 필요가 없습니다. GitHub Actions는 앱을 빌드할 뿐 인증을 실행하지 않습니다.
- 로그인 성공 여부는 앱이 자동으로 판정하지 않습니다. 사용자의 수동 표시와 네트워크 단계만 확인합니다.

## 빌드 환경
- GitHub Actions: ubuntu-latest, JDK 17, Android SDK 35, Gradle 8.11.1, Android Gradle Plugin 8.9.2
- Kotlin 2.1.20
- 별도의 .NET SDK 불필요
- 디버그 APK; 배포용 서명키 없음

## 다음 단계
Android WebView 결과와 GO VAL의 성공 여부를 같은 기기에서 비교합니다. 이 계정 관리 페이지 실험은 첫 단계일 뿐이며, 공식 OAuth 권한 및 게임 상점 API 이용 가능 여부는 별도 사안입니다.

## v1.0 추가 기능 (공개 스킨 도감 / 수동 선택)
- 첫 화면에서 **공개 스킨 도감 / 내 수동 목록**을 선택하면 `valorant-api.com` 공개 데이터의 스킨 이름·이미지를 조회합니다.
- 스킨 검색과 기기에만 저장하는 수동 선택 목록을 지원합니다.
- 이것은 **사용자의 실제 오늘의 상점 정보가 아닙니다.** 개인별 상점 오퍼·VP 가격·갱신 시간은 확보되지 않았고 화면에 표시하지 않습니다.
- Riot 계정 로그인 쿠키나 토큰을 추출하거나 공유하지 않습니다. 외부 스킨 도감에 인증 정보를 보내지 않습니다.
- GitHub Actions 빌드 아티팩트: `valdash-android-skin-catalog-debug-apk`.


## v1.1 · UI 개선 / 상점 상태 분리
- 앱 시작 화면을 어두운 테마의 VAL DASH 도감으로 변경했습니다. 상단 Riot 로그인 버튼으로 기존 WebView 로그인 진단을 열 수 있습니다.
- **도감 / 관심 스킨 / 내 상점** 3개 탭. 내 상점은 현재 권한 미확보를 정직하게 표시하는 상태 화면입니다.
- 기존 20개 제한을 없앴습니다. 재사용 ListView로 검색 결과 전체를 스크롤합니다.
- 이미지 썸네일 메모리 캐시, 더 안전한 비동기 로딩, 썸네일 실패 시 기본 아이콘, 에러 상태·새로고침, 관심 목록 유지.
- 개인 상점 VP 가격·실제 4개 오퍼·갱신 시간은 제공하지 않습니다. Riot 공식 개발자 정책상 승인된 개인 상점 API가 없습니다.
- 기존 선택 목록은 동일한 SharedPreferences 키를 사용합니다. 다만 GitHub Actions 디버그 APK는 빌드마다 서명키가 바뀔 수 있어 업데이트 시 설치 서명 충돌이 발생하면 앱 삭제 후 재설치가 필요하며 이 경우 데이터가 사라집니다.
- Android 디바이스에서 로그인이나 스킨 표시 동작은 별도 검증해야 합니다.

## v1.2 · 실제 기기 스크린샷 기반 화면 정리
- '내 상점' 탭은 중복되는 상단 설명을 숨기고, 상태 카드를 탭 바로 아래로 정렬해 불필요한 빈 공간을 줄였습니다.
- 상태 제목과 부가 설명의 글씨 크기·여백을 조정했습니다. 시스템 접근성 글꼴 크기 설정은 그대로 존중합니다.
- 'Riot 로그인' 버튼 표기를 'Riot 계정'으로 바꾸어 계정 로그인 성공 여부를 앱이 자동 검증한 것처럼 보이지 않게 했습니다.
- 실제 계정 상점, VP 가격, 갱신 시각은 여전히 제공하지 않습니다. 부정확한 가짜 스킨 4개를 표시하지 않습니다.


## v1.3 — GO VAL 인증 흐름을 참고한 비공식 실험

APK에서 확인된 순서: WebView -> auth.riotgames.com/authorize -> playvalorant.com/opt_in -> userinfo/entitlements -> store/v3/storefront. 정확한 성공 조건은 실계정으로 확인되지 않았습니다.

**실험 기능은 Riot에서 승인된 제3자 RSO가 아닙니다.** Riot의 웹 클라이언트 public client ID를 통한 인증과 내부 API 접근은 Riot 정책에 맞지 않을 수 있으며, 서버에서 거부되거나 계정에 불이익이 발생할 가능성이 있습니다. 실험 기능은 사용자가 경고를 읽고 명시적으로 동의해야만 시작합니다. 원하지 않으면 기존 공개 도감만 사용하세요.

- Android WebView에서 사용자 직접 Riot 로그인. CAPTCHA·MFA 등은 사용자 직접 처리하며 우회하지 않습니다.
- 기대한 HTTPS 리디렉션 결과에서 액세스 토큰을 수신한 경우에만 메모리에 임시 보관하고 사용자 계정 및 Entitlements를 조회합니다.
- 성공 시 Android 기기에서만 읽기 전용으로 store/v3/storefront를 조회합니다. 서버 응답의 실제 OfferID/Cost만 표시하며 가격이 없을 경우 임의 가격을 표시하지 않습니다.
- 공개 Valorant-API 스킨레벨 이름·이미지로 보강합니다. **인증 헤더와 토큰은 Riot 서버에만 전송**하며 공개 스킨 서비스에는 전송하지 않습니다.
- 계정 ID/비밀번호·토큰·쿠키·전체 OAuth 리디렉션 URL·API 응답 본문을 GitHub Actions, 앱 진단 로그, 저장소, 디스크에 보관하지 않습니다.
- WebView 설정은 일반 Android WebView 기본 User-Agent를 유지합니다. GO VAL의 User-Agent 사칭이나 로그인 유지 체크박스 변경 JavaScript를 복제하지 않습니다.
- 동작은 실제 Riot 계정에서 검증되지 않았습니다. API의 401/403 또는 형식 변경이 발생하면 실패 상태와 코드만 표시합니다.
- 지역은 사용자가 KR/AP/NA/EU 중 직접 선택합니다. 실제 계정 지역이 다르면 오류가 날 수 있습니다.
- 앱을 종료하면 메모리의 토큰 참조를 폐기합니다. Riot WebView 쿠키가 시스템 WebView 저장소에 남을 수 있으며 기존 'Riot 계정' 화면의 로그인 데이터 초기화 기능을 이용할 수 있습니다.

## v1.3.1 OAuth 실패 원인 구분
- 기존 'Riot 인증 거절 또는 취소' 표시를 정확한 OAuth 오류 범주로 구분합니다. `access_denied`, `invalid_client`, `unauthorized_client` 등 **허용된 오류 코드만** 보입니다.
- 오류의 실제 원문 `error_description`, URL, URL fragment, 토큰, 쿠키는 화면/클립보드/로그에 기록하지 않습니다.
- **안전한 오류 코드 복사** 버튼에는 단계/허용된 OAuth 오류 코드만 저장됩니다.
- `access_denied`는 사용자 취소와 권한 거부를 추가 정보 없이 구분할 수 없으며, `invalid_client`라고 해서 GO VAL에 문제가 있다는 뜻은 아닙니다.
- 공식 제3자 RSO에는 Riot의 Production 승인이 필요합니다. 이 실험은 승인된 OAuth 연동이 아니며 실제 상점 조회가 검증된 버전도 아닙니다.

## v1.3.2 · invalid_request 인증 요청 형식 정정
- OAuth `ui_locales=ko_KR` 값을 제거했습니다. OpenID Connect `ui_locales` 값은 BCP47(`ko-KR`) 언어 태그여야 하는데, 잘못된 형식이었습니다. 이 매개변수는 선택 사항이라 제외했습니다.
- `nonce`는 이전과 같이 `SecureRandom`으로 생성하며, GO VAL APK의 고정 문자열을 재현하지 않습니다.
- 기존 `AUTH_CALLBACK/invalid_request`를 이 수정으로 해결할 수 있다는 보장은 없습니다. Riot 인증 클라이언트 권한이나 OAuth 정책 때문일 수도 있습니다.
- 계정·개인 상점에 대한 공식 접근 권한은 여전히 없고, 실계정 인증/상점 조회는 검증되지 않았습니다.

## v1.3.3 — 개인 상점 HTTP 400 요청 형식 진단

- 사용자 실기기 결과 `STOREFRONT / HTTP_ERROR (400)`를 바탕으로, 비공식 Storefront v3 요구사항을 코드와 비교했습니다.
- `POST`와 빈 JSON 본문 `{}`는 문서의 예제와 일치하며, 기존 코드의 Riot API 헤더에서 **`X-Riot-ClientPlatform`만 누락**되어 있었습니다.
- `X-Riot-ClientPlatform` 헤더에는 **실제 실행 기기의 Android 플랫폼 정보**를 Base64 인코딩하여 넣습니다. PC/Windows 클라이언트를 사칭하지 않습니다. 서버가 Android 플랫폼 정보를 허용하는지는 검증되지 않았습니다.
- HTTP 오류 응답에 `errorCode` 또는 `code`라는 단순 대문자·숫자·밑줄 형태의 기계 코드가 있으면 사용자 화면에만 오류 분류를 표시합니다. 응답 본문, 상세 메시지, ID, 토큰은 로그·디스크·GitHub에 저장하거나 노출하지 않습니다.
- 실제 개인 상점 오퍼 조회가 성공한 것이 아니며, 공식 Riot API로 지원되는 기능도 아닙니다. 실패 시 같은 요청을 자동 반복하지 않습니다.

## v1.3.4 — INVALID_HEADERS 진단 및 요청 형식 검증

- v1.3.3 실기기에서 `STOREFRONT / HTTP_ERROR / INVALID_HEADERS (400)` 확인.
- GO VAL DEX 문자열에서 Riot 헤더 이름과 PC/Windows 클라이언트 식별 문자열의 존재를 확인했습니다. 실제 서버 수락 조건은 확인되지 않았습니다.
- VAL DASH는 실제 Android 플랫폼 정보를 유지하며 앱 자체 User-Agent를 사용합니다. 다른 클라이언트의 식별값을 복제하지 않습니다.
- 인증/Entitlements/버전 헤더 값의 공백 및 제어문자 검사, 플랫폼 Base64/JSON 왕복 검사, POST 본문 길이 명시를 추가했습니다. 서버가 지원하는지 확인하는 검사는 아닙니다.
- 진단 복사 기능에 실제 실패 단계, 안전한 오류 코드, HTTP 상태 및 현재 버전을 반영합니다. 인증 정보는 복사하지 않습니다.
- 서버의 INVALID_HEADERS 거부 원인은 미확정이며 개인 상점 성공을 보장하지 않습니다. 다음 단계는 v1.3.4 실기기 진단 확인입니다.

## v1.3.5 — HTTP 전송 계층 분리 및 모의 서버 테스트

- v1.3.4 사용자 실기기(2026-12-12): 로컬 형식 검사 통과 후에도 STOREFRONT / HTTP_ERROR / INVALID_HEADERS (400) 재현.
- JSON HTTP 통신을 OkHttp 4.12.0 기반 공통 모듈로 분리하고 인터셉터에서 요청별 헤더를 설정합니다. 기존 Storefront 호출은 전용 메서드로 이동했습니다. 인증 흐름, 플랫폼 값, 클라이언트 버전 출처 및 기존 요청 형식은 유지합니다. 자체 User-Agent의 버전만 갱신합니다.
- HTTPS 및 기존 호스트 허용 목록을 유지하며 공개 데이터 호스트에 인증 헤더를 보내지 않습니다. 자동 연결 재시도 및 리디렉션 비활성화, 단일 네트워크 시도 제한, 기본 TLS 검증 유지. 토큰·쿠키·응답 원문 로그를 추가하지 않습니다.
- MockWebServer 기반 단위 테스트를 CI에 추가했습니다. 합성 헤더/본문, 400 응답, 리디렉션 차단, 허용되지 않은 URL 거부 등을 검증하며 실제 계정이나 Riot 서버를 호출하지 않습니다.
- 인증 시점의 버전 고정이 필요하다는 증거가 없어 기존의 사용자 조회 시점 버전 조회를 유지합니다. 요청 시 이미 확보한 값만 전달합니다.
- 이 변경은 전송 계층 리팩터링이며 서버가 거부한 플랫폼 식별 정보를 교체하지 않습니다. INVALID_HEADERS 해결 여부 및 Riot 승인/서버 지원은 미확정입니다.
