# 발로란트 상점 — Android 앱 (Kotlin)

라이엇 계정으로 한 번 로그인해 **오늘의 일일 상점**, **보유 스킨**, **장착 장비**, **전적 정보**를 탭으로 전환하며 볼 수 있는 안드로이드 앱입니다(버전 1.9.0).

- **오늘의 상점**: 오늘의 일일 상점 4종(스킨 이미지 + 한국어 이름 + VP 가격), VP/RP 잔액, 초기화까지 남은 시간
- **보유 스킨**: 보유 중인 스킨 전체를 무기별로 정렬해 이미지 + 한국어 이름 + 무기명으로 표시, 검색(스킨·무기명) 지원
- **장착 장비**: 플레이어 카드(이름·이미지·계정 레벨)와 장착 중인 무기별 스킨·변형·참(Charm) 장착 여부
- **전적 정보**: 최근 12경기(또는 `경쟁전` 필터 시 최근 12경쟁전)를 요원 아이콘·요원명, 맵, 모드(경쟁전·일반전·신속플레이·데스매치·팀 데스매치·스파이크 돌격·에스컬레이션·복제·프리미어·사용자 설정 등), 승/패/무와 라운드 점수(`13 : 9`), 일시(`MM.dd HH:mm`), K/D/A, ACS로 보여 줍니다. 경쟁전 경기에는 티어 아이콘·이름, 경기 후 RR, 획득 RR(+/-), 승급/강등/유지까지 함께 표시합니다. 상단에 `전체 | 경쟁전` 필터와 `최근 N경기 · W승 L패 · 승률 P%` 요약이 있습니다.

위 4개 탭은 로그인 세션(토큰·클라이언트 버전·Entitlements)을 공유하며, 각 탭은 처음 열 때 데이터를 불러오고 **새로고침** 버튼으로 다시 조회할 수 있습니다.

- 언어: Kotlin
- 최소 SDK: 26 (Android 8.0) / 타깃 SDK: 35 (Android 15)
- 네트워크: OkHttp 4.12.0, 코루틴(kotlinx-coroutines-android 1.8.1), 이미지 로딩 Coil 2.7.0
- 로그인: 앱 내 WebView
- Gradle: 8.9 (Wrapper 포함) / Android Gradle Plugin 8.7.3 / Kotlin 2.1.0

---

## 1. Android Studio에서 열기

1. **Android Studio Ladybug (2024.2.1) 이상**을 준비합니다. (JDK 17 포함)
2. `valorant-store-android.zip` 압축을 풉니다.
3. Android Studio에서 **File > Open…** → 압축을 푼 `valorant-store-android` 폴더를 선택합니다.
4. 첫 Gradle Sync가 자동으로 실행됩니다. 인터넷이 연결되어 있어야 의존성(AndroidX, OkHttp, Coroutines)을 내려받습니다.
5. Gradle Sync가 끝나면 상단 기기 선택에서 에뮬레이터나 연결된 USB 기기를 선택하고 실행(▶)합니다.

> **Gradle JDK가 맞지 않는다는 오류가 나면**
> **Settings > Build, Execution, Deployment > Build Tools > Gradle > Gradle JDK**를 `jbr-17`(또는 JDK 17)로 선택하세요.
> `local.properties`는 Android Studio가 SDK 경로와 함께 자동으로 만들어 줍니다.

---

## 2. APK 빌드

1. 상단 메뉴에서 **Build > Build Bundle(s) / APK(s) > Build APK(s)** 를 클릭합니다.
2. 오른쪽 아래 알림의 **locate** 를 누르거나 아래 경로에서 APK를 찾습니다.

```text
app/build/outputs/apk/debug/app-debug.apk
```

3. APK를 기기에 설치하려면:
   - USB로 연결한 경우: **Run(▶)** 으로 바로 설치
   - 파일로 옮긴 경우: 기기에서 APK를 열어 "출처를 알 수 없는 앱 설치" 허용 후 설치

> 릴리스용 서명 APK가 필요하면 **Build > Generate Signed App Bundle / APK…** 를 사용하세요.

