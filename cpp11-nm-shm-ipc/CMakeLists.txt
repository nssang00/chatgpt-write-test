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
option(NMIPC_INSTALL_B9 "Explicitly install B9 instead of B8" OFF)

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

# Experimental, side-by-side A/B targets. The default production library is A.
option(NMIPC_BUILD_AB "Build experimental segmented backend and comparison tests" OFF)
if(NMIPC_BUILD_AB)
function(add_segmented_library target)
  add_library(${target} STATIC src/shm_ipc.cpp)
  target_compile_definitions(${target} PUBLIC NMIPC_SEGMENTED)
  target_include_directories(${target} PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/include)
  target_link_libraries(${target} PUBLIC Threads::Threads)
  if(WIN32)
    target_sources(${target} PRIVATE src/os_layer_win32.cpp)
    target_compile_definitions(${target} PUBLIC NOMINMAX WIN32_LEAN_AND_MEAN _CRT_SECURE_NO_WARNINGS)
  else()
    target_sources(${target} PRIVATE src/os_layer_posix.cpp)
    if(RT_LIBRARY)
      target_link_libraries(${target} PUBLIC ${RT_LIBRARY})
    endif()
  endif()
  if(MSVC)
    target_compile_options(${target} PRIVATE /W4 /wd4324)
  else()
    target_compile_options(${target} PRIVATE -Wall -Wextra -Wpedantic)
  endif()
endfunction()
add_segmented_library(nmipc_segmented)
function(add_ab_exe target source lib)
  add_executable(${target} tests/${source}.cpp tests/process_util.cpp)
  target_link_libraries(${target} PRIVATE ${lib})
endfunction()
add_ab_exe(test_ab_isolation_a test_ab_isolation nmipc)
add_ab_exe(test_ab_isolation_b test_ab_isolation nmipc_segmented)
add_ab_exe(test_process_scale_b test_process_scale nmipc_segmented)
add_ab_exe(test_process_churn_b test_process_churn nmipc_segmented)
add_ab_exe(test_max_endpoints_b test_max_endpoints nmipc_segmented)
add_ab_exe(benchmark_ipc_b benchmark_ipc nmipc_segmented)
foreach(variant a b)
  add_test(NAME ab_isolation_${variant} COMMAND test_ab_isolation_${variant})
  if(variant STREQUAL "a")
    set(suffix "")
  else()
    set(suffix "_b")
  endif()
  add_test(NAME ab_scale16_${variant} COMMAND test_process_scale${suffix} 16 4)
  add_test(NAME ab_scale32_${variant} COMMAND test_process_scale${suffix} 32 8)
  add_test(NAME ab_scale64_${variant} COMMAND test_process_scale${suffix} 64 64)
  add_test(NAME ab_grouped_${variant} COMMAND test_max_endpoints${suffix})
  add_test(NAME ab_churn12345_${variant} COMMAND test_process_churn${suffix} 12345)
  add_test(NAME ab_churn67890_${variant} COMMAND test_process_churn${suffix} 67890)
  add_test(NAME ab_benchmark_${variant} COMMAND benchmark_ipc${suffix})
  set_tests_properties(ab_isolation_${variant} ab_scale16_${variant}
    ab_scale32_${variant} ab_scale64_${variant} ab_grouped_${variant}
    ab_churn12345_${variant} ab_churn67890_${variant}
    PROPERTIES TIMEOUT 360 LABELS ab_functional)
  set_tests_properties(ab_benchmark_${variant} PROPERTIES TIMEOUT 180 LABELS ab_benchmark)
endforeach()

# Adapted instruction-boundary crash checks with an equal 8-chunk per-slot B
# quota. The A-only global saturation case is not equivalent for partitions.
add_segmented_library(nmipc_segmented_fault)
target_compile_definitions(nmipc_segmented_fault PRIVATE NMIPC_TEST_FAULTS)
add_ab_exe(test_fault_injection_b test_fault_injection nmipc_segmented_fault)
foreach(point init_before_ready init_object_created pub_slot_claimed sub_slot_claimed
    pub_mask_set pub_quota_claimed pub_marked_published pub_ring_reserved
    pub_first_enqueued pub_fanout_complete sub_dequeue_reserved sub_last_reader_cleared
    sub_quota_freed sub_close_unadvertised repeated_restart repeated_sub_restart
    repeated_publish_crash_exhaustion recovery_crash reclaim_crash automatic_repair)
  add_test(NAME ab_fault_${point} COMMAND test_fault_injection_b ${point})
  set_tests_properties(ab_fault_${point} PROPERTIES TIMEOUT 360 LABELS ab_fault)
endforeach()
endif()

