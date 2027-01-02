cmake_minimum_required(VERSION 3.20)
project(DiskScopeScannerCore LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# 빌드 산출물 위치: <build>/bin/<Config>/ScannerCore.dll  (Visual Studio 제너레이터 기준)
# C# 프로젝트(DiskScope.App.csproj)는 core\build\bin\Release\ScannerCore.dll 을 출력 폴더로 복사한다.
set(CMAKE_RUNTIME_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/bin)
set(CMAKE_LIBRARY_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/bin)
set(CMAKE_ARCHIVE_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/lib)
foreach(_cfg Release Debug RelWithDebInfo MinSizeRel)
  string(TOUPPER "${_cfg}" _CFG)
  set(CMAKE_RUNTIME_OUTPUT_DIRECTORY_${_CFG} ${CMAKE_BINARY_DIR}/bin/${_cfg})
  set(CMAKE_LIBRARY_OUTPUT_DIRECTORY_${_CFG} ${CMAKE_BINARY_DIR}/bin/${_cfg})
  set(CMAKE_ARCHIVE_OUTPUT_DIRECTORY_${_CFG} ${CMAKE_BINARY_DIR}/lib/${_cfg})
endforeach()

option(DISKSCOPE_BUILD_TESTS "Build flat_tree unit tests" ON)

# MSVC: 소스가 UTF-8(한글 주석/문자열)이므로 반드시 /utf-8 로 컴파일한다.
if(MSVC)
  add_compile_options(/utf-8)
endif()

set(CORE_SOURCES
  src/flat_tree.cpp
  src/scanner_api.cpp
  src/scan_dispatch.cpp
)

if(WIN32)
  list(APPEND CORE_SOURCES
    src/ntfs_mft_scanner.cpp
    src/win32_fallback_scanner.cpp
    src/usn_watcher.cpp
  )
  add_library(ScannerCore SHARED ${CORE_SOURCES})
  set_target_properties(ScannerCore PROPERTIES
    OUTPUT_NAME "ScannerCore"
    PREFIX ""
    WINDOWS_EXPORT_ALL_SYMBOLS OFF
  )
  target_compile_definitions(ScannerCore
    PRIVATE DS_CORE_EXPORTS UNICODE _UNICODE NOMINMAX WIN32_LEAN_AND_MEAN
  )
  if(MSVC)
    target_compile_options(ScannerCore PRIVATE /W4 /permissive- /Zc:__cplusplus /MP)
  else()
    target_compile_options(ScannerCore PRIVATE -Wall -Wextra)
  endif()
else()
  # 리눅스 등 비 Windows: 스캐너 백엔드는 스텁으로 컴파일되고, 트리/검색/JSON 로직은 그대로 빌드된다.
  add_library(ScannerCore STATIC ${CORE_SOURCES})
  target_compile_options(ScannerCore PRIVATE -Wall -Wextra)
endif()

target_include_directories(ScannerCore
  PUBLIC  ${CMAKE_CURRENT_SOURCE_DIR}/include
  PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src
)

if(DISKSCOPE_BUILD_TESTS)
  enable_testing()
  # flat_tree 테스트는 C ABI(ScannerCore.dll)가 아니라 C++ 구현 자체를 검증한다.
  # Windows 에서 ScannerCore 는 SHARED(DLL)이고 DS_API C ABI 만 export 하므로
  # flat_tree.cpp 를 테스트 실행 파일에 함께 컴파일한다(링크 오류 방지).
  add_executable(test_flat_tree tests/test_flat_tree.cpp src/flat_tree.cpp)
  target_include_directories(test_flat_tree PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/include)
  if(MSVC)
    target_compile_options(test_flat_tree PRIVATE /W4 /permissive-)
  else()
    target_compile_options(test_flat_tree PRIVATE -Wall -Wextra)
  endif()
  add_test(NAME flat_tree_unit COMMAND test_flat_tree)

  if(WIN32)
    # Windows: ScannerCore.dll 의 export / C ABI 경계만 점검(실제 볼륨 스캔은 하지 않음)
    add_executable(test_c_api_windows tests/test_c_api_windows.cpp)
    target_link_libraries(test_c_api_windows PRIVATE ScannerCore)
    target_include_directories(test_c_api_windows PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/include)
    if(MSVC)
      target_compile_options(test_c_api_windows PRIVATE /W4 /permissive-)
    endif()
    add_test(NAME c_api_smoke_windows COMMAND test_c_api_windows)
  else()
    add_executable(test_c_api_smoke tests/test_c_api_smoke.cpp)
    target_link_libraries(test_c_api_smoke PRIVATE ScannerCore)
    target_include_directories(test_c_api_smoke PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/include)
    add_test(NAME c_api_smoke COMMAND test_c_api_smoke)
  endif()
endif()
