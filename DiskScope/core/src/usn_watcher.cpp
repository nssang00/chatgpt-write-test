// usn_watcher.cpp — USN 저널 변경 감시 구현 (Windows 전용)
#include "usn_watcher.hpp"

#ifdef _WIN32

// win_util.hpp 가 NOMINMAX / WIN32_LEAN_AND_MEAN 을 정의한 뒤 windows.h 를 포함한다.
// (winioctl.h 는 windows.h 의 기본 타입에 의존하므로 windows.h 다음에 포함해야 한다.)
#include "win_util.hpp"
#include <winioctl.h>

#include <cstring>

namespace ds {

struct UsnWatcher::Impl {
  HANDLE vol = INVALID_HANDLE_VALUE;
  USN_JOURNAL_DATA_V0 journal{};
  uint64_t nextUsn = 0;
  std::string volume;
  std::vector<uint8_t> buffer;
};

UsnWatcher::UsnWatcher() : impl_(new Impl()) {}
UsnWatcher::~UsnWatcher() {
  Stop();
  delete impl_;
}

bool UsnWatcher::Start(const std::string& volume, std::string* error) {
  using namespace ds::win;
  Stop();
  impl_->volume = volume;
  impl_->buffer.resize(1 << 16);

  const std::wstring dev = L"\\\\.\\" + Utf8ToWide(volume);
  HANDLE h = CreateFileW(dev.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr,
                         OPEN_EXISTING, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) {
    if (error) *error = "볼륨 핸들을 열지 못했습니다 (관리자 권한 필요).";
    return false;
  }

  DWORD bytes = 0;
  bool haveJournal = DeviceIoControl(h, FSCTL_QUERY_USN_JOURNAL, nullptr, 0, &impl_->journal,
                                     sizeof(impl_->journal), &bytes, nullptr) != FALSE;
  if (!haveJournal) {
    if (GetLastError() == ERROR_JOURNAL_NOT_ACTIVE) {
      CREATE_USN_JOURNAL_DATA cj{};
      cj.MaximumSize = 64ull * 1024 * 1024;  // 64MB
      cj.AllocationDelta = 16ull * 1024 * 1024;
      if (DeviceIoControl(h, FSCTL_CREATE_USN_JOURNAL, &cj, sizeof(cj), nullptr, 0, &bytes,
                          nullptr)) {
        haveJournal = DeviceIoControl(h, FSCTL_QUERY_USN_JOURNAL, nullptr, 0, &impl_->journal,
                                      sizeof(impl_->journal), &bytes, nullptr) != FALSE;
      }
    }
  }
  if (!haveJournal) {
    CloseHandle(h);
    if (error) *error = "USN 저널을 사용할 수 없습니다.";
    return false;
  }

  impl_->nextUsn = impl_->journal.NextUsn;  // 지금 이후의 변경만 수집
  impl_->vol = h;
  return true;
}

void UsnWatcher::Stop() {
  if (impl_ && impl_->vol != INVALID_HANDLE_VALUE) {
    CloseHandle(impl_->vol);
    impl_->vol = INVALID_HANDLE_VALUE;
  }
  if (impl_) impl_->nextUsn = 0;
}

bool UsnWatcher::IsRunning() const { return impl_ && impl_->vol != INVALID_HANDLE_VALUE; }

bool UsnWatcher::Poll(std::vector<UsnEvent>& out) {
  using namespace ds::win;
  if (!IsRunning()) return false;

  READ_USN_JOURNAL_DATA_V0 rj{};
  rj.StartUsn = impl_->nextUsn;
  rj.ReasonMask = USN_REASON_FILE_CREATE | USN_REASON_FILE_DELETE | USN_REASON_RENAME_OLD_NAME |
                  USN_REASON_RENAME_NEW_NAME | USN_REASON_DATA_EXTEND | USN_REASON_DATA_TRUNCATION |
                  USN_REASON_DATA_OVERWRITE | USN_REASON_CLOSE;
  rj.ReturnOnlyOnClose = FALSE;
  rj.Timeout = 0;
  rj.BytesToWaitFor = 0;
  rj.UsnJournalID = impl_->journal.UsnJournalID;

  DWORD bytes = 0;
  if (!DeviceIoControl(impl_->vol, FSCTL_READ_USN_JOURNAL, &rj, sizeof(rj), impl_->buffer.data(),
                       static_cast<DWORD>(impl_->buffer.size()), &bytes, nullptr)) {
    return false;
  }
  if (bytes <= sizeof(USN)) return false;

  USN next = 0;
  std::memcpy(&next, impl_->buffer.data(), sizeof(next));
  impl_->nextUsn = next;

  const size_t before = out.size();
  const uint8_t* p = impl_->buffer.data() + sizeof(USN);
  const uint8_t* end = impl_->buffer.data() + bytes;
  while (p + sizeof(USN_RECORD_V2) <= end) {
    const USN_RECORD_V2* r = reinterpret_cast<const USN_RECORD_V2*>(p);
    if (r->RecordLength == 0 || p + r->RecordLength > end) break;
    if (r->MajorVersion == 2) {
      UsnEvent ev;
      ev.fileRef = r->FileReferenceNumber;
      ev.parentRef = r->ParentFileReferenceNumber;
      ev.usn = r->Usn;
      ev.reason = r->Reason;
      ev.attributes = r->FileAttributes;
      if (r->FileNameLength > 0 &&
          static_cast<DWORD>(r->FileNameOffset) + r->FileNameLength <= r->RecordLength) {
        ev.name = WideToUtf8(reinterpret_cast<const wchar_t*>(p + r->FileNameOffset),
                             static_cast<int>(r->FileNameLength / sizeof(wchar_t)));
      }
      out.push_back(std::move(ev));
    }
    p += r->RecordLength;
  }
  return out.size() > before;
}

}  // namespace ds

#else  // 비 Windows 스텁

namespace ds {

UsnWatcher::UsnWatcher() : impl_(nullptr) {}
UsnWatcher::~UsnWatcher() = default;
bool UsnWatcher::Start(const std::string&, std::string* error) {
  if (error) *error = "USN 감시는 Windows에서만 지원합니다.";
  return false;
}
void UsnWatcher::Stop() {}
bool UsnWatcher::IsRunning() const { return false; }
bool UsnWatcher::Poll(std::vector<UsnEvent>&) { return false; }

}  // namespace ds

#endif