if(NMIPC_BUILD_AB)
add_segmented_library(nmipc_lazy)
target_compile_definitions(nmipc_lazy PUBLIC NMIPC_LAZY_SEGMENTS)
add_segmented_library(nmipc_lazy_fault)
target_compile_definitions(nmipc_lazy_fault PUBLIC NMIPC_LAZY_SEGMENTS PRIVATE NMIPC_TEST_FAULTS)
add_ab_exe(test_lazy_segments_b test_lazy_segments nmipc_segmented)
add_ab_exe(test_lazy_segments_b2 test_lazy_segments nmipc_lazy)
add_ab_exe(test_ab_isolation_b2 test_ab_isolation nmipc_lazy)
add_ab_exe(test_process_scale_b2 test_process_scale nmipc_lazy)
add_ab_exe(test_process_churn_b2 test_process_churn nmipc_lazy)
add_ab_exe(test_max_endpoints_b2 test_max_endpoints nmipc_lazy)
add_ab_exe(benchmark_ipc_b2 benchmark_ipc nmipc_lazy)
add_ab_exe(test_fault_injection_b2 test_fault_injection nmipc_lazy_fault)
add_test(NAME lazy_lifetime_b COMMAND test_lazy_segments_b)
add_test(NAME lazy_lifetime_b2 COMMAND test_lazy_segments_b2)
set_tests_properties(lazy_lifetime_b lazy_lifetime_b2 PROPERTIES TIMEOUT 120 LABELS lazy_lifetime)
add_test(NAME lazy_isolation_b2 COMMAND test_ab_isolation_b2)
add_test(NAME lazy_scale16_b2 COMMAND test_process_scale_b2 16 4)
add_test(NAME lazy_scale32_b2 COMMAND test_process_scale_b2 32 8)
add_test(NAME lazy_scale64_b2 COMMAND test_process_scale_b2 64 64)
add_test(NAME lazy_grouped_b2 COMMAND test_max_endpoints_b2)
add_test(NAME lazy_churn12345_b2 COMMAND test_process_churn_b2 12345)
add_test(NAME lazy_churn67890_b2 COMMAND test_process_churn_b2 67890)
set_tests_properties(lazy_isolation_b2 lazy_scale16_b2 lazy_scale32_b2 lazy_scale64_b2
  lazy_grouped_b2 lazy_churn12345_b2 lazy_churn67890_b2 PROPERTIES TIMEOUT 360 LABELS lazy_functional)
add_test(NAME lazy_benchmark_b2 COMMAND benchmark_ipc_b2)
set_tests_properties(lazy_benchmark_b2 PROPERTIES TIMEOUT 180 LABELS lazy_benchmark)
foreach(point init_before_ready init_object_created pub_slot_claimed sub_slot_claimed
    pub_mask_set pub_quota_claimed pub_marked_published pub_ring_reserved
    pub_first_enqueued pub_fanout_complete sub_dequeue_reserved sub_last_reader_cleared
    sub_quota_freed sub_close_unadvertised repeated_restart repeated_sub_restart
    repeated_publish_crash_exhaustion recovery_crash reclaim_crash automatic_repair
    pub_data_object_created pub_data_mapped sub_data_mapping repeated_data_create_crash)
  add_test(NAME lazy_fault_${point} COMMAND test_fault_injection_b2 ${point})
  set_tests_properties(lazy_fault_${point} PROPERTIES TIMEOUT 360 LABELS lazy_fault)
endforeach()
endif()

# B3: pagefile section handles pinned independently of mapped views on Windows;
# POSIX retains B2's lazy shm_open backing. Separate wire/object namespace.
if(NMIPC_BUILD_AB)
add_segmented_library(nmipc_handles)
target_compile_definitions(nmipc_handles PUBLIC NMIPC_LAZY_SEGMENTS NMIPC_HANDLE_SEGMENTS)
add_segmented_library(nmipc_handles_fault)
target_compile_definitions(nmipc_handles_fault PUBLIC NMIPC_LAZY_SEGMENTS NMIPC_HANDLE_SEGMENTS PRIVATE NMIPC_TEST_FAULTS)
foreach(t test_lazy_segments test_ab_isolation test_process_scale test_process_churn test_max_endpoints benchmark_ipc test_rate_mix)
  add_ab_exe(${t}_b3 ${t} nmipc_handles)
endforeach()
add_ab_exe(test_fault_injection_b3 test_fault_injection nmipc_handles_fault)
add_ab_exe(test_rate_mix_a test_rate_mix nmipc)
target_compile_definitions(test_rate_mix_a PRIVATE NMIPC_RATE_COMPARE)
add_ab_exe(test_rate_mix_b test_rate_mix nmipc_segmented)
add_ab_exe(test_rate_mix_b2 test_rate_mix nmipc_lazy)
foreach(variant a b b2 b3)
  add_test(NAME compare_rate_${variant} COMMAND test_rate_mix_${variant})
  set_tests_properties(compare_rate_${variant} PROPERTIES TIMEOUT 120 LABELS handles_rate)
endforeach()
if(WIN32)
  add_ab_exe(test_handles_lifecycle test_handles_lifecycle nmipc_handles)
  add_test(NAME handles_section_lifecycle COMMAND test_handles_lifecycle)
  set_tests_properties(handles_section_lifecycle PROPERTIES TIMEOUT 120 LABELS handles_functional)