---

## 3. 앱 사용 방법

1. 앱을 실행하고 **라이엇 로그인** 버튼을 누릅니다.
2. 열린 WebView에서 라이엇 계정으로 로그인합니다.
   - Google/Apple 소셜 로그인은 WebView에서 차단될 수 있으니 **Riot 계정 이메일/비밀번호**로 로그인하세요.
3. 로그인이 완료되면 `playvalorant.com/opt_in` 주소로 넘어가는 순간을 앱이 감지해 WebView를 닫고, 자동으로:
   - 클라이언트 버전 조회 → Entitlements 토큰 발급 → 세션 생성 → 현재 탭 데이터 조회
   순서로 정보를 불러옵니다.
4. 상단 탭에서 **오늘의 상점 | 보유 스킨 | 장착 장비 | 전적 정보**를 자유롭게 전환합니다. 각 탭은 처음 열 때 자동으로 불러오며, 우측 상단 **새로고침**으로 다시 조회할 수 있습니다.
   - **보유 스킨** 탭 상단 검색창에 스킨 이름이나 무기 이름(예: `밴달`)을 입력하면 목록이 필터링됩니다.
   - **전적 정보** 탭 상단의 `전체 | 경쟁전` 필터로 모든 모드의 최근 전적과 경쟁전 전적을 전환합니다. 경쟁전 경기의 RR 획득량은 초록색(+), 감소는 빨간색(-)으로, 승급/강등은 색상으로 구분됩니다.

v1.9.0부터 등록 계정과 유효한 Access Token을 Android Keystore AES-GCM 암호화 저장소에 보관합니다. 앱 재실행 및 계정 전환 시 Access Token이 유효하면 최신 버전과 Entitlements를 다시 조회합니다. 만료된 경우 또는 인증 거부 시 해당 계정만 다시 로그인해야 합니다. 비밀번호 및 별도 리프레시 토큰은 저장하지 않습니다.

---

## 4. 동작 흐름과 헤더 구성

| 단계 | 요청 | 핵심 헤더 / 본문 |
| --- | --- | --- |
| 1. 로그인 | WebView로 `auth.riotgames.com/authorize?...` | 리다이렉트 주소 `#access_token=...&id_token=...` 가로채기 |
| 2. 클라이언트 버전 | `GET https://valorant-api.com/v1/version` | `data.riotClientVersion` |
| 3. Entitlements | `POST https://entitlements.auth.riotgames.com/api/token/v1` | `Authorization: Bearer {access_token}`, `Content-Type: application/json`, 본문 `{}` |
| 4. 오늘의 상점 | `POST https://pd.{shard}.a.pvp.net/store/v3/storefront/{puuid}` | `Authorization`, `X-Riot-Entitlements-JWT`, `X-Riot-ClientPlatform`, `X-Riot-ClientVersion`, `Content-Type: application/json`, 데스크톱 `User-Agent`, 본문 `{}` |
| 5. 지갑 | `GET https://pd.{shard}.a.pvp.net/store/v1/wallet/{puuid}` | 4번과 동일한 헤더 |
| 6. 스킨 매칭 | `GET https://valorant-api.com/v1/weapons/skinlevels?language=ko-KR` | UUID → 한국어 `displayName`, `displayIcon` |
| 7. 보유 스킨 | `GET https://pd.{shard}.a.pvp.net/store/v1/entitlements/{puuid}/e7c63390-eda7-46e0-bb7a-a6abdacd2433` | 스킨 레벨 UUID 목록 → `GET https://valorant-api.com/v1/weapons?language=ko-KR`의 무기·스킨·레벨 매핑으로 이름/이미지 연결 (4번과 동일한 헤더) |
| 8. 장착 장비 | `GET https://pd.{shard}.a.pvp.net/personalization/v3/players/{puuid}/playerloadout` (404면 v2 폴백) | `Guns[]`(무기 ID·스킨 ID·스킨 레벨 ID·변형 ID) → `weapons?language=ko-KR` 매핑, `Identity.PlayerCardID` → `GET https://valorant-api.com/v1/playercards/{id}?language=ko-KR` |
| 9. 전적 목록 | `GET https://pd.{shard}.a.pvp.net/match-history/v1/history/{puuid}?startIndex=0&endIndex=12` (`경쟁전` 필터 시 `&queue=competitive`) | `History[]`의 `MatchID`·`GameStartTime`·`QueueID` |
| 10. 경쟁전 보정 | `GET https://pd.{shard}.a.pvp.net/mmr/v1/players/{puuid}/competitiveupdates?startIndex=0&endIndex=15&queue=competitive` | `MatchID`로 전적에 `TierAfterUpdate`(→ `competitivetiers?language=ko-KR`), `RankedRatingAfterUpdate`, `RankedRatingEarned`, `CompetitiveMovement` 오버레이 |
| 11. 경기 상세 | `GET https://pd.{shard}.a.pvp.net/match-details/v1/matches/{matchId}` (최대 12경기, 5스레드 병렬) | `matchInfo`(맵·모드·시작 시각), `players[]`(내 PUUID의 `characterId` → `agents?isPlayableCharacter=true&language=ko-KR`, `stats` K/D/A·score·roundsPlayed), `teams[]`(승패·`roundsWon`/`roundsPlayed` 라운드 점수) |

