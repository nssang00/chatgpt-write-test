# 📍 GPS 경로·감속 시뮬레이터 — Android 앱 (Kotlin)

출발지·도착지·목표 소요 시간을 입력하면 **OSRM 실제 도로 경로**를 따라 이동하면서,
**단속구간(과속단속 / 어린이보호구역 / 가상 구간)에 접근하면 부드럽게 감속**하고
**모의 위치(mock location)로 위치를 주입**하는 안드로이드 앱입니다.
지도는 **OSMDroid**(OpenStreetMap) 위에 경로·출발/도착·단속구간·이동 마커를 실시간 표시합니다.

- 언어: Kotlin
- 최소 SDK: 26 (Android 8.0) / 타깃 SDK: 35 (Android 15)
- 네트워크: OkHttp 4.12.0, 코루틴(kotlinx-coroutines-android 1.8.1), OSMDroid `org.osmdroid:osmdroid-android:6.1.20`, Google Play Services Location `com.google.android.gms:play-services-location:21.3.0`
- Gradle: 8.9 (Wrapper 포함) / Android Gradle Plugin 8.7.3 / Kotlin 2.1.0
- 패키지명: `com.example.gpsroutesim`

---

## 1. 주요 기능

1. **지오코딩(주소 → 좌표)**
   - Photon(`https://photon.komoot.io/api/?q=...&limit=5`)과 Nominatim(`https://nominatim.openstreetmap.org/search?format=json&q=...&accept-language=ko`)을 **병렬**로 요청합니다(전용 `User-Agent`·`Accept-Language: ko` 포함). Photon 결과가 우선이고, 실패·빈 결과·시간 초과(4.5초) 시 Nominatim(6.5초 한도) 결과를 사용합니다. 한글 검색어는 한국(`countrycode=KR` / `countrycodes=kr`) 결과를 우선합니다.
   - OkHttp 타임아웃: connect 6초 / read 10초 / call 12초. 지오코딩은 각각 4.5초·6.5초에 취소(OkHttp `call.cancel()`)되고, 경로 조회(지오코딩+OSRM+구간 계산) 전체에 25초 상한이 있어 화면이 `조회 중...`에 오래 머물지 않습니다.
   - `37.5665,126.9780` 또는 `37.5665 126.9780` 같은 **위도,경도 직접 입력**도 지원합니다.
2. **OSRM 실제 도로 경로**
   - `https://router.project-osrm.org/route/v1/driving/{lon1},{lat1};{lon2},{lat2}?overview=full&geometries=geojson&steps=true&annotations=true`
   - GeoJSON 전체 폴리라인 → `List<GeoPoint>`, 총 거리(m), 단계(steps) 메타데이터를 추출합니다.
   - OSRM step 에 `maxspeed`(제한속도) 정보가 있으면 해당 도로 구간을 **OSM 제한속도 구간**으로 자동 변환합니다.
3. **단속구간(속도제한 구역)**
   - **내장 시드 15곳**: 강남대로·테헤란로·종로·세종대로·여의대로·올림픽대로·강변북로·서울역·판교·정자역 어린이보호구역·부산 센텀시티·대구 동성로·대전 중앙로·광주 상무·인천 송도 (경로 반경 안을 지나는 것만 적용).
   - **경로상 가상 단속구간 자동 배치** 토글(기본 ON): 경로를 따라 30/50/60 km/h 구간을 자동 생성해 어느 경로에서든 감속을 바로 테스트할 수 있습니다.
   - **수동 추가**: 지도를 길게 누르면 누른 지점을 경로 위에 투영해 30/50/60/70/80 km/h(상단 선택값) 구간을 추가합니다.
   - **CSV / JSON 파일 가져오기**: 버튼으로 기기의 구간 파일을 읽어 추가합니다.
