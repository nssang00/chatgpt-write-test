// test_c_api_windows.cpp — Windows 빌드에서 ScannerCore.dll 의 C ABI 경계를 점검한다.
//
// 실제 볼륨 스캔($MFT 는 관리자 권한 필요, Win32 폴백은 드라이브 전체 순회)은 CI 에서
// 오래 걸리거나 환경에 의존하므로 하지 않는다. 여기서는 DLL 로드·export·인자 검증·
// 상태 전이·JSON 형식만 확인한다.
#ifdef _WIN32

#include <cstdio>
#include <cstring>
#include <string>

#include "scanner_api.h"

static int g_pass = 0;
static int g_fail = 0;

#define CHECK(cond)                                                        \
  do {                                                                     \
    if (cond) {                                                            \
      ++g_pass;                                                            \
    } else {                                                               \
      ++g_fail;                                                            \
      std::printf("  [FAIL] %s:%d  %s\n", __FILE__, __LINE__, #cond);      \
    }                                                                      \
  } while (0)

#define CHECK_CONTAINS(text, needle)                                       \
  do {                                                                     \
    const char* t_ = (text);                                               \
    const char* n_ = (needle);                                             \
    const bool ok_ = (t_ != nullptr) && (std::strstr(t_, n_) != nullptr);  \
    if (ok_) {                                                             \
      ++g_pass;                                                            \
    } else {                                                               \
      ++g_fail;                                                            \
      std::printf("  [FAIL] %s:%d  %s contains \"%s\"\n", __FILE__,        \
                  __LINE__, #text, n_);                                    \
    }                                                                      \
  } while (0)

int main() {
  std::printf("DiskScope C ABI smoke test (Windows)\n");

  // 1) 드라이브 목록 JSON (ds_list_volumes 는 세션 없이 호출 가능)
  char* vols = ds_list_volumes();
  CHECK(vols != nullptr);
  CHECK_CONTAINS(vols, "[");
  ds_free_buffer(vols);

  // 2) 세션 생성 + 초기 상태
  DsHandle h = ds_create();
  CHECK(h != nullptr);

  DsProgress p{};
  CHECK(ds_get_progress(h, &p) == DS_OK);
  CHECK(p.state == DS_STATE_IDLE);
  CHECK(ds_scan_wait(h, 0) == DS_STATE_IDLE);

  // 3) 스캔 전 볼륨 통계 JSON: finalized=false, state=IDLE
  char* stats = ds_get_volume_stats(h);
  CHECK(stats != nullptr);
  CHECK_CONTAINS(stats, "\"finalized\":false");
  CHECK_CONTAINS(stats, "\"state\":0");
  CHECK_CONTAINS(stats, "\"issues\":0");
  ds_free_buffer(stats);

  // 4) 스캔 완료 전 결과 조회 → not_ready
  char* children = ds_get_children(h, 0, 0, 10, 0);
  CHECK_CONTAINS(children, "not_ready");
  ds_free_buffer(children);

  char* nodeInfo = ds_get_node_info(h, 0);
  CHECK_CONTAINS(nodeInfo, "not_ready");
  ds_free_buffer(nodeInfo);

  char* slice = ds_get_treemap_slice(h, 0, 2, 16, 0.01);
  CHECK_CONTAINS(slice, "not_ready");
  ds_free_buffer(slice);

  char* ext = ds_get_extension_stats(h, 10);
  CHECK_CONTAINS(ext, "not_ready");
  ds_free_buffer(ext);

  // v3: 연령대 분포 / 읽기 실패 목록도 스캔 전에는 not_ready
  char* age = ds_get_age_histogram(h, 0, 1767225600000ull);
  CHECK_CONTAINS(age, "not_ready");
  ds_free_buffer(age);
  char* issues = ds_get_scan_issues(h, 0, 10);
  CHECK_CONTAINS(issues, "not_ready");
  ds_free_buffer(issues);
  DsSearchQuery qMax{};
  qMax.maxMtimeMs = 1767225600000ull;
  char* maxRes = ds_search(h, &qMax);
  CHECK_CONTAINS(maxRes, "not_ready");
  ds_free_buffer(maxRes);

  // 5) 잘못된 인자 검증
  char* search = ds_search(h, nullptr);
  CHECK_CONTAINS(search, "invalid_query");
  ds_free_buffer(search);

  CHECK(ds_tag_category_by_names(h, "C:\\", nullptr, 0, DS_CAT_ORPHAN_APPDATA) == DS_ERR_INVALID_ARG);
  CHECK(ds_scan_start(h, nullptr, DsScanOptions{}) == DS_ERR_INVALID_ARG);

  // 6) 빈 볼륨 이름 거부, 상태는 여전히 IDLE
  DsScanOptions opt{};
  opt.flags = DS_SCAN_FLAG_ALLOW_MFT;
  CHECK(ds_scan_start(h, "", opt) == DS_ERR_INVALID_ARG);

  DsProgress p2{};
  CHECK(ds_get_progress(h, &p2) == DS_OK);
  CHECK(p2.state == DS_STATE_IDLE);

  // 7) 마지막 오류 문자열 버퍼 (비어 있어도 null 이 아님)
  char* lastErr = ds_get_last_error(h);
  CHECK(lastErr != nullptr);
  ds_free_buffer(lastErr);

  ds_destroy(h);

  std::printf("passed=%d failed=%d\n", g_pass, g_fail);
  return g_fail == 0 ? 0 : 1;
}

#endif  // _WIN32