### 이전 앱의 헤더 오류를 피하는 포인트

1. **`X-Riot-ClientVersion`을 하드코딩하지 않음** — 매번 `valorant-api.com/v1/version`에서 최신 `riotClientVersion`을 받아 사용합니다.
2. **`X-Riot-ClientPlatform`은 공백 없는 PC JSON을 Base64로 인코딩** — `{"platformType":"PC","platformOS":"Windows","platformOSVersion":"10.0.19045.1.256.64bit","platformChipset":"Unknown"}` (줄바꿈 없음).
3. **`storefront/v3`는 `POST` + `Content-Type: application/json` + 본문 `{}`** — 구버전 v2의 `GET` 방식이 아닙니다.
4. **Entitlements 요청에도 `Content-Type: application/json` + 본문 `{}`** 를 함께 보냅니다.
5. **데스크톱 `User-Agent`** 를 명시해 OkHttp 기본 UA(`okhttp/4.12.0`)로 거절되지 않게 합니다.
6. 모든 `pd.{shard}` 요청(상점·지갑·보유 스킨·장착 장비·전적 정보)이 **같은 헤더 묶음(`riotHeaders`)** 을 공유해 한쪽만 빠지는 실수를 막습니다.
7. 오류가 나면 `HTTP 코드 + 라이엇 응답 본문 일부`를 해당 탭의 오류 영역에 그대로 보여 주어 어느 단계에서 무엇이 거절됐는지 바로 알 수 있습니다.

### 지역 → shard 매핑

| `dat.r` (지역) | shard |
| --- | --- |
| `KR` | `kr` |
| `NA`, `LATAM`, `BR` | `na` |
| `EU`, `TR`, `RU`, `CIS` | `eu` |
| 그 외 (`AP` 등) | `ap` |

---

## 5. 프로젝트 구조

```text
valorant-store-android/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradlew / gradlew.bat
├── gradle/wrapper/…
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/example/valstore/
        │   ├── RiotStoreApi.kt          # 로그인 URL·토큰 파싱·세션·Riot API 호출·카탈로그 매핑
        │   ├── LoginWebViewActivity.kt  # 라이엇 로그인 WebView
        │   └── MainActivity.kt          # 탭 전환·화면 표시·코루틴(IO)에서 API 실행·카운트다운
        └── res/
            ├── layout/activity_main.xml      # 헤더 + 4개 탭 + 탭별 콘텐츠
            ├── layout/activity_login.xml
            ├── layout/item_offer.xml         # 오늘의 상점 카드
            ├── layout/item_owned_skin.xml    # 보유 스킨 카드
            ├── layout/item_loadout.xml       # 장착 장비 카드
            ├── layout/item_comp_match.xml    # 전적 정보 경기 카드
            ├── values/{strings,colors,themes}.xml
            ├── values-v35/themes.xml
            ├── drawable/ic_launcher_foreground.xml
            ├── drawable/bg_offer_card.xml, bg_offer_icon.xml, bg_search_input.xml,
            │            bg_tab_selected.xml, bg_tab_unselected.xml, ic_skin_placeholder.xml
            └── mipmap-anydpi-v26/ic_launcher.xml
```