4. **목표 시간 기반 속도 · 감속 시뮬레이션**
   - 입력: 목표 소요 시간(분), 기본 제한속도 상한(km/h).
   - 기준 순항 속도 = `min(경로 거리 / 목표 시간, 기본 제한속도 상한)`.
   - 500 ms 틱마다 현재 위치 기준 **앞으로 250 m 이내** 또는 내부에 있는 단속구간을 확인하고,
     감속력(기본 2.0 m/s²)으로 진입 시점에 `구간 제한속도 - 2 km/h`에 맞출 수 있도록
     `v = sqrt(v_zone² + 2·a·d)` 로 미리 감속을 시작합니다. 종점에서도 같은 방식으로 정지합니다.
   - 폴리라인을 누적 거리로 샘플링해 `lat`, `lon`, 진행 방위각(bearing), 속도, 진행률을 보간합니다.
5. **모의 위치 주입 + 포그라운드 서비스**
   - `MockLocationService`(foreground, `foregroundServiceType="location"`)가 2 Hz로 상태를 갱신하고
     `FusedLocationProviderClient.setMockMode(true)` + `setMockLocation(location)` **및/또는**
     `LocationManager` GPS 테스트 프로바이더(`addTestProvider`/`setTestProviderLocation`)로 위치를 주입합니다.
   - 알림에 현재 속도(km/h), 제한속도, 진행률(%), 남은 거리/시간, 단속구간 경고
     (`⚠️ 단속구간 감속 중: ... (30 km/h 이하)`)를 표시합니다.
   - `MutableStateFlow`(SimulationBus) 로 `MainActivity` 와 상태를 공유해 지도 위 마커가 실시간으로 이동합니다.
   - 모의 위치 권한이 없으면 앱이 죽지 않고 **"설정 > 개발자 옵션 > 모의 위치 앱 선택"** 안내를 배너·알림·로그에 표시합니다.

---

## 2. Android Studio에서 열기

1. **Android Studio Ladybug (2024.2.1) 이상**을 준비합니다. (JDK 17 포함)
2. `gps-route-sim-android.zip` 압축을 풉니다.
3. Android Studio에서 **File > Open…** → 압축을 푼 `gps-route-sim-android` 폴더를 선택합니다.
4. 첫 Gradle Sync가 자동 실행됩니다. 인터넷 연결이 필요합니다(AndroidX, OSMDroid, Play Services Location, OkHttp, Coroutines 다운로드).
5. Sync 후 에뮬레이터나 USB 기기를 선택해 실행(▶)합니다.

> **Gradle JDK 오류가 나면**
> **Settings > Build, Execution, Deployment > Build Tools > Gradle > Gradle JDK**를 `jbr-17`(또는 JDK 17)로 선택하세요.

---

## 3. APK 빌드

1. **Build > Build Bundle(s) / APK(s) > Build APK(s)**
2. 결과 경로:

```text
app/build/outputs/apk/debug/app-debug.apk
```

3. 또는 터미널에서:

```bash
./gradlew assembleDebug
```

> 릴리스용 서명 APK는 **Build > Generate Signed App Bundle / APK…** 를 사용하세요.

---

## 4. 앱 사용 방법

### 4.1 최초 준비 (모의 위치 앱 지정)

1. 기기 **설정 > 휴대전화 정보 > 빌드 번호**를 7번 눌러 개발자 옵션을 켭니다.
2. **설정 > 시스템 > 개발자 옵션 > 모의 위치 앱 선택**에서 **GPS 경로 시뮬레이터**를 선택합니다.
3. 앱을 실행하고 위치 권한(정확한 위치)과 알림 권한을 허용합니다.
   - 모의 위치 앱으로 선택하지 않으면 위치 주입 시 `SecurityException` 이 발생하며,
     앱은 배너와 알림으로 위 안내 문구를 보여 줍니다(시뮬레이션 자체는 계속 진행).

### 4.2 경로 조회

