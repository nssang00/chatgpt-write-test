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
  test_threaded_churn
  test_mixed_crash_load
  test_max_endpoints
  test_rate_mix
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

# One endpoint per independent OS process, escalating sender counts.
add_executable(test_process_scale tests/test_process_scale.cpp tests/process_util.cpp)
target_link_libraries(test_process_scale PRIVATE nmipc)
add_test(NAME scale_16pub_4sub COMMAND test_process_scale 16 4)
add_test(NAME scale_32pub_8sub COMMAND test_process_scale 32 8)
add_test(NAME scale_64pub_64sub COMMAND test_process_scale 64 64)
set_tests_properties(scale_16pub_4sub scale_32pub_8sub scale_64pub_64sub
  PROPERTIES TIMEOUT 300 LABELS process_scale)

# At maximum independent process scale, kill/restart both roles under load.
add_executable(test_process_churn tests/test_process_churn.cpp tests/process_util.cpp)
target_link_libraries(test_process_churn PRIVATE nmipc)
add_test(NAME churn_64pub_64sub_seed12345 COMMAND test_process_churn 12345)
add_test(NAME churn_64pub_64sub_seed67890 COMMAND test_process_churn 67890)
set_tests_properties(churn_64pub_64sub_seed12345 churn_64pub_64sub_seed67890
  PROPERTIES TIMEOUT 360 LABELS process_churn)

add_executable(test_publisher_quota tests/test_publisher_quota.cpp tests/process_util.cpp)
target_link_libraries(test_publisher_quota PRIVATE nmipc)
foreach(mode isolation reuse crash)
  add_test(NAME quota_${mode} COMMAND test_publisher_quota ${mode})
  set_tests_properties(quota_${mode} PROPERTIES TIMEOUT 120 LABELS quota)
endforeach()

# Application workflows and informational benchmark.
add_executable(test_applications tests/test_applications.cpp tests/process_util.cpp)
target_link_libraries(test_applications PRIVATE nmipc)
foreach(app telemetry service frames)
  add_test(NAME app_${app} COMMAND test_applications ${app})
  set_tests_properties(app_${app} PROPERTIES TIMEOUT 120 LABELS application)
endforeach()
add_executable(benchmark_ipc tests/benchmark_ipc.cpp tests/process_util.cpp)
target_link_libraries(benchmark_ipc PRIVATE nmipc)
add_test(NAME benchmark_ipc COMMAND benchmark_ipc)
set_tests_properties(benchmark_ipc PROPERTIES TIMEOUT 120 LABELS benchmark)

# Instrumented test library, separate from the production nmipc target.
option(NMIPC_BUILD_FAULT_TESTS "Build deterministic crash diagnostics" OFF)
if(NMIPC_BUILD_FAULT_TESTS)
add_library(nmipc_fault STATIC src/shm_ipc.cpp)
target_compile_definitions(nmipc_fault PRIVATE NMIPC_TEST_FAULTS)
target_include_directories(nmipc_fault PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/include)
target_link_libraries(nmipc_fault PUBLIC Threads::Threads)
if(WIN32)
  target_sources(nmipc_fault PRIVATE src/os_layer_win32.cpp)
  target_compile_definitions(nmipc_fault PUBLIC NOMINMAX WIN32_LEAN_AND_MEAN _CRT_SECURE_NO_WARNINGS)
else()
  target_sources(nmipc_fault PRIVATE src/os_layer_posix.cpp)
  if(RT_LIBRARY)
    target_link_libraries(nmipc_fault PUBLIC ${RT_LIBRARY})
  endif()
endif()
add_executable(test_fault_injection tests/test_fault_injection.cpp tests/process_util.cpp)
target_link_libraries(test_fault_injection PRIVATE nmipc_fault)
if(MSVC)
  target_compile_options(nmipc_fault PRIVATE /W4 /wd4324)
  target_compile_options(test_fault_injection PRIVATE /W4 /wd4324)
else()
  target_compile_options(nmipc_fault PRIVATE -Wall -Wextra -Wpedantic)
  target_compile_options(test_fault_injection PRIVATE -Wall -Wextra -Wpedantic)
endif()

set(IPC_FAULT_POINTS
  init_before_ready
  init_object_created
  pub_slot_claimed
  sub_slot_claimed
  pub_mask_set
  pub_quota_claimed
  pub_marked_published
  pub_ring_reserved
  pub_first_enqueued
  pub_fanout_complete
  sub_dequeue_reserved
  sub_last_reader_cleared
  sub_quota_freed
  sub_close_unadvertised
  repeated_restart
  repeated_sub_restart
  repeated_publish_crash_exhaustion
  recovery_crash
  reclaim_crash
  automatic_repair
  automatic_pool_reclaim
)
foreach(point ${IPC_FAULT_POINTS})
  add_test(NAME fault_${point} COMMAND test_fault_injection ${point})
  set_tests_properties(fault_${point} PROPERTIES TIMEOUT 180 LABELS fault_injection)
endforeach()

endif() # NMIPC_BUILD_FAULT_TESTS