endif()
add_test(NAME handles_lifetime_b3 COMMAND test_lazy_segments_b3)
add_test(NAME handles_isolation_b3 COMMAND test_ab_isolation_b3)
add_test(NAME handles_scale16_b3 COMMAND test_process_scale_b3 16 4)
add_test(NAME handles_scale32_b3 COMMAND test_process_scale_b3 32 8)
add_test(NAME handles_scale64_b3 COMMAND test_process_scale_b3 64 64)
add_test(NAME handles_grouped_b3 COMMAND test_max_endpoints_b3)
add_test(NAME handles_churn12345_b3 COMMAND test_process_churn_b3 12345)
add_test(NAME handles_churn67890_b3 COMMAND test_process_churn_b3 67890)
add_test(NAME handles_benchmark_b3 COMMAND benchmark_ipc_b3)
set_tests_properties(handles_lifetime_b3 PROPERTIES TIMEOUT 120 LABELS lazy_lifetime)
set_tests_properties(handles_isolation_b3 handles_scale16_b3 handles_scale32_b3 handles_scale64_b3
  handles_grouped_b3 handles_churn12345_b3 handles_churn67890_b3 PROPERTIES TIMEOUT 360 LABELS handles_functional)
set_tests_properties(handles_benchmark_b3 PROPERTIES TIMEOUT 180 LABELS handles_benchmark)
set(B3_FAULT_POINTS init_before_ready init_object_created pub_slot_claimed sub_slot_claimed
  pub_mask_set pub_quota_claimed pub_marked_published pub_ring_reserved
  pub_first_enqueued pub_fanout_complete sub_dequeue_reserved sub_last_reader_cleared
  sub_quota_freed sub_close_unadvertised repeated_restart repeated_sub_restart
  repeated_publish_crash_exhaustion recovery_crash reclaim_crash automatic_repair
  pub_data_mapped sub_data_mapping repeated_data_create_crash)
if(WIN32)
  list(APPEND B3_FAULT_POINTS init_data_handle_created)
else()
  list(APPEND B3_FAULT_POINTS pub_data_object_created)
endif()
foreach(point ${B3_FAULT_POINTS})
  add_test(NAME handles_fault_${point} COMMAND test_fault_injection_b3 ${point})
  set_tests_properties(handles_fault_${point} PROPERTIES TIMEOUT 360 LABELS handles_fault)
endforeach()
endif()

# B4 reserve/commit: separate v8b namespace, same topic/slot capacities as B3.
if(NMIPC_BUILD_AB)
add_segmented_library(nmipc_reserve)
target_compile_definitions(nmipc_reserve PUBLIC NMIPC_LAZY_SEGMENTS NMIPC_HANDLE_SEGMENTS NMIPC_RESERVE_SEGMENTS)
add_segmented_library(nmipc_reserve_fault)
target_compile_definitions(nmipc_reserve_fault PUBLIC NMIPC_LAZY_SEGMENTS NMIPC_HANDLE_SEGMENTS NMIPC_RESERVE_SEGMENTS PRIVATE NMIPC_TEST_FAULTS)
foreach(t test_lazy_segments test_ab_isolation test_process_scale test_process_churn test_max_endpoints benchmark_ipc test_rate_mix test_reserve_growth)
  add_ab_exe(${t}_b4 ${t} nmipc_reserve)
endforeach()
add_ab_exe(test_reserve_growth_b3 test_reserve_growth nmipc_handles)
add_ab_exe(test_commit_failure_b4 test_commit_failure nmipc_reserve_fault)
add_ab_exe(test_fault_injection_b4 test_fault_injection nmipc_reserve_fault)
add_test(NAME reserve_growth_b3 COMMAND test_reserve_growth_b3)
add_test(NAME reserve_growth_b4 COMMAND test_reserve_growth_b4)
add_test(NAME reserve_failure_b4 COMMAND test_commit_failure_b4)
add_test(NAME reserve_lifetime_b4 COMMAND test_lazy_segments_b4)
add_test(NAME reserve_isolation_b4 COMMAND test_ab_isolation_b4)
add_test(NAME reserve_scale16_b4 COMMAND test_process_scale_b4 16 4)
add_test(NAME reserve_scale32_b4 COMMAND test_process_scale_b4 32 8)
add_test(NAME reserve_scale64_b4 COMMAND test_process_scale_b4 64 64)
add_test(NAME reserve_grouped_b4 COMMAND test_max_endpoints_b4)
add_test(NAME reserve_churn12345_b4 COMMAND test_process_churn_b4 12345)
add_test(NAME reserve_churn67890_b4 COMMAND test_process_churn_b4 67890)
add_test(NAME reserve_rate_b4 COMMAND test_rate_mix_b4)
add_test(NAME reserve_benchmark_b4 COMMAND benchmark_ipc_b4)
if(WIN32)
  add_ab_exe(test_handles_lifecycle_b4 test_handles_lifecycle nmipc_reserve)
  add_test(NAME reserve_section_lifecycle_b4 COMMAND test_handles_lifecycle_b4)
  set_tests_properties(reserve_section_lifecycle_b4 PROPERTIES TIMEOUT 120 LABELS reserve_functional)
