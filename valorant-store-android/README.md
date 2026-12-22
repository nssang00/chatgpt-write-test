# 발로란트 일일 상점 — Android 앱 (Kotlin)

라이엇 계정으로 로그인해 **오늘의 일일 상점 4종**과 **VP/RP 잔액**, **초기화까지 남은 시간**을 보여 주는 안드로이드 앱입니다.
각 스킨은 **스킨 이미지(`displayIcon`) + 한국어 이름 + VP 가격** 카드로 표시됩니다.
이전 앱에서 발생하던 **헤더 오류(INVALID_HEADERS / HEADER_INVALID)** 를 피하도록 요청 헤더 구성을 맞춘 버전입니다.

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
   - 클라이언트 버전 조회 → Entitlements 토큰 발급 → 상점(v3) 조회 → 지갑 조회 → 스킨 이름 매칭
   순서로 오늘의 상점을 불러옵니다.
4. 화면에 계정(`게임이름#태그`), VP/RP 잔액, 초기화까지 남은 시간(실시간 카운트다운), 오늘의 스킨 4종(스킨 이미지 + 한국어 이름 + VP 가격, 카드 형태)이 표시됩니다.

로그인 토큰은 메모리에서만 사용하며 기기에 저장하지 않습니다. 앱을 다시 켜면 다시 로그인해야 합니다.

---

## 4. 동작 흐름과 헤더 구성

| 단계 | 요청 | 핵심 헤더 / 본문 |
| --- | --- | --- |
| 1. 로그인 | WebView로 `auth.riotgames.com/authorize?...` | 리다이렉트 주소 `#access_token=...&id_token=...` 가로채기 |
| 2. 클라이언트 버전 | `GET https://valorant-api.com/v1/version` | `data.riotClientVersion` |
| 3. Entitlements | `POST https://entitlements.auth.riotgames.com/api/token/v1` | `Authorization: Bearer {access_token}`, `Content-Type: application/json`, 본문 `{}` |
| 4. 상점 | `POST https://pd.{shard}.a.pvp.net/store/v3/storefront/{puuid}` | `Authorization`, `X-Riot-Entitlements-JWT`, `X-Riot-ClientPlatform`, `X-Riot-ClientVersion`, `Content-Type: application/json`, 데스크톱 `User-Agent`, 본문 `{}` |
| 5. 지갑 | `GET https://pd.{shard}.a.pvp.net/store/v1/wallet/{puuid}` | 4번과 동일한 헤더 |
| 6. 스킨 매칭 | `GET https://valorant-api.com/v1/weapons/skinlevels?language=ko-KR` | UUID → 한국어 `displayName`, `displayIcon` |

### 이전 앱의 헤더 오류를 피하는 포인트

1. **`X-Riot-ClientVersion`을 하드코딩하지 않음** — 매번 `valorant-api.com/v1/version`에서 최신 `riotClientVersion`을 받아 사용합니다.
2. **`X-Riot-ClientPlatform`은 공백 없는 PC JSON을 Base64로 인코딩** — `{"platformType":"PC","platformOS":"Windows","platformOSVersion":"10.0.19045.1.256.64bit","platformChipset":"Unknown"}` (줄바꿈 없음).
3. **`storefront/v3`는 `POST` + `Content-Type: application/json` + 본문 `{}`** — 구버전 v2의 `GET` 방식이 아닙니다.
4. **Entitlements 요청에도 `Content-Type: application/json` + 본문 `{}`** 를 함께 보냅니다.
5. **데스크톱 `User-Agent`** 를 명시해 OkHttp 기본 UA(`okhttp/4.12.0`)로 거절되지 않게 합니다.
6. 상점과 지갑 요청이 **같은 헤더 묶음(`riotHeaders`)** 을 공유해 한쪽만 빠지는 실수를 막습니다.
7. 오류가 나면 `HTTP 코드 + 라이엇 응답 본문 일부`를 화면에 그대로 보여 주어 어느 단계에서 무엇이 거절됐는지 바로 알 수 있습니다.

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
        │   ├── RiotStoreApi.kt          # 로그인 URL·토큰 파싱·Riot API 호출·상점 파싱
        │   ├── LoginWebViewActivity.kt  # 라이엇 로그인 WebView
        │   └── MainActivity.kt          # 화면 표시·코루틴(IO)에서 API 실행·카운트다운
        └── res/
            ├── layout/activity_main.xml
            ├── layout/activity_login.xml
            ├── layout/item_offer.xml      # 스킨 카드 한 줄(이미지 96dp + 이름 + VP 가격)
            ├── values/{strings,colors,themes}.xml
            ├── values-v35/themes.xml
            ├── drawable/ic_launcher_foreground.xml
            ├── drawable/bg_offer_card.xml, bg_offer_icon.xml, ic_skin_placeholder.xml
            └── mipmap-anydpi-v26/ic_launcher.xml
```

---

## 6. 참고 및 주의사항

- 이 앱은 라이엇의 **공개 개발자 API가 아닌 게임 클라이언트 내부 엔드포인트**를 사용합니다. 라이엇이 엔드포인트나 헤더 요구사항을 바꾸면 동작이 달라질 수 있습니다.
- 계정 정보를 저장·전송하지 않으며, 로그인 토큰은 앱 메모리에서만 쓰고 종료 시 사라집니다.
- 앱 패키지명(`com.example.valstore`)을 바꾸려면 `app/build.gradle.kts`의 `namespace`/`applicationId`와 `AndroidManifest.xml`의 activity 이름(`.MainActivity` 등)을 함께 유지하면 됩니다.
- 스킨 한국어 이름 매칭에 실패하면 `알 수 없는 스킨 (UUID 앞 8자)`로 표시됩니다.
- 스킨 이미지(`displayIcon`)가 null/빈 값인 스킨(주로 2레벨 이상 변형)은 이미지 대신 플레이스홀더 아이콘이 표시되고, 이름·가격은 그대로 나옵니다.
- 지갑 잔액 조회만 실패하면 상점 목록은 그대로 보여 주고 오류 메시지를 함께 표시합니다.

## VAL DASH 2.0.0
Separate experimental branch from the user-tested baseline. New public catalogue, search, weapon filter and local favorites; distinct application ID for parallel installation. Existing login/store code is not modified. No new private endpoints. Build and device behavior must be verified separately.
