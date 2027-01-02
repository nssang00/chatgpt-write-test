// ntfs_mft_scanner.cpp — NTFS $MFT 직접 파싱 초고속 스캐너 (Windows 전용)
//
// 동작 개요
//  1) \\.\C: 볼륨 핸들을 연다 (관리자 권한 필요).
//  2) FSCTL_GET_NTFS_VOLUME_DATA 로 클러스터/레코드 크기, $MFT 시작 LCN, MFT 유효 길이를 얻는다.
//  3) $MFT 레코드 0($MFT 자신)의 무명 $DATA 속성 런리스트를 파싱해 MFT 전체 extent 맵을 만든다.
//     → MFT가 조각나 있어도 레코드 번호 N의 정확한 디스크 위치를 계산할 수 있다.
//  4) MFT를 레코드 순서대로 큰 버퍼(기본 4MB)로 읽으며 각 레코드를 파싱한다.
//     - "FILE" 시그니처 + USA(Update Sequence Array) fixup 검증
//     - $STANDARD_INFORMATION(수정 시각), $FILE_NAME(부모 레코드/이름/네임스페이스),
//       $DATA(크기: resident 는 값 길이, non-resident 는 allocated/real size)
//     - 삭제된 레코드, 확장 레코드, NTFS 메타파일(레코드 24 미만)은 건너뛴다.
//  5) 임시 테이블(레코드 번호 → 부모/이름/크기)을 만든 뒤 레코드 5(루트 ".")부터 BFS로
//     FlatTree에 노드를 추가한다. 부모가 아직 없어도 되고(레코드 순서 무관), 하드링크는
//     대표 이름 하나만 노드로 만든다(중복 합산 방지).
//
// 이 파일은 Windows 헤더에 의존하므로 리눅스 테스트 빌드에서는 제외된다.
#include "ntfs_mft_scanner.hpp"

#ifdef _WIN32

#include "scanner_api.h"  // DS_ERR_* / DS_SCAN_FLAG_* / DS_NODE_INVALID (C ABI 상수)

// win_util.hpp 가 NOMINMAX / WIN32_LEAN_AND_MEAN 을 정의한 뒤 windows.h 를 포함한다.
// (winioctl.h 는 windows.h 의 기본 타입에 의존하므로 windows.h 다음에 포함해야 한다.)
#include "win_util.hpp"
#include <winioctl.h>

#include <algorithm>
#include <cstring>
#include <string>
#include <vector>

