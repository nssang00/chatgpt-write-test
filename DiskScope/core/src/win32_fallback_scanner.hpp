// win32_fallback_scanner.hpp — 비NTFS/비관리자용 멀티스레드 Win32 스캐너
#pragma once

#include <cstdint>
#include <string>

#include "scan_context.hpp"

namespace ds::win32 {

// FindFirstFileExW(FindExInfoBasic + FIND_FIRST_EX_LARGE_FETCH) 로 디렉터리를 병렬 순회한다.
// threadCount 0 = 자동. 결과 노드는 ctx.tree 에 추가된다 (Finalize 는 호출자가 수행).
ScanResult ScanVolume(ScanContext& ctx, const std::string& volume, uint32_t threadCount);

}  // namespace ds::win32
