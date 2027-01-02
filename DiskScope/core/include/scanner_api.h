/*
 * scanner_api.h — DiskScope ScannerCore C ABI (C# P/Invoke 경계)
 *
 * 규칙
 *  - 모든 문자열은 UTF-8 이며 char* 를 반환하는 함수의 버퍼는 ds_free_buffer() 로 해제한다.
 *  - 전체 트리 JSON 덤프는 제공하지 않는다. 현재 노드의 직계 자식, 줌인 깊이 1~3단계 슬라이스,
 *    Top-N 통계, 검색 결과 페이지만 JSON 으로 반환한다 (수십만~수백만 노드에서도 UI 응답 유지).
 *  - 스캔은 백그라운드 스레드에서 진행되며 ds_get_progress() 로 100ms 간격 폴링한다.
 */
#ifndef DISKSCOPE_SCANNER_API_H
#define DISKSCOPE_SCANNER_API_H

#include <stdint.h>

#if defined(_WIN32)
#  if defined(DS_CORE_EXPORTS)
#    define DS_API __declspec(dllexport)
#  else
#    define DS_API __declspec(dllimport)
#  endif
#else
#  define DS_API __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef void* DsHandle;

/* 노드 인덱스 없음 (루트/전체 트리 지정에도 사용) */
#define DS_NODE_INVALID 0xFFFFFFFFu

/* ---- 스캔 상태 ---- */
#define DS_STATE_IDLE 0
#define DS_STATE_SCANNING 1
#define DS_STATE_COMPLETED 2
#define DS_STATE_CANCELLED 3
#define DS_STATE_FAILED 4

/* ---- 반환 코드 ---- */
#define DS_OK 0
#define DS_ERR_INVALID_ARG -1
#define DS_ERR_BUSY -2
#define DS_ERR_NOT_READY -3   /* 스캔이 완료되지 않음 */
#define DS_ERR_NOT_FOUND -4
#define DS_ERR_UNSUPPORTED -5 /* 이 플랫폼/파일시스템에서는 지원 안 함 */
#define DS_ERR_ACCESS -6
#define DS_ERR_SCAN_FAILED -7

/* ---- 스캔 옵션 flags ---- */
#define DS_SCAN_FLAG_ALLOW_MFT 0x0001u    /* NTFS + 관리자면 $MFT 직접 스캔 (기본 켜기를 권장) */
#define DS_SCAN_FLAG_USN_PREPASS 0x0002u  /* FSCTL_ENUM_USN_DATA 로 활성 레코드 수 사전 집계 */
#define DS_SCAN_FLAG_FAST_USN 0x0004u     /* 예약: USN 저널 기반 빠른 재스캔 (향후) */

/* ---- 카테고리 비트 (flat_tree.hpp 의 NodeCategory 와 동일 값이어야 한다) ---- */
#define DS_CAT_INSTALLER 0x00000001u
#define DS_CAT_TEMP_CACHE 0x00000002u
#define DS_CAT_DEV_CACHE 0x00000004u
#define DS_CAT_APPDATA 0x00000008u
#define DS_CAT_SYSTEM 0x00000010u
#define DS_CAT_MEDIA 0x00000020u
#define DS_CAT_ARCHIVE 0x00000040u
#define DS_CAT_DISK_IMAGE 0x00000080u
#define DS_CAT_DOCUMENT 0x00000100u
#define DS_CAT_DEV_BUILD 0x00000200u
#define DS_CAT_ORPHAN_APPDATA 0x00000400u

/* ---- 검색 flags ---- */
#define DS_SEARCH_INCLUDE_FILES 0x0001u
#define DS_SEARCH_INCLUDE_DIRS 0x0002u
#define DS_SEARCH_MATCH_PATH 0x0004u      /* 부분 문자열을 전체 경로와 비교 */
#define DS_SEARCH_INCLUDE_SCOPE 0x0008u   /* scope 노드 자체도 결과에 포함 */
#define DS_SEARCH_INCLUDE_PATH 0x0010u    /* 결과 항목에 "path" 필드 포함 */

