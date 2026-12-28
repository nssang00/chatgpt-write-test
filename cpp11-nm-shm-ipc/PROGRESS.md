# Progress
- Baseline: B3 commit 5c55a86dc866c8e902b4cb15329ae05f4933fde0, comparison
  run 52262700005 (Windows 136/136, Linux 133/133).
- B4 implementation: v8b, bounded per-slot monotonic activation, Win32
  SEC_RESERVE/VirtualAlloc, Linux posix_fallocate, allocation outside control
  lock, diagnostic activated_chunks, no extra payload objects or handles.
- Local Linux: growth, capacity exhaustion, reuse, injected allocation failure,
  before/after/advertised commit crash, 66 interrupted commits passed.
- Cross-platform comparison and fault tests: completed (see final results below).
- Remaining: Windows real system commit exhaustion, long multi-topic soak,
  capacity API policy, process-local context, and common lock hang handling.
- Full local B4 deterministic suite 28/28, 64:64 process scale 65,536
  deliveries, grouped applications and both churn seeds passed.
- One mixed-rate test run exposed an invalid test assumption: a 32-chunk
  per-publisher quota may exhaust with 60 distinct samples retained by three
  asynchronous receivers. Two immediate reruns passed. Revised the comparison
  quota equally for B3/B4 to 64 (4096 total); keep exact delivery+drop accounting,
  fixed 16-entry rings and separate deterministic quota-exhaustion tests.
- Revised rate-mix: 10/10 local B4 runs passed. Real ENOSPC validated locally
  inside a private mount namespace with an 8 MiB tmpfs: errno 28 returned,
  existing samples intact, another publisher continued, retry succeeded after
  freeing the filler. The host /dev/shm was not modified.
- Added Linux CI private-tmpfs ENOSPC step (Windows uses injected failure).

## Final verified code: 8e8ff4008195e6d4f37518b7c0d702c165852c88
- GitHub Actions 52396815786: Linux 94/94 (21 tests x3 +28 faults +2 benchmarks + isolated ENOSPC); Windows 99/99 (23 x3 +28 +2). All steps successful.
- Existing A regression 52396815798: all 8 jobs successful.
- Windows section 2 MiB: B3 initial 2097152 bytes; B4 initial 0, first loan 65536, full 2097152. Windows 96 complete lifetimes, no handle increase.
- Linux 2 MiB: B3 sparse initial/first loan 0; B4 0/65536; full both 2097152. Real errno 28, survivor and retry passed in CI.
- 64:64 scale median elapsed (B3/B4): Windows 1637/1611 ms; Linux 233/270 ms. P99 RTT us for 16B, 4KiB, 64KiB: Windows B3 78.4/78.1/83.7, B4 79.5/78.6/77.4; Linux B3 3.346/3.686/4.599, B4 3.427/4.568/3.586.
- No production merge. Actual Windows system commit exhaustion remains untested (injected failure passed), memory not decommitted during topic lifetime, capacity API and long multi-topic test remain future work.

## B5 implementation
- Approved independent capacity and FIFO depth; preserve B4 and default A.
- New v9b topic header/ring metadata; independent logical queue ceiling;
  preserve journal and reserve/commit algorithm.
- Local C++11 Linux capacity test passed: exact depths 1/3/7, 100 wraps,
  32/32 defaults, held samples, per-publisher isolation, conflicts and invalid
  inputs. Added exact logical FIFO crash rollback test and cross-platform CI.