endif()
set_tests_properties(reserve_growth_b3 reserve_growth_b4 reserve_failure_b4 reserve_lifetime_b4
  reserve_isolation_b4 reserve_scale16_b4 reserve_scale32_b4 reserve_scale64_b4
  reserve_grouped_b4 reserve_churn12345_b4 reserve_churn67890_b4 reserve_rate_b4
  PROPERTIES TIMEOUT 360 LABELS reserve_functional)
set_tests_properties(reserve_benchmark_b4 PROPERTIES TIMEOUT 180 LABELS reserve_benchmark)
foreach(point ${B3_FAULT_POINTS} pub_before_commit pub_after_commit pub_commit_advertised repeated_commit_crash)
  add_test(NAME reserve_fault_${point} COMMAND test_fault_injection_b4 ${point})
  set_tests_properties(reserve_fault_${point} PROPERTIES TIMEOUT 360 LABELS reserve_fault)
endforeach()
endif()

# B5: B4 on-demand backing with independent publisher/FIFO limits (v9b).
if(NMIPC_BUILD_AB)
add_segmented_library(nmipc_capacity)
target_compile_definitions(nmipc_capacity PUBLIC NMIPC_LAZY_SEGMENTS NMIPC_HANDLE_SEGMENTS NMIPC_RESERVE_SEGMENTS NMIPC_CAPACITY_OPTIONS)
add_segmented_library(nmipc_capacity_fault)
target_compile_definitions(nmipc_capacity_fault PUBLIC NMIPC_LAZY_SEGMENTS NMIPC_HANDLE_SEGMENTS NMIPC_RESERVE_SEGMENTS NMIPC_CAPACITY_OPTIONS PRIVATE NMIPC_TEST_FAULTS)
foreach(t test_lazy_segments test_ab_isolation test_process_scale test_process_churn test_max_endpoints benchmark_ipc test_rate_mix test_reserve_growth)
  add_ab_exe(${t}_b5 ${t} nmipc_capacity)
endforeach()
add_ab_exe(test_commit_failure_b5 test_commit_failure nmipc_capacity_fault)
add_ab_exe(test_fault_injection_b5 test_fault_injection nmipc_capacity_fault)
add_ab_exe(test_capacity_options_b5 test_capacity_options nmipc_capacity)
add_test(NAME capacity_options_b5 COMMAND test_capacity_options_b5)
set_tests_properties(capacity_options_b5 PROPERTIES TIMEOUT 120 LABELS capacity_functional)
add_test(NAME capacity_growth_b5 COMMAND test_reserve_growth_b5)
add_test(NAME capacity_failure_b5 COMMAND test_commit_failure_b5)
add_test(NAME capacity_lifetime_b5 COMMAND test_lazy_segments_b5)
add_test(NAME capacity_isolation_b5 COMMAND test_ab_isolation_b5)
add_test(NAME capacity_scale16_b5 COMMAND test_process_scale_b5 16 4)
add_test(NAME capacity_scale32_b5 COMMAND test_process_scale_b5 32 8)
add_test(NAME capacity_scale64_b5 COMMAND test_process_scale_b5 64 64)
add_test(NAME capacity_grouped_b5 COMMAND test_max_endpoints_b5)
add_test(NAME capacity_churn12345_b5 COMMAND test_process_churn_b5 12345)
add_test(NAME capacity_churn67890_b5 COMMAND test_process_churn_b5 67890)
add_test(NAME capacity_rate_b5 COMMAND test_rate_mix_b5)
add_test(NAME capacity_benchmark_b5 COMMAND benchmark_ipc_b5)
if(WIN32)
  add_ab_exe(test_handles_lifecycle_b5 test_handles_lifecycle nmipc_capacity)
  add_test(NAME capacity_section_lifecycle_b5 COMMAND test_handles_lifecycle_b5)
  set_tests_properties(capacity_section_lifecycle_b5 PROPERTIES TIMEOUT 120 LABELS capacity_functional)
endif()
set_tests_properties(capacity_growth_b5 capacity_failure_b5 capacity_lifetime_b5
  capacity_isolation_b5 capacity_scale16_b5 capacity_scale32_b5 capacity_scale64_b5
  capacity_grouped_b5 capacity_churn12345_b5 capacity_churn67890_b5 capacity_rate_b5
  PROPERTIES TIMEOUT 360 LABELS capacity_functional)
set_tests_properties(capacity_benchmark_b5 PROPERTIES TIMEOUT 180 LABELS capacity_benchmark)
foreach(point ${B3_FAULT_POINTS} pub_before_commit pub_after_commit pub_commit_advertised repeated_commit_crash logical_fifo_crash)
  add_test(NAME capacity_fault_${point} COMMAND test_fault_injection_b5 ${point})
  set_tests_properties(capacity_fault_${point} PROPERTIES TIMEOUT 360 LABELS capacity_fault)
