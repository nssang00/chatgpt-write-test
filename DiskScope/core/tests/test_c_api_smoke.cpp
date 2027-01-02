// test_c_api_smoke.cpp — 비 Windows 빌드에서 C ABI 경계(인자 검증/상태 전이/JSON 형식)만 점검한다.
// Windows 에서는 실제 볼륨 스캔이 일어나므로 이 테스트를 빌드하지 않는다 (CMake 조건 참고).
#ifndef _WIN32

#include <cstdio>
#include <cstring>
#include <string>

#include "scanner_api.h"

static int g_pass = 0, g_fail = 0;
#define CHECK(c)                                                    \
  do {                                                              \
    if (c) {                                                        \
      ++g_pass;                                                     \
    } else {                                                        \
      ++g_fail;                                                     \
      std::printf("  [FAIL] %s:%d %s\n", __FILE__, __LINE__, #c);   \
    }                                                               \
  } while (0)

int main() {
  std::printf("DiskScope C ABI smoke test (non-Windows stub)\n");

  char* vols = ds_list_volumes();
  CHECK(vols != nullptr);
  CHECK(vols && std::strcmp(vols, "[]") == 0);
  ds_free_buffer(vols);

  DsHandle h = ds_create();
  CHECK(h != nullptr);

  DsProgress p{};
  CHECK(ds_get_progress(h, &p) == DS_OK);
  CHECK(p.state == DS_STATE_IDLE);

  // 비 Windows 스텁 스캐너 → 시작은 되고 곧 FAILED(UNSUPPORTED) 로 끝난다
  DsScanOptions opt{};
  opt.flags = DS_SCAN_FLAG_ALLOW_MFT;
  CHECK(ds_scan_start(h, "c:\\", opt) == DS_OK);
  const int32_t st = ds_scan_wait(h, 5000);
  CHECK(st == DS_STATE_FAILED);

  CHECK(ds_get_progress(h, &p) == DS_OK);
  CHECK(p.state == DS_STATE_FAILED);
  CHECK(p.errorCode == DS_ERR_UNSUPPORTED);

  char* stats = ds_get_volume_stats(h);
  CHECK(stats != nullptr && std::strstr(stats, "\"state\":4") != nullptr);
  ds_free_buffer(stats);

  // v3: 스캔 실패 상태에서도 volume_stats 에 issues 필드가 있고, 새 조회는 not_ready 로 안전하게 거절
  char* stats2 = ds_get_volume_stats(h);
  CHECK(stats2 != nullptr && std::strstr(stats2, "\"issues\":0") != nullptr);
  ds_free_buffer(stats2);
  char* issues = ds_get_scan_issues(h, 0, 10);
  CHECK(issues && std::strstr(issues, "not_ready") != nullptr);
  ds_free_buffer(issues);
  char* hist = ds_get_age_histogram(h, 0, 1767225600000ull);
  CHECK(hist && std::strstr(hist, "not_ready") != nullptr);
  ds_free_buffer(hist);
  CHECK(ds_get_scan_issues(nullptr, 0, 10) == nullptr);
  CHECK(ds_get_age_histogram(nullptr, 0, 1) == nullptr);

  char* err = ds_get_last_error(h);
  CHECK(err != nullptr && std::strlen(err) > 0);
  ds_free_buffer(err);

  // 스캔 미완료 상태의 조회는 not_ready 로 안전하게 거절
  char* kids = ds_get_children(h, 0, 0, 10, DS_SORT_SIZE_DESC);
  CHECK(kids && std::strstr(kids, "not_ready") != nullptr);
  ds_free_buffer(kids);

  DsSearchQuery q{};
  q.flags = DS_SEARCH_INCLUDE_FILES;
  char* sr = ds_search(h, &q);
  CHECK(sr && std::strstr(sr, "not_ready") != nullptr);
  ds_free_buffer(sr);

  char* slice = ds_get_treemap_slice(h, 0, 2, 16, 0.0);
  CHECK(slice && std::strstr(slice, "not_ready") != nullptr);
  ds_free_buffer(slice);

  CHECK(ds_get_children(nullptr, 0, 0, 1, 0) == nullptr);
  CHECK(ds_search(h, nullptr) != nullptr);  // invalid_query JSON
  ds_free_buffer(ds_search(h, nullptr));

  CHECK(ds_tag_category_by_names(h, "C:\\x", nullptr, 0, DS_CAT_ORPHAN_APPDATA) == DS_ERR_INVALID_ARG);

  ds_destroy(h);
  std::printf("\n결과: 통과 %d, 실패 %d\n", g_pass, g_fail);
  return g_fail == 0 ? 0 : 1;
}

#endif  // !_WIN32
