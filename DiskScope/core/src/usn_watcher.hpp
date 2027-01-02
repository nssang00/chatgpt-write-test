// usn_watcher.hpp — 선택적 실시간 변경 감시 (FSCTL_READ_USN_JOURNAL)
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace ds {

struct UsnEvent {
  uint64_t fileRef = 0;    // 파일 참조 번호 (레코드 번호 = 하위 48비트)
  uint64_t parentRef = 0;  // 부모 디렉터리 참조 번호
  uint64_t usn = 0;
  uint32_t reason = 0;     // USN_REASON_*
  uint32_t attributes = 0; // FILE_ATTRIBUTE_*
  std::string name;        // UTF-8
};

// 사용법
//   UsnWatcher w;
//   if (w.Start("C:")) { ... 사용자가 F5/감시 토글을 켠 동안 주기적으로 w.Poll(events) ... }
//   w.Stop();
// 저널이 없으면 FSCTL_CREATE_USN_JOURNAL 로 소량(64MB) 활성화한 뒤 감시를 시작한다.
class UsnWatcher {
 public:
  UsnWatcher();
  ~UsnWatcher();
  UsnWatcher(const UsnWatcher&) = delete;
  UsnWatcher& operator=(const UsnWatcher&) = delete;

  bool Start(const std::string& volume, std::string* error = nullptr);
  void Stop();
  bool IsRunning() const;
  // 마지막 Poll 이후의 변경 이벤트를 out 에 추가. 새 이벤트가 있으면 true.
  bool Poll(std::vector<UsnEvent>& out);

 private:
  struct Impl;
  Impl* impl_ = nullptr;
};

}  // namespace ds