endforeach()
endif()

# B6: exact multi-topic application-level fault isolation using B5 unchanged.
if(NMIPC_BUILD_AB)
add_ab_exe(test_multi_topic_b6 test_multi_topic nmipc_capacity)
foreach(case "4;4;4" "16;8;4" "32;16;4" "64;32;4" "32;16;100")
  list(GET case 0 apps)
  list(GET case 1 topics)
  list(GET case 2 rounds)
  add_test(NAME multi_b6_${apps}_${topics}_${rounds} COMMAND test_multi_topic_b6 ${apps} ${topics} ${rounds})
  set_tests_properties(multi_b6_${apps}_${topics}_${rounds} PROPERTIES TIMEOUT 480 LABELS multi_b6)
endforeach()
endif()

# B7: weak process-local topic cache; B5 remains the baseline target.
if(NMIPC_BUILD_AB)
add_segmented_library(nmipc_context)
target_compile_definitions(nmipc_context PUBLIC NMIPC_LAZY_SEGMENTS NMIPC_HANDLE_SEGMENTS NMIPC_RESERVE_SEGMENTS NMIPC_CAPACITY_OPTIONS NMIPC_SHARED_CONTEXT)
add_segmented_library(nmipc_context_fault)
target_compile_definitions(nmipc_context_fault PUBLIC NMIPC_LAZY_SEGMENTS NMIPC_HANDLE_SEGMENTS NMIPC_RESERVE_SEGMENTS NMIPC_CAPACITY_OPTIONS NMIPC_SHARED_CONTEXT PRIVATE NMIPC_TEST_FAULTS)
foreach(t test_lazy_segments test_ab_isolation test_process_scale test_process_churn test_max_endpoints benchmark_ipc test_rate_mix test_reserve_growth test_capacity_options test_multi_topic test_shared_context)
  add_ab_exe(${t}_b7 ${t} nmipc_context)
endforeach()
add_ab_exe(test_shared_context_b5 test_shared_context nmipc_capacity)
add_ab_exe(test_commit_failure_b7 test_commit_failure nmipc_context_fault)
add_ab_exe(test_fault_injection_b7 test_fault_injection nmipc_context_fault)
add_test(NAME context_cache_b5 COMMAND test_shared_context_b5)
add_test(NAME context_cache_b7 COMMAND test_shared_context_b7)
set_tests_properties(context_cache_b5 context_cache_b7 PROPERTIES TIMEOUT 120 LABELS context_compare)
foreach(case "4;4;4" "16;8;4" "32;16;4" "64;32;4" "32;16;100")
  list(GET case 0 apps)
  list(GET case 1 topics)
  list(GET case 2 rounds)
  add_test(NAME multi_b7_${apps}_${topics}_${rounds} COMMAND test_multi_topic_b7 ${apps} ${topics} ${rounds})
  set_tests_properties(multi_b7_${apps}_${topics}_${rounds} PROPERTIES TIMEOUT 480 LABELS multi_b7)
endforeach()
add_test(NAME context_options_b7 COMMAND test_capacity_options_b7)
set_tests_properties(context_options_b7 PROPERTIES TIMEOUT 120 LABELS context_functional)
add_test(NAME context_growth_b7 COMMAND test_reserve_growth_b7)
add_test(NAME context_failure_b7 COMMAND test_commit_failure_b7)
add_test(NAME context_lifetime_b7 COMMAND test_lazy_segments_b7)
add_test(NAME context_isolation_b7 COMMAND test_ab_isolation_b7)
add_test(NAME context_scale16_b7 COMMAND test_process_scale_b7 16 4)
add_test(NAME context_scale32_b7 COMMAND test_process_scale_b7 32 8)
add_test(NAME context_scale64_b7 COMMAND test_process_scale_b7 64 64)
add_test(NAME context_grouped_b7 COMMAND test_max_endpoints_b7)
add_test(NAME context_churn12345_b7 COMMAND test_process_churn_b7 12345)
add_test(NAME context_churn67890_b7 COMMAND test_process_churn_b7 67890)
add_test(NAME context_rate_b7 COMMAND test_rate_mix_b7)
add_test(NAME context_benchmark_b7 COMMAND benchmark_ipc_b7)
if(WIN32)
  add_ab_exe(test_handles_lifecycle_b7 test_handles_lifecycle nmipc_context)
  add_test(NAME context_section_lifecycle_b7 COMMAND test_handles_lifecycle_b7)
  set_tests_properties(context_section_lifecycle_b7 PROPERTIES TIMEOUT 120 LABELS context_functional)
endif()
set_tests_properties(context_growth_b7 context_failure_b7 context_lifetime_b7
  context_isolation_b7 context_scale16_b7 context_scale32_b7 context_scale64_b7
  context_grouped_b7 context_churn12345_b7 context_churn67890_b7 context_rate_b7
  PROPERTIES TIMEOUT 360 LABELS context_functional)