1. **출발지**, **도착지**에 주소(예: `강남역`, `판교역`) 또는 `위도,경도`(예: `37.5046,127.0248`)를 입력합니다.
2. **목표 시간(분)**(기본 15), **기본 제한속도(km/h)**(기본 60)를 입력합니다.
3. **경로 조회**를 누르면 지도에 경로 폴리라인, 출발(초록)/도착(빨강) 마커, 단속구간 마커가 표시되고
   상태 배너에 `출발지 → 도착지 · 총 거리 · 목표 시간 · 평균 속도 · 단속구간 수`가 나옵니다.

### 4.3 단속구간 추가/조정

- **가상 단속구간 자동 배치** 체크박스를 켜면(기본) 경로를 따라 가상의 30/50/60 km/h 구간이 배치됩니다. 끄면 내장 시드/OSM 구간만 적용됩니다.
- 지도를 **길게 누르면** 그 지점(경로에서 300 m 이내)을 경로 위에 투영해 **수동 단속구간**을 추가합니다. 제한속도는 상단 **수동 구간 속도** 스피너에서 고릅니다.
- **구간 파일 가져오기** 버튼으로 CSV/JSON 파일을 불러올 수 있습니다(아래 형식).

### 4.4 시뮬레이션 시작/정지

1. **시뮬레이션 시작**을 누르면 포그라운드 서비스가 시작되고 지도 마커가 경로를 따라 이동합니다.
2. 상태 배너와 알림에 현재 속도·제한속도·진행률·남은 거리/시간이 표시되고,
   단속구간에 접근하면 `⚠️ 단속구간 접근 — 30 km/h 이하로 감속 중: ...` 처럼 경고가 나오며 속도가 `제한 - 2 km/h`로 부드럽게 줄어듭니다.
3. **지도 따라가기** 체크 시 마커를 중심으로 지도가 이동합니다.
4. **시뮬레이션 정지**를 누르면 서비스·모의 위치·테스트 프로바이더가 정리됩니다. 종점 도착 시 자동으로 멈추고 "🏁 도착했습니다"를 표시합니다.
5. 다른 앱에서 위치를 확인하려면(예: 지도/내비 앱) 시뮬레이션이 켜져 있는 동안 그 앱의 위치가 이 앱이 주입한 모의 위치로 표시됩니다.

---

## 5. 구간 파일 형식

### CSV

`이름,위도,경도,제한속도(km/h)[,반경(m)]` — 반경 생략 시 150 m, 첫 줄 헤더는 자동 무시.

```csv
name,lat,lon,limit,radius
테스트 30구간,37.5046,127.0248,30,120
테스트 50구간,37.5006,127.0364,50,150
```

### JSON

```json
[
  { "name": "테스트 30구간", "lat": 37.5046, "lon": 127.0248, "limitKmh": 30, "radiusMeters": 120 },
  { "name": "테스트 50구간", "lat": 37.5006, "lon": 127.0364, "limitKmh": 50 }
]
```

`{ "zones": [ ... ] }` 또는 `{ "items": [ ... ] }` 형태도 허용합니다.

---

## 6. 동작 원리와 계산식

| 항목 | 내용 |
| --- | --- |
| 지오코딩 | Photon·Nominatim을 병렬 조회(Photon 4.5초 → Nominatim 6.5초 한도, 한글이면 한국 결과 우선). `lat,lng` 직접 입력은 네트워크 없이 처리 |
| 경로 | OSRM driving GeoJSON `overview=full` → `RoutePath`(포인트 목록 + 누적 거리) |
| 기준 속도 | `v_cruise = min(총거리 / (목표분×60), 기본제한속도/3.6)` (최소 1 m/s) |
| 구간 감속 | 진입 전 `d` m 에서 `v_max = sqrt(v_zone² + 2·a_decel·d)` 제한, `v_zone = (제한−2) km/h` |
| 가속/감속 | 초당 `a_decel`(2.0 m/s²) 감속, `a_accel`(1.2 m/s²) 가속으로 목표 속도에 수렴 |
| 종점 정지 | 남은 거리 `r` 에 대해 `v_max = sqrt(2·a_decel·r)` |
| 위치 보간 | 누적 거리 배열에서 이분 탐색 → 세그먼트 선형 보간 + 방위각(bearing) 계산 |
| 모의 위치 | `Location`(GPS provider) 생성 → FLP `setMockLocation` + `LocationManager.setTestProviderLocation` |
| 상태 공유 | `SimulationBus.state: MutableStateFlow<SimState>` → Activity `repeatOnLifecycle` 수집 |