/* ---- 노드 flags 비트 (ds::NodeFlags 와 동일, NodeItem.flags / NodeInfo.flags) ---- */
#define DS_FLAG_DIRECTORY 0x0001u
#define DS_FLAG_HARDLINK_DUPLICATE 0x0010u /* 같은 파일의 추가 하드링크 — 크기 합산에서 제외됨 */
#define DS_FLAG_SPARSE 0x0100u
#define DS_FLAG_CLOUD_RECALL 0x0200u       /* OneDrive 등 온라인 전용 스텁 (재호출 시 다운로드) */
#define DS_FLAG_OFFLINE 0x0400u            /* 오프라인 속성 */

/* ---- 정렬 ---- */
#define DS_SORT_SIZE_DESC 0u
#define DS_SORT_NAME_ASC 1u
#define DS_SORT_ALLOC_DESC 2u
#define DS_SORT_MTIME_DESC 3u

typedef struct DsScanOptions {
  uint32_t flags;       /* DS_SCAN_FLAG_* */
  uint32_t threadCount; /* 0 = 자동 (Win32 폴백 스캐너) */
} DsScanOptions;

typedef struct DsProgress {
  int32_t state;     /* DS_STATE_* */
  int32_t errorCode; /* 0 또는 DS_ERR_* */
  uint32_t percent;  /* 0~100 */
  uint32_t hasPath;  /* currentPath 가 비어있지 않으면 1 */
  uint64_t itemsScanned;
  uint64_t filesScanned;
  uint64_t dirsScanned;
  uint64_t bytesSeen;
  uint64_t elapsedMs;
} DsProgress;

typedef struct DsSearchQuery {
  const char* substring; /* UTF-8, NULL/"" = 모든 항목 */
  const char* extension; /* "exe" / ".exe", NULL = 제한 없음 */
  const char* pathPrefix; /* 예약: 경로 접두 필터 (현재 미사용, NULL) */
  uint32_t categoryMask; /* 0 = 전체, 아니면 (category & mask) != 0 */
  uint32_t scope;        /* DS_NODE_INVALID = 루트부터 */
  uint32_t flags;        /* DS_SEARCH_* */
  uint32_t sortMode;     /* DS_SORT_* */
  uint32_t maxResults;   /* 0 = 제한 없음 */
  uint32_t offset;
  uint64_t minSize; /* logicalSize 하한 */
  uint64_t maxSize; /* 0 = 상한 없음 */
  uint64_t maxMtimeMs; /* 0 = 제한 없음. 아니면 이 unix ms 이전에 수정된 항목만 (오래된 파일 필터) */
} DsSearchQuery;

/* ---- 수명 주기 ---- */
DS_API DsHandle ds_create(void);
DS_API void ds_destroy(DsHandle h);

/* ---- 스캔 ---- */
DS_API int32_t ds_scan_start(DsHandle h, const char* volumeUtf8, DsScanOptions options);
DS_API void ds_scan_cancel(DsHandle h);
/* state != DS_STATE_SCANNING 이 될 때까지 최대 timeoutMs 대기. 현재 state 반환, 타임아웃 시 -1 */
DS_API int32_t ds_scan_wait(DsHandle h, uint32_t timeoutMs);
DS_API int32_t ds_get_progress(DsHandle h, DsProgress* out);
/* 현재 스캔 중인 경로(UTF-8)를 buf 에 복사. 필요 길이(널 포함) 반환 */
DS_API uint32_t ds_get_current_path(DsHandle h, char* buf, uint32_t bufLen);

/* ---- 스캔 결과 메타 ---- */
/* {"mode":"mft|usn|win32","volume":"C:","label":"...","fs":"NTFS","total":N,"free":N,
 *  "cluster":N,"elapsedMs":N,"nodes":N,"files":N,"dirs":N,"logical":N,"alloc":N,
 *  "finalized":true,"error":null} */
DS_API char* ds_get_volume_stats(DsHandle h);

/* 고정/이동식 드라이브 목록 JSON:
 * [{"root":"C:\\","name":"C:","label":"Windows","fs":"NTFS","total":N,"free":N,"fixed":true}] */
DS_API char* ds_list_volumes(void);

/* ---- 트리 탐색 (지연 로딩) ---- */
/* parent 의 직계 자식. offset/limit(<=0 이면 끝까지) 슬라이스.
 * {"parent":N,"total":N,"offset":N,"items":[NodeItem...]}
 * NodeItem = {"i":N,"name":..,"dir":bool,"size":N,"alloc":N,"files":N,"childCount":N,"cat":N,
 *             "ext":"..","mtime":<unix ms>,"flags":N}  (검색 결과엔 옵션으로 "path") */
