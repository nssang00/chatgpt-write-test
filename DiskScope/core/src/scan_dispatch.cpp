// scan_dispatch.cpp — 볼륨 스캔 진입점: 파일시스템/권한에 따라 $MFT 스캐너와 Win32 폴백을 고른다.
#include "scan_context.hpp"

#include "scanner_api.h"

#ifdef _WIN32
#  include <windows.h>

#  include <algorithm>

#  include "ntfs_mft_scanner.hpp"
#  include "win32_fallback_scanner.hpp"
#  include "win_util.hpp"
#endif

namespace ds {

#ifdef _WIN32
namespace {

using namespace ds::win;

std::string NormalizeVolume(std::string v) {
  const size_t sep = v.find_first_of("\\/");
  if (sep != std::string::npos) v.resize(sep);
  for (char& c : v) {
    if (c >= 'a' && c <= 'z') c = static_cast<char>(c - 32);
  }
  if (v.size() == 1 && v[0] >= 'A' && v[0] <= 'Z') v.push_back(':');
  return v;
}

}  // namespace

ScanResult RunVolumeScan(ScanContext& ctx, const std::string& volume, uint32_t flags,
                         uint32_t threadCount) {
  ScanResult res;
  const uint64_t t0 = QpcMs();
  const std::string vol = NormalizeVolume(volume);
  if (vol.size() != 2 || vol[1] != ':') {
    res.errorCode = DS_ERR_INVALID_ARG;
    res.error = "지원하지 않는 볼륨 경로입니다. 예: C:";
    return res;
  }

  const std::wstring volW = Utf8ToWide(vol);
  const std::wstring rootPlain = volW + L"\\";

  wchar_t label[128] = {0};
  wchar_t fs[64] = {0};
  DWORD serial = 0, maxComp = 0, fsFlags = 0;
  if (!GetVolumeInformationW(rootPlain.c_str(), label, 128, &serial, &maxComp, &fsFlags, fs, 64)) {
    res.errorCode = DS_ERR_NOT_FOUND;
    res.error = "볼륨을 찾을 수 없습니다: " + vol;
    return res;
  }
  res.label = WideToUtf8(label, static_cast<int>(wcslen(label)));
  res.fsName = WideToUtf8(fs, static_cast<int>(wcslen(fs)));

  ULARGE_INTEGER freeAvail{}, total{}, totalFree{};
  if (GetDiskFreeSpaceExW(rootPlain.c_str(), &freeAvail, &total, &totalFree)) {
    res.totalBytes = total.QuadPart;
    res.freeBytes = freeAvail.QuadPart;
  }
  DWORD spc = 0, bps = 0, npc = 0, tpc = 0;
  if (GetDiskFreeSpaceW(rootPlain.c_str(), &spc, &bps, &npc, &tpc) && spc > 0 && bps > 0) {
    res.clusterSize = static_cast<uint64_t>(spc) * bps;
  }
  ctx.volumeUsedBytes =
      res.totalBytes > totalFree.QuadPart ? res.totalBytes - totalFree.QuadPart : 0;
  ctx.SetCurrentPath(vol + "\\");

  const bool isNtfs = _wcsicmp(fs, L"NTFS") == 0;

  if (isNtfs && (flags & DS_SCAN_FLAG_ALLOW_MFT)) {
    ScanResult mft = ntfs::ScanVolume(ctx, vol, flags);
    if (mft.ok || mft.cancelled) {
      mft.label = res.label;
      mft.fsName = res.fsName;
      mft.totalBytes = res.totalBytes;
      mft.freeBytes = res.freeBytes;
      mft.clusterSize = res.clusterSize;
      return mft;
    }
    // 비관리자/접근 거부/손상 등 → Win32 폴백. 부분 결과를 버리고 처음부터 다시 채운다.
    ctx.tree->Reset(vol);
    ctx.itemsScanned->store(0, std::memory_order_relaxed);
    ctx.filesScanned->store(0, std::memory_order_relaxed);
    ctx.dirsScanned->store(0, std::memory_order_relaxed);
    ctx.bytesSeen->store(0, std::memory_order_relaxed);
    ctx.percent->store(0, std::memory_order_relaxed);
  }

  ScanResult w32 = win32::ScanVolume(ctx, vol, threadCount);
  w32.label = res.label;
  w32.fsName = res.fsName;
  w32.totalBytes = res.totalBytes;
  w32.freeBytes = res.freeBytes;
  w32.clusterSize = res.clusterSize;
  if (!w32.ok && !w32.cancelled) {
    w32.elapsedMs = QpcMs() - t0;
    if (w32.errorCode == 0) w32.errorCode = DS_ERR_SCAN_FAILED;
  }
  return w32;
}

#else  // 비 Windows (리눅스 단위 테스트/CI 빌드용 스텁)

ScanResult RunVolumeScan(ScanContext& ctx, const std::string& volume, uint32_t flags,
                         uint32_t threadCount) {
  (void)ctx;
  (void)volume;
  (void)flags;
  (void)threadCount;
  ScanResult res;
  res.errorCode = DS_ERR_UNSUPPORTED;
  res.error = "볼륨 스캐너는 Windows에서만 동작합니다 (NTFS $MFT / Win32 FindFirstFileEx).";
  return res;
}

#endif

}  // namespace ds