namespace ds::ntfs {
namespace {

using namespace ds::win;

constexpr uint32_t kAttrStandardInformation = 0x10;
constexpr uint32_t kAttrFileName = 0x30;
constexpr uint32_t kAttrData = 0x80;
constexpr uint32_t kAttrEnd = 0xFFFFFFFFu;

constexpr uint32_t kRootRecord = 5;      // NTFS 루트 디렉터리 "."
constexpr uint32_t kFirstUserRecord = 24;  // 0~23 은 NTFS 메타파일/예약 레코드

inline uint16_t RdU16(const uint8_t* p) { return static_cast<uint16_t>(p[0] | (p[1] << 8)); }
inline uint32_t RdU32(const uint8_t* p) {
  return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
         (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}
inline uint64_t RdU64(const uint8_t* p) {
  return static_cast<uint64_t>(RdU32(p)) | (static_cast<uint64_t>(RdU32(p + 4)) << 32);
}

// ---------------------------------------------------------------------------
// 데이터 런 (non-resident 속성의 extent 목록)
// ---------------------------------------------------------------------------
struct Run {
  int64_t lcn;          // < 0 이면 sparse
  uint64_t clusters;
};

bool ParseRunList(const uint8_t* p, const uint8_t* end, std::vector<Run>& out) {
  int64_t lcn = 0;
  while (p < end) {
    const uint8_t header = *p++;
    if (header == 0) break;
    const uint32_t lenSize = header & 0x0F;
    const uint32_t offSize = header >> 4;
    if (lenSize == 0 || lenSize > 8 || offSize > 8) return false;
    if (p + lenSize + offSize > end) return false;
    uint64_t len = 0;
    for (uint32_t i = 0; i < lenSize; ++i) len |= static_cast<uint64_t>(p[i]) << (8 * i);
    p += lenSize;
    if (offSize == 0) {
      out.push_back(Run{-1, len});  // sparse run
    } else {
      uint64_t raw = 0;
      for (uint32_t i = 0; i < offSize; ++i) raw |= static_cast<uint64_t>(p[i]) << (8 * i);
      if (offSize < 8 && (raw & (1ull << (offSize * 8 - 1)))) raw |= (~0ull) << (offSize * 8);
      p += offSize;
      lcn += static_cast<int64_t>(raw);
      out.push_back(Run{lcn, len});
    }
    if (len == 0) break;
  }
  return !out.empty();
}

// ---------------------------------------------------------------------------
// $MFT 자체를 읽는 리더 (extent 맵 기반)
// ---------------------------------------------------------------------------
class MftReader {
 public:
  bool Open(HANDLE volume, uint32_t bytesPerCluster, uint64_t mftStartLcn, uint32_t bytesPerRecord,
            uint64_t mftValidData) {
    vol_ = volume;
    bpc_ = bytesPerCluster;
    bpr_ = bytesPerRecord;
    validData_ = mftValidData;
    extents_.clear();
    if (bpc_ == 0 || bpr_ == 0) return false;

    // 1) 레코드 0($MFT)을 MFT 시작 LCN에서 읽어 자체 $DATA 런리스트로 extent 맵을 구성
    std::vector<uint8_t> rec0(bpr_, 0);
    if (ReadVolume(mftStartLcn * bpc_, rec0.data(), rec0.size())) {
      uint8_t* buf = rec0.data();
      if (ApplyFixup(buf, bpr_, 512)) {
        const uint32_t attrOff = RdU16(buf + 0x14);
        uint32_t off = attrOff;
        while (off + 16 <= bpr_) {
          const uint32_t type = RdU32(buf + off);
          if (type == kAttrEnd) break;
          const uint32_t len = RdU32(buf + off + 4);
          if (len < 16 || off + len > bpr_) break;
          const bool nonResident = buf[off + 8] != 0;
          const uint8_t nameLen = buf[off + 9];
          if (type == kAttrData && nonResident && nameLen == 0) {
            const uint16_t runOff = RdU16(buf + off + 32);
            if (runOff < len) {
              std::vector<Run> runs;
              if (ParseRunList(buf + off + runOff, buf + off + len, runs)) {
                uint64_t vcn = 0;
                for (const Run& r : runs) {
                  extents_.push_back(Extent{vcn, r.clusters, r.lcn});
                  vcn += r.clusters;
                }
              }
            }
            break;
          }
          off += len;
        }
      }
    }
    // 2) 런리스트 파싱에 실패하면 MFT가 연속이라고 가정하는 단일 extent로 폴백
    if (extents_.empty()) {
      const uint64_t clusters = (validData_ + bpc_ - 1) / bpc_ + 1;
      extents_.push_back(Extent{0, clusters, static_cast<int64_t>(mftStartLcn)});
    }
    return true;
  }

  uint64_t TotalRecords() const { return validData_ / bpr_; }
  uint32_t RecordSize() const { return bpr_; }

  // MFT 논리 오프셋(레코드 번호 * 레코드 크기)에서 len 바이트를 읽는다.
  bool ReadMft(uint64_t offset, uint8_t* dst, size_t len) const {
    while (len > 0) {
      const uint64_t vcn = offset / bpc_;
      const uint64_t inCluster = offset % bpc_;
      const Extent* ex = nullptr;
      for (const Extent& e : extents_) {
        if (vcn >= e.startVcn && vcn < e.startVcn + e.clusters) {
          ex = &e;
          break;
        }
      }
      if (!ex) return false;
      const uint64_t toExtentEnd = (ex->startVcn + ex->clusters - vcn) * bpc_ - inCluster;
      const size_t chunk = static_cast<size_t>(std::min<uint64_t>(len, toExtentEnd));
      if (ex->lcn < 0) {
        std::memset(dst, 0, chunk);
      } else {
        const uint64_t volOffset =
            static_cast<uint64_t>(ex->lcn) * bpc_ + (vcn - ex->startVcn) * bpc_ + inCluster;
        if (!ReadVolume(volOffset, dst, chunk)) return false;
      }
      offset += chunk;
      dst += chunk;
      len -= chunk;
    }
    return true;
  }

 private:
  struct Extent {
    uint64_t startVcn;
    uint64_t clusters;
    int64_t lcn;
  };

  bool ReadVolume(uint64_t volOffset, uint8_t* dst, size_t len) const {
    size_t done = 0;
    while (done < len) {
      const size_t chunk = std::min<size_t>(len - done, 1u << 20);
      LARGE_INTEGER li;
      li.QuadPart = static_cast<LONGLONG>(volOffset + done);
      if (!SetFilePointerEx(vol_, li, nullptr, FILE_BEGIN)) return false;
      DWORD got = 0;
      if (!ReadFile(vol_, dst + done, static_cast<DWORD>(chunk), &got, nullptr)) return false;
      if (got == 0) return false;
      done += got;
    }
    return true;
  }

  static bool ApplyFixup(uint8_t* rec, uint32_t recSize, uint32_t sectorSize) {
    if (recSize < 0x30 || std::memcmp(rec, "FILE", 4) != 0) return false;
    const uint16_t usaOffset = RdU16(rec + 4);
    const uint16_t usaCount = RdU16(rec + 6);
    if (usaCount == 0 || static_cast<uint32_t>(usaOffset) + static_cast<uint32_t>(usaCount) * 2 > recSize)
      return false;
    const uint16_t usn = RdU16(rec + usaOffset);
    for (uint16_t i = 1; i < usaCount; ++i) {
      const size_t off = static_cast<size_t>(i) * sectorSize - 2;
      if (off + 2 > recSize) break;
      if (RdU16(rec + off) != usn) return false;  // 손상된 레코드
      rec[off] = rec[usaOffset + i * 2];
      rec[off + 1] = rec[usaOffset + i * 2 + 1];
    }
    return true;
  }

  HANDLE vol_ = INVALID_HANDLE_VALUE;
  uint32_t bpc_ = 0;
  uint32_t bpr_ = 0;
  uint64_t validData_ = 0;
  std::vector<Extent> extents_;
};

// ---------------------------------------------------------------------------
// 레코드 파싱 결과
// ---------------------------------------------------------------------------
enum class RecKind { kInvalid, kNotInUse, kExtension, kOk };

struct ParsedRecord {
  uint64_t parentRecord = 0;
  std::string name;
  int namePriority = -1;
  uint64_t logical = 0;
  uint64_t alloc = 0;
  uint64_t lastWrite = 0;
  uint64_t fnReal = 0;
  uint64_t fnAlloc = 0;
  uint32_t fnFlags = 0;
  uint16_t nodeFlags = 0;
  bool isDirectory = false;
  bool hasName = false;
  bool hasData = false;
  bool resident = false;
  bool compressed = false;
  bool sparse = false;
};

RecKind ParseMftRecord(uint8_t* rec, uint32_t recSize, uint32_t sectorSize, ParsedRecord& out) {
  if (recSize < 0x38 || std::memcmp(rec, "FILE", 4) != 0) return RecKind::kInvalid;
  const uint16_t usaOffset = RdU16(rec + 4);
  const uint16_t usaCount = RdU16(rec + 6);
  if (usaCount == 0 || static_cast<uint32_t>(usaOffset) + static_cast<uint32_t>(usaCount) * 2 > recSize)
    return RecKind::kInvalid;
  const uint16_t usn = RdU16(rec + usaOffset);
  for (uint16_t i = 1; i < usaCount; ++i) {
    const size_t off = static_cast<size_t>(i) * sectorSize - 2;
    if (off + 2 > recSize) break;
    if (RdU16(rec + off) != usn) return RecKind::kInvalid;
    rec[off] = rec[usaOffset + i * 2];
    rec[off + 1] = rec[usaOffset + i * 2 + 1];
  }

  const uint16_t flags = RdU16(rec + 0x16);
  if ((flags & 0x0001) == 0) return RecKind::kNotInUse;  // 삭제/미사용 레코드
  const uint64_t baseRef = RdU64(rec + 0x20) & 0x0000FFFFFFFFFFFFull;
  if (baseRef != 0) return RecKind::kExtension;  // 확장 레코드 (기본 레코드 아님)

  out.isDirectory = (flags & 0x0002) != 0;

  uint32_t off = RdU16(rec + 0x14);
  while (off + 16 <= recSize) {
    const uint8_t* a = rec + off;
    const uint32_t type = RdU32(a);
    if (type == kAttrEnd) break;
    const uint32_t len = RdU32(a + 4);
    if (len < 16 || off + len > recSize) break;
    const bool nonResident = a[8] != 0;
    const uint8_t attrNameLen = a[9];
    const uint16_t attrFlags = RdU16(a + 12);

    if (type == kAttrStandardInformation && !nonResident) {
      const uint32_t vlen = RdU32(a + 16);
      const uint16_t voff = RdU16(a + 20);
      if (vlen >= 32 && static_cast<uint32_t>(voff) + 32 <= len) {
        out.lastWrite = RdU64(a + voff + 8);  // 수정 시각
      }
    } else if (type == kAttrFileName && !nonResident) {
      const uint32_t vlen = RdU32(a + 16);
      const uint16_t voff = RdU16(a + 20);
      if (vlen >= 66 && voff + vlen <= len) {
        const uint8_t* v = a + voff;
        const uint64_t parent = RdU64(v + 0) & 0x0000FFFFFFFFFFFFull;
        const uint64_t fnAlloc = RdU64(v + 40);
        const uint64_t fnReal = RdU64(v + 48);
        const uint32_t fnFlags = RdU32(v + 56);
        const uint8_t nameLen = v[64];
        const uint8_t ns = v[65];
        const size_t nameBytes = static_cast<size_t>(nameLen) * 2;
        if (66 + nameBytes <= vlen) {
          // 네임스페이스 우선순위: Win32(1)/Win32&DOS(3) > POSIX(0) > DOS(2)
          const int prio = (ns == 1 || ns == 3) ? 3 : (ns == 0 ? 2 : 1);
          if (prio > out.namePriority) {
            out.namePriority = prio;
            out.parentRecord = parent;
            out.name = WideToUtf8(reinterpret_cast<const wchar_t*>(v + 66), nameLen);
            out.fnAlloc = fnAlloc;
            out.fnReal = fnReal;
            out.fnFlags = fnFlags;
            out.hasName = !out.name.empty();
          }
        }
      }
    } else if (type == kAttrData && attrNameLen == 0) {
      // 무명(기본) 데이터 스트림만 파일 크기로 사용. 명명된 스트림(Zone.Identifier 등)은 무시
      if (!nonResident) {
        const uint32_t vlen = RdU32(a + 16);
        out.logical = vlen;
        out.alloc = 0;
        out.hasData = true;
        out.resident = true;
      } else {
        const uint64_t startVcn = RdU64(a + 16);
        if (startVcn == 0) {  // 크기 필드는 첫 extent(가장 낮은 VCN)에만 유효
          out.logical = RdU64(a + 48);  // real size
          out.alloc = RdU64(a + 40);    // allocated size
          out.hasData = true;
          out.compressed = (attrFlags & 0x0001) != 0 || (attrFlags & 0x8000) != 0;
          out.sparse = (attrFlags & 0x8000) != 0;
        }
      }
    }
    off += len;
  }

  if (!out.hasData && !out.isDirectory) {
    // $DATA 속성이 없는 특수 파일(재분석 지점 등)은 $FILE_NAME 의 크기로 대체
    out.logical = out.fnReal;
    out.alloc = out.fnAlloc;
  }

  if (out.isDirectory) out.nodeFlags |= kFlagDirectory;
  if (out.fnFlags & 0x00000400) out.nodeFlags |= kFlagReparsePoint;
  if (out.fnFlags & 0x00000002) out.nodeFlags |= kFlagHidden;
  if (out.fnFlags & 0x00000004) out.nodeFlags |= kFlagSystem;
  if (out.resident) out.nodeFlags |= kFlagResident;
  if (out.compressed) out.nodeFlags |= kFlagCompressed;
  if (out.sparse) out.nodeFlags |= kFlagSparse;
  // 클라우드 온라인 전용 스텁( OneDrive 등 ): $FILE_NAME 속성의 RECALL_ON_DATA_ACCESS/RECALL_ON_OPEN/OFFLINE
  if (out.fnFlags & 0x00001000u) out.nodeFlags |= kFlagOffline;
  if (out.fnFlags & 0x00400000u) out.nodeFlags |= kFlagCloudRecall;
  if (out.fnFlags & 0x00040000u) out.nodeFlags |= kFlagCloudRecall;
  return RecKind::kOk;
}

// ---------------------------------------------------------------------------
// 임시 레코드 테이블
// ---------------------------------------------------------------------------
struct TempRec {
  uint64_t logical = 0;
  uint64_t alloc = 0;
  uint64_t lastWrite = 0;
  uint32_t parent = 0;
  uint32_t nameOff = 0;
  uint16_t nameLen = 0;
  uint16_t flags = 0;
  uint8_t state = 0;  // 0=빈칸, 1=유효, 2=트리에 매핑됨
};

}  // namespace

uint64_t CountUsnActiveRecords(void* volumeHandle) {
  HANDLE vol = static_cast<HANDLE>(volumeHandle);
  if (vol == INVALID_HANDLE_VALUE) return 0;
  MFT_ENUM_DATA_V0 med{};
  med.StartFileReferenceNumber = 0;
  med.LowUsn = 0;
  med.HighUsn = MAXLONGLONG;
  std::vector<uint8_t> buf(1 << 20);
  uint64_t count = 0;
  for (int iter = 0; iter < 100000; ++iter) {
    DWORD bytes = 0;
    if (!DeviceIoControl(vol, FSCTL_ENUM_USN_DATA, &med, sizeof(med), buf.data(),
                         static_cast<DWORD>(buf.size()), &bytes, nullptr)) {
      break;
    }
    if (bytes <= sizeof(USN)) break;
    const uint8_t* p = buf.data() + sizeof(USN);
    const uint8_t* end = buf.data() + bytes;
    while (p + sizeof(USN_RECORD_V2) <= end) {
      const USN_RECORD_V2* r = reinterpret_cast<const USN_RECORD_V2*>(p);
      if (r->RecordLength == 0) break;
      ++count;
      p += r->RecordLength;
    }
    USN next = 0;
    std::memcpy(&next, buf.data(), sizeof(next));
    if (next == static_cast<USN>(med.StartFileReferenceNumber)) break;
    med.StartFileReferenceNumber = next;
  }
  return count;
}

ScanResult ScanVolume(ScanContext& ctx, const std::string& volume, uint32_t flags) {
  ScanResult res;
  res.mode = "mft";
  const uint64_t t0 = QpcMs();

  const std::wstring dev = L"\\\\.\\" + Utf8ToWide(volume);
  HANDLE hVol = CreateFileW(dev.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                            nullptr, OPEN_EXISTING, 0, nullptr);
  if (hVol == INVALID_HANDLE_VALUE) {
    const DWORD err = GetLastError();
    res.errorCode = (err == ERROR_ACCESS_DENIED) ? DS_ERR_ACCESS : DS_ERR_SCAN_FAILED;
    res.error = "볼륨 핸들을 열 수 없습니다 (관리자 권한이 필요합니다).";
    return res;
  }

  NTFS_VOLUME_DATA_BUFFER vd{};
  DWORD bytes = 0;
  if (!DeviceIoControl(hVol, FSCTL_GET_NTFS_VOLUME_DATA, nullptr, 0, &vd, sizeof(vd), &bytes,
                       nullptr) ||
      vd.BytesPerCluster == 0 || vd.BytesPerFileRecordSegment == 0) {
    CloseHandle(hVol);
    res.errorCode = DS_ERR_UNSUPPORTED;
    res.error = "NTFS 볼륨 정보를 읽지 못했습니다.";
    return res;
  }

  const uint32_t bpc = vd.BytesPerCluster;
  const uint32_t bpr = vd.BytesPerFileRecordSegment;
  const uint32_t sectorSize = vd.BytesPerSector ? vd.BytesPerSector : 512;
  const uint64_t mftStartLcn = static_cast<uint64_t>(vd.MftStartLcn.QuadPart);
  const uint64_t mftValid = static_cast<uint64_t>(vd.MftValidDataLength.QuadPart);

  if (flags & DS_SCAN_FLAG_USN_PREPASS) {
    res.usnActiveRecords = CountUsnActiveRecords(hVol);
  }

  MftReader reader;
  if (!reader.Open(hVol, bpc, mftStartLcn, bpr, mftValid)) {
    CloseHandle(hVol);
    res.errorCode = DS_ERR_SCAN_FAILED;
    res.error = "$MFT 리더를 초기화하지 못했습니다.";
    return res;
  }

  const uint64_t totalRecords = reader.TotalRecords();
  if (totalRecords <= kFirstUserRecord) {
    CloseHandle(hVol);
    res.errorCode = DS_ERR_SCAN_FAILED;
    res.error = "$MFT 레코드가 너무 적습니다.";
    return res;
  }

  std::vector<TempRec> recs(static_cast<size_t>(totalRecords));
  std::string arena;
  arena.reserve(static_cast<size_t>(totalRecords) * 24);

  // ---- 1단계: MFT 레코드 순차 파싱 ----
  const size_t kRecordsPerChunk = 4096;
  std::vector<uint8_t> buffer(static_cast<size_t>(kRecordsPerChunk) * bpr);
  std::vector<uint8_t> recCopy(bpr);
  uint64_t validCount = 0;
  bool readFailed = false;
  ctx.SetCurrentPath(volume + "\\$MFT");

  for (uint64_t chunkStart = kFirstUserRecord; chunkStart < totalRecords; chunkStart += kRecordsPerChunk) {
    if (ctx.IsCancelled()) {
      res.cancelled = true;
      CloseHandle(hVol);
      return res;
    }
    const uint64_t inChunk = std::min<uint64_t>(kRecordsPerChunk, totalRecords - chunkStart);
    const size_t chunkBytes = static_cast<size_t>(inChunk) * bpr;
    if (!reader.ReadMft(chunkStart * bpr, buffer.data(), chunkBytes)) {
      readFailed = true;
      break;
    }
    for (uint64_t i = 0; i < inChunk; ++i) {
      const uint64_t recNo = chunkStart + i;
      std::memcpy(recCopy.data(), buffer.data() + static_cast<size_t>(i) * bpr, bpr);
      ParsedRecord pr;
      const RecKind kind = ParseMftRecord(recCopy.data(), bpr, sectorSize, pr);
      if (kind != RecKind::kOk) continue;
      if (pr.name.empty() || pr.parentRecord == recNo) continue;  // 이름 없음/자기 참조 제외

      TempRec& tr = recs[static_cast<size_t>(recNo)];
      tr.parent = static_cast<uint32_t>(std::min<uint64_t>(pr.parentRecord, 0xFFFFFFFFull));
      tr.nameOff = static_cast<uint32_t>(arena.size());
      tr.nameLen = static_cast<uint16_t>(std::min<size_t>(pr.name.size(), 0xFFFF));
      arena.append(pr.name.data(), tr.nameLen);
      tr.logical = pr.isDirectory ? 0 : pr.logical;
      tr.alloc = pr.isDirectory ? 0 : pr.alloc;
      tr.lastWrite = pr.lastWrite;
      tr.flags = pr.nodeFlags;
      tr.state = 1;
      ++validCount;

      if (!pr.isDirectory) {
        ctx.filesScanned->fetch_add(1, std::memory_order_relaxed);
        ctx.bytesSeen->fetch_add(tr.logical, std::memory_order_relaxed);
      } else {
        ctx.dirsScanned->fetch_add(1, std::memory_order_relaxed);
      }
      ctx.itemsScanned->fetch_add(1, std::memory_order_relaxed);
    }
    ctx.SetPercent(static_cast<uint32_t>(std::min<uint64_t>(
        99, chunkStart * 100 / std::max<uint64_t>(1, totalRecords))));
  }

  CloseHandle(hVol);
  if (readFailed) {
    res.errorCode = DS_ERR_SCAN_FAILED;
    res.error = "$MFT 읽기 도중 오류가 발생했습니다.";
    return res;
  }

  // ---- 2단계: 부모-자식 인접 리스트 구성 ----
  const uint32_t n = static_cast<uint32_t>(recs.size());
  std::vector<uint32_t> firstChild(n, DS_NODE_INVALID);
  std::vector<uint32_t> nextSibling(n, DS_NODE_INVALID);
  std::vector<uint32_t> lastChild(n, DS_NODE_INVALID);
  auto linkChild = [&](uint32_t parent, uint32_t child) {
    if (lastChild[parent] == DS_NODE_INVALID) {
      firstChild[parent] = child;
    } else {
      nextSibling[lastChild[parent]] = child;
    }
    lastChild[parent] = child;
  };
  for (uint32_t r = kFirstUserRecord; r < n; ++r) {
    if (recs[r].state != 1) continue;
    uint32_t p = recs[r].parent;
    if (p == r || p >= n) p = kRootRecord;
    // 재분석 지점(정션/심볼릭 링크)은 하위로 내려가지 않는다
    if (recs[p].state == 1 && (recs[p].flags & kFlagReparsePoint)) continue;
    linkChild(p, r);
  }

  // ---- 3단계: 루트(레코드 5)부터 BFS 로 FlatTree 노드 생성 ----
  FlatTree* tree = ctx.tree;
  std::vector<NodeIdx> mapped(n, kInvalidNode);
  mapped[kRootRecord] = 0;
  std::vector<uint32_t> queue;
  queue.reserve(4096);

  auto addNodeFor = [&](uint32_t r, NodeIdx parentNode) -> NodeIdx {
    const TempRec& tr = recs[r];
    const std::string_view nm(arena.data() + tr.nameOff, tr.nameLen);
    return tree->AddNode(parentNode, nm, tr.logical, tr.alloc, tr.lastWrite, tr.flags);
  };

  // 레코드 5 의 자식들을 루트(볼륨) 아래에 붙인다
  for (uint32_t c = firstChild[kRootRecord]; c != DS_NODE_INVALID; c = nextSibling[c]) {
    queue.push_back(c);
  }
  size_t head = 0;
  while (head < queue.size()) {
    if (ctx.IsCancelled()) {
      res.cancelled = true;
      return res;
    }
    const uint32_t r = queue[head++];
    if (mapped[r] != kInvalidNode || recs[r].state != 1) continue;
    const uint32_t pr = recs[r].parent;
    NodeIdx parentNode = (pr < n) ? mapped[pr] : kInvalidNode;
    if (parentNode == kInvalidNode) {
      // 부모가 매핑되지 않았으면(손상/순환) 트리 루트에 붙인다
      parentNode = 0;
    }
    const NodeIdx idx = addNodeFor(r, parentNode);
    if (idx == kInvalidNode) continue;
    mapped[r] = idx;
    recs[r].state = 2;
    if ((recs[r].flags & kFlagReparsePoint) == 0) {
      for (uint32_t c = firstChild[r]; c != DS_NODE_INVALID; c = nextSibling[c]) queue.push_back(c);
    }
  }

  // ---- 4단계: 루트에서 도달하지 못한 활성 레코드(고아)도 루트 아래로 붙여 크기를 보존 ----
  for (uint32_t r = kFirstUserRecord; r < n; ++r) {
    if (recs[r].state != 1 || mapped[r] != kInvalidNode) continue;
    const NodeIdx idx = addNodeFor(r, 0);
    if (idx == kInvalidNode) continue;
    mapped[r] = idx;
    recs[r].state = 2;
    queue.clear();
    head = 0;
    for (uint32_t c = firstChild[r]; c != DS_NODE_INVALID; c = nextSibling[c]) queue.push_back(c);
    while (head < queue.size()) {
      const uint32_t cr = queue[head++];
      if (mapped[cr] != kInvalidNode || recs[cr].state != 1) continue;
      const uint32_t cpr = recs[cr].parent;
      const NodeIdx cparent = (cpr < n && mapped[cpr] != kInvalidNode) ? mapped[cpr] : idx;
      const NodeIdx cidx = addNodeFor(cr, cparent);
      if (cidx == kInvalidNode) continue;
      mapped[cr] = cidx;
      recs[cr].state = 2;
      if ((recs[cr].flags & kFlagReparsePoint) == 0) {
        for (uint32_t c = firstChild[cr]; c != DS_NODE_INVALID; c = nextSibling[c]) queue.push_back(c);
      }
    }
  }

  res.ok = true;
  res.errorCode = 0;
  res.mode = "mft";
  res.elapsedMs = QpcMs() - t0;
  ctx.SetPercent(99);
  return res;
}

}  // namespace ds::ntfs

#endif  // _WIN32
