cmake_minimum_required(VERSION 3.16)
project(cpp11_nm_shm_ipc VERSION 1.0.0 LANGUAGES CXX)

# Strict C++11 for every target.
set(CMAKE_CXX_STANDARD 11)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
  set(CMAKE_BUILD_TYPE Release CACHE STRING "Build type" FORCE)
endif()

find_package(Threads REQUIRED)

add_library(nmipc STATIC
  src/shm_ipc.cpp
)

if(WIN32)
  target_sources(nmipc PRIVATE src/os_layer_win32.cpp)
  target_compile_definitions(nmipc PUBLIC
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _CRT_SECURE_NO_WARNINGS
  )
else()
  target_sources(nmipc PRIVATE src/os_layer_posix.cpp)
  if(UNIX AND NOT APPLE)
    find_library(RT_LIBRARY rt)
    if(RT_LIBRARY)
      target_link_libraries(nmipc PUBLIC ${RT_LIBRARY})
    endif()
  endif()
endif()

target_include_directories(nmipc PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/include)
target_link_libraries(nmipc PUBLIC Threads::Threads)

if(MSVC)
  target_compile_options(nmipc PRIVATE /W4 /wd4324)
else()
  target_compile_options(nmipc PRIVATE -Wall -Wextra -Wpedantic)
endif()

enable_testing()

set(IPC_TESTS
  test_single_process
  test_nm_mpmc
  test_publisher_crash
  test_subscriber_crash
  test_concurrent_init
  test_bounded_resources
  test_typed_api
  test_typed_process
)

foreach(t ${IPC_TESTS})
  add_executable(${t} tests/${t}.cpp tests/process_util.cpp)
  target_link_libraries(${t} PRIVATE nmipc)
  target_include_directories(${t} PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests)
  if(MSVC)
    target_compile_options(${t} PRIVATE /W4 /wd4324)
  else()
    target_compile_options(${t} PRIVATE -Wall -Wextra -Wpedantic)
  endif()
  add_test(NAME ${t} COMMAND ${t})
  set_tests_properties(${t} PROPERTIES TIMEOUT 120)
endforeach()