---

## 6. 참고 및 주의사항

- 이 앱은 라이엇의 **공개 개발자 API가 아닌 게임 클라이언트 내부 엔드포인트**를 사용합니다. 라이엇이 엔드포인트나 헤더 요구사항을 바꾸면 동작이 달라질 수 있습니다.
- 등록 계정과 Access Token은 앱 전용 암호화 저장소에만 보관하고 인증 요청에 사용합니다. 비밀번호는 앱에서 별도 수집하지 않으며 백업은 비활성화되어 있습니다.
- 앱 패키지명(`com.example.valstore`)을 바꾸려면 `app/build.gradle.kts`의 `namespace`/`applicationId`와 `AndroidManifest.xml`의 activity 이름(`.MainActivity` 등)을 함께 유지하면 됩니다.
- 스킨 한국어 이름 매칭에 실패하면 `알 수 없는 스킨 (UUID 앞 8자)`로 표시됩니다.
- 스킨 이미지(`displayIcon`)가 null/빈 값인 스킨은 이미지 대신 플레이스홀더 아이콘이 표시되고, 이름·설명은 그대로 나옵니다. 장착 장비는 변형(크로마) 이미지를 우선 사용합니다.
- 지갑 잔액 조회만 실패하면 상점 목록은 그대로 보여 주고 오류 메시지를 함께 표시합니다.
- `competitiveupdates`는 `endIndex=15`를 요청하고, 서버가 거절하면 `endIndex=10`으로 자동 재시도합니다.
- 장착 장비는 Riot이 `personalization/v2`를 폐기(HTTP 404)해 **`personalization/v3`** 를 사용합니다. v3에서도 `Guns[]`·`Identity` 구조는 동일하며 `Sprays`가 `ActiveExpressions`로 바뀌었습니다(이 앱은 `Guns[]`·`Identity`만 사용). 혹시 v3가 404면 v2로 한 번 더 시도합니다.
- 전적 정보에서 개별 경기의 `match-details` 조회가 실패하면 `match-history`·`competitiveupdates` 요약(맵·일시·모드·티어/RR)으로 폴백해 탭 전체가 실패하지 않습니다. 데스매치처럼 팀 구분이 없는 모드는 승/패·라운드 점수 없이 K/D/A만 표시합니다.
- `valorant-api.com` 카탈로그(무기·맵·티어·플레이어 카드·요원)는 앱 실행 중 메모리에 캐시됩니다.


## 1.6.0 (main 1.2.0 기반)
- 하단 탭, 상점 및 보유 스킨 2열 카드, 조회 데이터 유지, 전체/경쟁전 캐시 분리.
- 공개 아이템 도감(검색/무기/등급/즐겨찾기, 크로마·레벨 영상), VP 필요량 계산, 기기별 최근 30개 상점 조회 기록.
- 최근 조회 경기의 승률, K/D, ACS, 맵·요원별 통계 및 RR 변화, 계정 전환/로그아웃.
- 기존 storefront 응답의 추천 번들, 야시장, 액세서리와 별도 보유 아이템 조회. 비공식 API 응답은 계정·기간·서버 정책에 따라 다를 수 있음.
- 로그인 WebView, 토큰 생성, 공통 헤더 및 기존 조회 엔드포인트를 유지. 새 계정 기능은 읽기 전용이며 계정 비밀번호/토큰은 저장하지 않음.
- 추가 상점 파서 단위 테스트. 실제 계정 테스트 체크리스트: 로그인, 상점, 보유, 로드아웃, 전체/경쟁, 도감, 추가 상점 및 로그아웃/계정 변경.