set_tests_properties(context_benchmark_b7 PROPERTIES TIMEOUT 180 LABELS context_benchmark)
foreach(point ${B3_FAULT_POINTS} pub_before_commit pub_after_commit pub_commit_advertised repeated_commit_crash logical_fifo_crash)
  add_test(NAME context_fault_${point} COMMAND test_fault_injection_b7 ${point})
  set_tests_properties(context_fault_${point} PROPERTIES TIMEOUT 360 LABELS context_fault)
endforeach()
endif()

# B8: installable candidate using the B7 cache, same v9b wire ABI as B5.
# Explicit opt-in: default production A target is unchanged.
if(NMIPC_BUILD_AB)
target_compile_definitions(nmipc_context PUBLIC NMIPC_STABLE_API)
target_compile_definitions(nmipc_context_fault PUBLIC NMIPC_STABLE_API)
if(NOT NMIPC_INSTALL_B9)
include(GNUInstallDirs)
include(CMakePackageConfigHelpers)
set_property(TARGET nmipc_context PROPERTY EXPORT_NAME ipc)
set_property(TARGET nmipc_context PROPERTY INTERFACE_INCLUDE_DIRECTORIES
  "$<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/include>;$<INSTALL_INTERFACE:${CMAKE_INSTALL_INCLUDEDIR}>")
target_compile_features(nmipc_context PUBLIC cxx_std_11)
if(UNIX AND NOT APPLE AND RT_LIBRARY)
  set_property(TARGET nmipc_context PROPERTY INTERFACE_LINK_LIBRARIES "Threads::Threads;rt")
endif()
add_library(nmipc::ipc ALIAS nmipc_context)
install(TARGETS nmipc_context EXPORT nmipcTargets ARCHIVE DESTINATION ${CMAKE_INSTALL_LIBDIR})
install(DIRECTORY include/ DESTINATION ${CMAKE_INSTALL_INCLUDEDIR})
install(EXPORT nmipcTargets NAMESPACE nmipc:: DESTINATION ${CMAKE_INSTALL_LIBDIR}/cmake/nmipc)
configure_package_config_file(cmake/nmipcConfig.cmake.in
  "${CMAKE_CURRENT_BINARY_DIR}/nmipcConfig.cmake"
  INSTALL_DESTINATION ${CMAKE_INSTALL_LIBDIR}/cmake/nmipc)
write_basic_package_version_file("${CMAKE_CURRENT_BINARY_DIR}/nmipcConfigVersion.cmake"
  VERSION ${PROJECT_VERSION} COMPATIBILITY SameMajorVersion)
install(FILES "${CMAKE_CURRENT_BINARY_DIR}/nmipcConfig.cmake"
  "${CMAKE_CURRENT_BINARY_DIR}/nmipcConfigVersion.cmake"
  DESTINATION ${CMAKE_INSTALL_LIBDIR}/cmake/nmipc)
endif() # B8 install
add_test(NAME mixed_b5_b8 COMMAND test_multi_topic_b7 16 8 4 $<TARGET_FILE:test_multi_topic_b6>)
set_tests_properties(mixed_b5_b8 PROPERTIES TIMEOUT 480 LABELS b8_validation)
add_test(NAME soak_b8 COMMAND test_multi_topic_b7 32 16 1000)
set_tests_properties(soak_b8 PROPERTIES TIMEOUT 600 LABELS b8_validation)
endif()

# B9 stage 1: internal connection primitive; B8 APIs/ABI are not changed.
option(NMIPC_BUILD_B9 "Build B9 isolated SPSC connection qualification" OFF)
if(NMIPC_BUILD_B9)
  add_executable(test_b9_connection tests/test_b9_connection.cpp tests/process_util.cpp)
  target_compile_definitions(test_b9_connection PRIVATE NMIPC_TEST_FAULTS)
  target_link_libraries(test_b9_connection PRIVATE Threads::Threads)
  if(WIN32)
    target_sources(test_b9_connection PRIVATE src/os_layer_win32.cpp)
    target_compile_definitions(test_b9_connection PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN _CRT_SECURE_NO_WARNINGS)
    target_compile_options(test_b9_connection PRIVATE /W4 /wd4324)
  else()
    target_sources(test_b9_connection PRIVATE src/os_layer_posix.cpp)
    if(RT_LIBRARY)
      target_link_libraries(test_b9_connection PRIVATE ${RT_LIBRARY})
    endif()
    target_compile_options(test_b9_connection PRIVATE -Wall -Wextra -Wpedantic)
  endif()
  foreach(point basic multi process_payload slow data_before_commit data_after_commit take_before_commit take_after_commit
                return_before_commit return_after_commit collect_before_commit collect_after_commit)
    add_test(NAME b9_${point} COMMAND test_b9_connection ${point})
    set_tests_properties(b9_${point} PROPERTIES TIMEOUT 90 LABELS b9_connection)
  endforeach()
endif()