DS_API char* ds_get_children(DsHandle h, uint32_t parent, int32_t offset, int32_t limit,
                             uint32_t sortMode);

/* 노드 하나의 정보 {"found":true,"i":..,"name":..,"path":..,"dir":..,"size":..,"alloc":..,
 *                  "files":..,"children":..,"cat":..,"ext":..,"mtime":..,"flags":..,"parent":..} */
DS_API char* ds_get_node_info(DsHandle h, uint32_t node);
DS_API char* ds_get_node_path(DsHandle h, uint32_t node);
/* 경로로 노드 찾기 (예: "C:\\Users\\me\\AppData\\Local\\Temp"). 노드 없으면 {"found":false} */
DS_API char* ds_lookup_path_info(DsHandle h, const char* pathUtf8);

/* 검색 (이름/경로 부분 문자열, 확장자, 카테고리, 크기 범위, scope 서브트리, 페이징)
 * {"total":N,"offset":N,"items":[NodeItem...]}  (DS_SEARCH_INCLUDE_PATH 면 path 포함) */
DS_API char* ds_search(DsHandle h, const DsSearchQuery* query);

/* 트리맵/선버스트용 줌 슬라이스:
 *   maxDepth(1~6)    = node 를 포함한 단계 수 (1=자식만, 2=자식+손자 …)
 *   maxChildren(4~128) = 폴더당 자식 상한. 초과한 형제는 {"other":true,"name":"기타 N개",...} 로 합산
 *   minFraction(0~1) = node 크기 대비 이 비율보다 작은 폴더는 자식을 펼치지 않는다
 *                      (화면에 보이지도 않을 작은 타일을 위해 JSON을 낭비하지 않는 가지치기)
 * {"i":N,"name":"C:","size":N,"alloc":N,"cat":N,"ext":"","dir":true,"files":N,"children":[...]} */
DS_API char* ds_get_treemap_slice(DsHandle h, uint32_t node, uint32_t maxDepth,
                                  uint32_t maxChildren, double minFraction);

/* 확장자 통계 Top-N: {"items":[{"ext":"mp4","size":N,"alloc":N,"count":N,"cat":N}]} */
DS_API char* ds_get_extension_stats(DsHandle h, uint32_t topN);

/* 연령대 분포 (QDirStat 식, scope 서브트리의 파일 수정 시각 기준):
 * {"scope":N,"nowMs":N,"bounds":[30,90,180,365,730,1825],
 *  "buckets":[{"label":"30일 이하","maxDays":30,"count":N,"logical":N,"alloc":N}, ... ,{"label":"5년 초과","maxDays":0,...}]} */
DS_API char* ds_get_age_histogram(DsHandle h, uint32_t scope, uint64_t nowMs);

/* 스캔 중 권한 오류 등으로 건너뛴 폴더/항목 목록 (최대 200개 저장, total 은 전체 수):
 * {"total":N,"offset":N,"items":[{"path":"C:\\...","error":"access_denied","code":5}]}
 * 스캔 미완료 시 {"total":0,"offset":0,"items":[],"error":"not_ready"} */
DS_API char* ds_get_scan_issues(DsHandle h, uint32_t offset, uint32_t limit);

/* ---- AppData 고아 폴더 태깅 ----
 * basePath(예: "C:\\Users\\me\\AppData\\Local") 직계 하위 폴더 중 names[] 와 일치(ASCII 대소문자
 * 무시)하는 폴더의 서브트리 전체에 category 비트(예: DS_CAT_ORPHAN_APPDATA)를 부여한다.
 * 반환: 태깅한 폴더 수, basePath/노드를 못 찾으면 음수 DS_ERR_*. */
DS_API int32_t ds_tag_category_by_names(DsHandle h, const char* basePathUtf8, const char* const* names,
                                        uint32_t count, uint32_t category);

/* ---- 메모리 ---- */
DS_API void ds_free_buffer(void* p);
/* 마지막 실패 사유 (UTF-8, ds_free_buffer 로 해제) */
DS_API char* ds_get_last_error(DsHandle h);

#ifdef __cplusplus
}
#endif

#endif /* DISKSCOPE_SCANNER_API_H */