---

## 7. 프로젝트 구조

```text
gps-route-sim-android/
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
        ├── java/com/example/gpsroutesim/
        │   ├── RouteEngine.kt         # 지오코딩(Photon/Nominatim)·OSRM 경로·RoutePath·RouteSimulator
        │   ├── SpeedCameraCatalog.kt  # 내장 시드/가상 자동 배치/CSV·JSON 파서/SpeedZone
        │   ├── SimulationBus.kt       # StateFlow 상태 버스 + 시작 요청
        │   ├── MockLocationService.kt # 포그라운드 위치 서비스·모의 위치 주입·알림
        │   └── MainActivity.kt        # UI·OSMDroid 지도·경로/구간 표시·권한
        └── res/
            ├── layout/activity_main.xml
            ├── values/{strings,colors,themes}.xml
            ├── values-v35/themes.xml
            ├── drawable/… (마커·알림·런처 아이콘)
            └── mipmap-anydpi-v26/ic_launcher.xml
```

---

## 8. 주의사항 및 문제 해결

- **교육·테스트용 앱입니다.** 실제 도로에서의 위치 조작은 법규·서비스 약관을 확인하세요.
- **모의 위치 권한 오류**: `설정 > 개발자 옵션 > 모의 위치 앱 선택`에서 이 앱을 선택해야 합니다. (Android 6+)
- **공개 API 한도**: OSRM 데모 서버(`router.project-osrm.org`), Photon, Nominatim 은 공개/무료 서비스로 요청 한도와 가용성이 바뀔 수 있습니다. 실패·시간 초과 시 배너에 원인이 표시되고 `조회 중...` 상태가 해제됩니다. Nominatim 은 요청에 전용 `User-Agent`와 `Accept-Language: ko` 를 보냅니다.
- **지도 타일**: OSMDroid 기본 MAPNIK 타일(`tile.openstreetmap.org`)을 사용하며, 캐시는 앱 전용 저장소(`filesDir/osmdroid/tiles`)에 저장되어 별도 저장소 권한이 필요 없습니다. `Configuration.userAgentValue` 는 반드시 제품명으로 시작해야 합니다(`GpsRouteSim/1.0 (com.example.gpsroutesim)`). OSM 타일 서버는 패키지명으로 시작하는 User-Agent(예: `com.example.gpsroutesim (...)`)를 차단해 `http://osm.wiki/Blocked` 오류 타일을 내려주므로, 이 형식을 바꾸면 지도가 다시 막힙니다. 지도 모서리에 `© OpenStreetMap contributors` 출처 표시(`CopyrightOverlay`)를 함께 표시합니다.
- **Android 13+ 알림**: 알림 권한을 거부해도 시뮬레이션은 동작하지만 상태 알림이 보이지 않을 수 있습니다.
- **제한속도 `-2 km/h`**: 감속 목표는 `구간 제한속도 − 2 km/h`(예: 30 → 28 km/h)이며, 최소 1 m/s(3.6 km/h)로 제한합니다.
- **실제 교통 제약 미반영**: 신호등·정체·회전 제한은 반영하지 않는 시간 기반 속도 프로파일입니다. 경로는 OSRM driving 프로파일을 따릅니다.
- 패키지명을 바꾸려면 `app/build.gradle.kts`의 `namespace`/`applicationId`와 `AndroidManifest.xml`(activity/service 이름은 상대 이름 `.MainActivity`, `.MockLocationService` 그대로 사용 가능)을 함께 바꾸세요.