# B9 stage 2: generation-scoped, crash-replayable shared ownership ledger.
if(NMIPC_BUILD_B9)
  add_executable(test_b9_ownership tests/test_b9_ownership.cpp tests/process_util.cpp)
  target_compile_definitions(test_b9_ownership PRIVATE NMIPC_TEST_FAULTS)
  target_link_libraries(test_b9_ownership PRIVATE Threads::Threads)
  if(WIN32)
    target_sources(test_b9_ownership PRIVATE src/os_layer_win32.cpp)
    target_compile_definitions(test_b9_ownership PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN _CRT_SECURE_NO_WARNINGS)
    target_compile_options(test_b9_ownership PRIVATE /W4 /wd4324)
  else()
    target_sources(test_b9_ownership PRIVATE src/os_layer_posix.cpp)
    if(RT_LIBRARY)
      target_link_libraries(test_b9_ownership PRIVATE ${RT_LIBRARY})
    endif()
    target_compile_options(test_b9_ownership PRIVATE -Wall -Wextra -Wpedantic)
  endif()
  foreach(point slow generation dual_fault recover_pub recover_sub scale16 scale64
                pub:owner_loan pub:owner_sealed pub:owner_pin_reserved
                pub:data_before_commit pub:data_after_commit sub:owner_held_before_dequeue
                sub:owner_held_after_dequeue sub:owner_returned sub:return_before_commit sub:return_after_commit)
    string(REPLACE ":" "_" case_name "${point}")
    add_test(NAME b9_ownership_${case_name} COMMAND test_b9_ownership ${point})
    set_tests_properties(b9_ownership_${case_name} PROPERTIES TIMEOUT 180 LABELS b9_ownership)
  endforeach()
endif()

# B9 integration candidate: public B8 API, independent v10b wire namespace.
if(NMIPC_BUILD_B9)
  add_library(nmipc_b9 STATIC src/shm_ipc.cpp)
  target_compile_definitions(nmipc_b9 PUBLIC NMIPC_B9_BACKEND NMIPC_SEGMENTED NMIPC_LAZY_SEGMENTS NMIPC_HANDLE_SEGMENTS NMIPC_RESERVE_SEGMENTS NMIPC_CAPACITY_OPTIONS NMIPC_SHARED_CONTEXT NMIPC_STABLE_API)
  target_include_directories(nmipc_b9 PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/include)
  target_link_libraries(nmipc_b9 PUBLIC Threads::Threads)
  if(WIN32)
    target_sources(nmipc_b9 PRIVATE src/os_layer_win32.cpp)
    target_compile_definitions(nmipc_b9 PUBLIC NOMINMAX WIN32_LEAN_AND_MEAN _CRT_SECURE_NO_WARNINGS)
  else()
    target_sources(nmipc_b9 PRIVATE src/os_layer_posix.cpp)
    if(RT_LIBRARY)
      target_link_libraries(nmipc_b9 PUBLIC ${RT_LIBRARY})
    endif()
  endif()
  foreach(t test_capacity_options test_shared_context test_reserve_growth test_lazy_segments test_ab_isolation test_process_scale test_process_churn test_max_endpoints test_rate_mix test_multi_topic benchmark_ipc)
    add_executable(${t}_b9 tests/${t}.cpp tests/process_util.cpp)
    target_link_libraries(${t}_b9 PRIVATE nmipc_b9)
  endforeach()
  foreach(t test_capacity_options test_shared_context test_reserve_growth test_lazy_segments test_ab_isolation test_max_endpoints test_rate_mix)
    add_test(NAME b9_api_${t} COMMAND ${t}_b9)
    set_tests_properties(b9_api_${t} PROPERTIES TIMEOUT 180 LABELS b9_api)
  endforeach()
  foreach(n 16 32 64)
    add_test(NAME b9_api_scale${n} COMMAND test_process_scale_b9 ${n} ${n})
    set_tests_properties(b9_api_scale${n} PROPERTIES TIMEOUT 300 LABELS b9_api)
  endforeach()
  foreach(seed 12345 67890)
    add_test(NAME b9_api_churn${seed} COMMAND test_process_churn_b9 ${seed})
    set_tests_properties(b9_api_churn${seed} PROPERTIES TIMEOUT 360 LABELS b9_api)
  endforeach()
  add_test(NAME b9_api_multi COMMAND test_multi_topic_b9 32 16 100)
  set_tests_properties(b9_api_multi PROPERTIES TIMEOUT 480 LABELS b9_api)
  add_test(NAME b9_api_benchmark COMMAND benchmark_ipc_b9)
  set_tests_properties(b9_api_benchmark PROPERTIES TIMEOUT 180 LABELS b9_api)
