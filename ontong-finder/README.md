# 온통 가맹점 찾기 V0.1 CI
이 프로젝트는 기존 오프라인 검색 UI와 Android WebView를 사용합니다. 결제, 로그인, 비공개 API 호출은 없습니다.
공식 데이터: https://www.data.go.kr/data/15178402/fileData.do
공개 저장소에 개인 Drive 원본은 넣지 않습니다.
빌드: python build_data.py INPUT.csv android/app/src/main/assets/index.html YYYY-MM-DD 10000
Android: JDK 17, SDK 35, Gradle 8.9, gradle -p android assembleDebug
Actions의 smoke APK는 가상 데이터만 사용하며 실제 가맹점 확인용이 아닙니다.
공개 CSV 다운로드 및 스키마 검증이 성공한 경우에만 실제 데이터 APK를 생성합니다. 자료 기준일 및 데이터 개수는 실제 수집 결과를 확인해야 합니다.
