// ntfs_mft_scanner.hpp — NTFS $MFT 직접 파싱 스캐너 (관리자 권한 + NTFS 전용)
#pragma once

#include <cstdint>
#include <string>

#include "scan_context.hpp"

namespace ds::ntfs {

// volume: "C:" 형태. 성공 시 tree 에 노드를 채우고 result.ok=true.
// 실패(권한 없음/비NTFS/손상) 시 result.ok=false, result.errorCode 설정.
// 취소 시 result.cancelled=true.
ScanResult ScanVolume(ScanContext& ctx, const std::string& volume, uint32_t flags);

// FSCTL_ENUM_USN_DATA 로 활성 레코드 수를 센다 (선택적 사전 집계). 실패 시 0.
uint64_t CountUsnActiveRecords(void* volumeHandle);

}  // namespace ds::ntfs