endif()
if(NMIPC_BUILD_B9)
  add_library(nmipc_b9_fault STATIC src/shm_ipc.cpp)
  get_target_property(B9_DEFS nmipc_b9 INTERFACE_COMPILE_DEFINITIONS)
  target_compile_definitions(nmipc_b9_fault PUBLIC ${B9_DEFS} PRIVATE NMIPC_TEST_FAULTS)
  target_include_directories(nmipc_b9_fault PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/include)
  target_link_libraries(nmipc_b9_fault PUBLIC Threads::Threads)
  if(WIN32)
    target_sources(nmipc_b9_fault PRIVATE src/os_layer_win32.cpp)
  else()
    target_sources(nmipc_b9_fault PRIVATE src/os_layer_posix.cpp)
    if(RT_LIBRARY)
      target_link_libraries(nmipc_b9_fault PUBLIC ${RT_LIBRARY})
    endif()
  endif()
  add_executable(test_b9_integration tests/test_b9_integration.cpp tests/process_util.cpp)
  target_compile_definitions(test_b9_integration PRIVATE NMIPC_TEST_FAULTS)
  target_link_libraries(test_b9_integration PRIVATE nmipc_b9_fault)
  foreach(point mixed mixed16 typed hung_init partial automatic pub:b9_pub_claimed pub:b9_pub_mapped
    pub:pub_before_commit pub:pub_after_commit pub:pub_commit_advertised pub:b9_loaned
    pub:b9_payload_half pub:b9_sealed pub:b9_pin_reserved pub:b9_before_ticket
    pub:b9_after_ticket pub:b9_pub_retired sub:b9_sub_claimed sub:b9_held_before_dequeue
    sub:b9_held_after_dequeue sub:b9_returned sub:b9_sub_unadvertised
    repair:b9_pub_retired repair:b9_reclaim_pin)
    string(REPLACE ":" "_" case_name "${point}")
    add_test(NAME b9_integration_${case_name} COMMAND test_b9_integration ${point})
    set_tests_properties(b9_integration_${case_name} PROPERTIES TIMEOUT 120 LABELS b9_integration)
  endforeach()
  add_executable(test_commit_failure_b9 tests/test_commit_failure.cpp tests/process_util.cpp)
  target_link_libraries(test_commit_failure_b9 PRIVATE nmipc_b9_fault)
  add_test(NAME b9_api_commit_failure COMMAND test_commit_failure_b9)
  set_tests_properties(b9_api_commit_failure PROPERTIES TIMEOUT 120 LABELS b9_api)
  add_test(NAME b9_api_soak COMMAND test_multi_topic_b9 32 16 1000)
  set_tests_properties(b9_api_soak PROPERTIES TIMEOUT 600 LABELS b9_soak)
  if(WIN32)
    add_executable(test_handles_lifecycle_b9 tests/test_handles_lifecycle.cpp tests/process_util.cpp)
    target_link_libraries(test_handles_lifecycle_b9 PRIVATE nmipc_b9)
    add_test(NAME b9_api_section_lifecycle COMMAND test_handles_lifecycle_b9)
    set_tests_properties(b9_api_section_lifecycle PROPERTIES TIMEOUT 120 LABELS b9_api)
  endif()
endif()

if(NMIPC_INSTALL_B9)
  if(NOT TARGET nmipc_b9)
    message(FATAL_ERROR "NMIPC_INSTALL_B9 requires NMIPC_BUILD_B9")
  endif()
  include(GNUInstallDirs)
  include(CMakePackageConfigHelpers)
  set_property(TARGET nmipc_b9 PROPERTY EXPORT_NAME ipc)
  set_property(TARGET nmipc_b9 PROPERTY INTERFACE_INCLUDE_DIRECTORIES
    "$<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/include>;$<INSTALL_INTERFACE:${CMAKE_INSTALL_INCLUDEDIR}>")
  target_compile_features(nmipc_b9 PUBLIC cxx_std_11)
  if(UNIX AND NOT APPLE AND RT_LIBRARY)
    set_property(TARGET nmipc_b9 PROPERTY INTERFACE_LINK_LIBRARIES "Threads::Threads;rt")
  endif()
  add_library(nmipc::ipc ALIAS nmipc_b9)
  install(TARGETS nmipc_b9 EXPORT nmipcTargets ARCHIVE DESTINATION ${CMAKE_INSTALL_LIBDIR})
  install(DIRECTORY include/ DESTINATION ${CMAKE_INSTALL_INCLUDEDIR})
  install(EXPORT nmipcTargets NAMESPACE nmipc:: DESTINATION ${CMAKE_INSTALL_LIBDIR}/cmake/nmipc)
  configure_package_config_file(cmake/nmipcConfig.cmake.in
    "${CMAKE_CURRENT_BINARY_DIR}/nmipcConfig.cmake"
    INSTALL_DESTINATION ${CMAKE_INSTALL_LIBDIR}/cmake/nmipc)
  write_basic_package_version_file("${CMAKE_CURRENT_BINARY_DIR}/nmipcConfigVersion.cmake"
    VERSION ${PROJECT_VERSION} COMPATIBILITY SameMajorVersion)
  install(FILES "${CMAKE_CURRENT_BINARY_DIR}/nmipcConfig.cmake" "${CMAKE_CURRENT_BINARY_DIR}/nmipcConfigVersion.cmake"
    DESTINATION ${CMAKE_INSTALL_LIBDIR}/cmake/nmipc)
endif()