## 1.7.0 Jetpack Compose + Material 3
- MainActivity 전체 및 공개 도감은 Compose로 전환. Riot 로그인 WebView는 1.6.0과 동일.
- DashboardModel은 계정 세션을 메모리에 유지하며 탭별 데이터/오류/로딩과 전체·경쟁전 캐시를 독립 관리.
- Material 3 다크 컬러, 적응형 그리드, 하단 네비게이션, 항목 상세, 실제 RR 경기별 막대 차트.
- 기존 1.6.0 계정/상점/도감/보유/장착/전적 기능과 로컬 즐겨찾기·조회 기록 키 유지.
- 인증, 공통 헤더 및 RiotStoreApi / PublicCatalog / StoreExtras / LoginWebViewActivity는 수정 없음.
- 상점 달력: 날짜별 실제 조회 기록, 월 전환, 기록 표시, 최대 365개 로컬 스냅샷. 이전 미조회 날짜의 상품을 소급 조회하지 않음.


## 1.8.0
- 설정 탭: 기존 로그인으로 본인 계정의 Player Preferences 읽기 전용 조회. HTTP 상태, Base64/raw DEFLATE 및 JSON 응답 파싱, 확인된 마우스/조준점 값만 표시. 원본 응답/토큰을 저장하거나 변경하지 않음.
- 실제 서비스 권한 및 필드 구조는 실기기에서 확인 필요. 401/403/429 시 우회하지 않음.
- 경기 상세 데이터에 ADR, HS%, KDA((K+A)/D) 추가. 누락된 라운드 데이터는 미제공 처리.


## 1.8.1
- 전적 카드: ACS / ADR / 헤드샷 비율을 분리된 지표로 표시, 실제 명중 부위별 횟수 및 비율 펼치기.
- 상점 기록 팝업을 독립 하단 달력 탭으로 이동, 한국 시간/월요일 시작/오늘 이동/날짜별 상품 목록. 신규 기록은 이미지와 가격 저장, 기존 기록은 그대로 표시.
- 자동 기록은 앱의 상점 조회 성공 시에만 실행됨(백그라운드 동기화 아님). 오늘 조회 버튼 제공.


## 1.9.0 다중 계정 및 로그인 UI
- 상단 계정 버튼에서 전체 화면 계정 관리: 등록/전환/주 계정 지정/재로그인/로그아웃/제거. 마지막 선택 계정 복원. 주 계정은 별도 표시이며 자동 복원은 마지막 선택 계정 기준.
- AES-256-GCM(Android Keystore, 랜덤 IV)으로 계정 식별 정보와 Access Token 암호화. Entitlements 및 클라이언트 버전은 전환/복원 때 다시 조회. JWT 만료 30초 전부터 재로그인 안내, 보호 API의 401은 해당 계정 인증만 해제. 게임 설정의 401은 별도 서비스 진단으로 유지.
- 기존 PUUID 해시 기반 즐겨찾기/상점 기록 유지. 계정 전환 시 이전 작업 취소 및 세대 검증으로 이전 계정 응답이 새 계정에 표시되지 않도록 함.
- 로그인 상단 안내를 48dp 최소 헤더로 축소, 뒤로가기 및 키보드 리사이즈. 공식 로그인 화면 그대로 사용. 등록 계정 간 유효 토큰 전환에는 WebView/쿠키 초기화 불필요. 같은 계정 재로그인 시 이전 성공 쿠키가 남아 있다면 유지. 신규/다른 계정 로그인 시 계정 혼동 방지를 위해 쿠키 초기화가 필요할 수 있으며, 라이엇 쿠키 동의 화면은 강제 숨김/자동 동의하지 않음.
- 실제 기기 확인: 최초 로그인, 두 계정 추가/전환, 앱 종료 후 복원, 토큰 만료, 잘못된 계정 로그인 차단, 계정별 기록/즐겨찾기, 로그아웃 및 제거, 키보드 및 소셜/2FA 로그인.
