# Progress
- Baseline: B3 commit 5c55a86dc866c8e902b4cb15329ae05f4933fde0, comparison
  run 52262700005 (Windows 136/136, Linux 133/133).
- B4 implementation: v8b, bounded per-slot monotonic activation, Win32
  SEC_RESERVE/VirtualAlloc, Linux posix_fallocate, allocation outside control
  lock, diagnostic activated_chunks, no extra payload objects or handles.
- Local Linux: growth, capacity exhaustion, reuse, injected allocation failure,
  before/after/advertised commit crash, 66 interrupted commits passed.
- Cross-platform comparison and fault tests: pending Actions.
- Remaining: actual system resource exhaustion tests, long multi-topic soak,
  capacity API policy, process-local context, and common lock hang handling.
- Full local B4 deterministic suite 28/28, 64:64 process scale 65,536
  deliveries, grouped applications and both churn seeds passed.
- One mixed-rate test run exposed an invalid test assumption: a 32-chunk
  per-publisher quota may exhaust with 60 distinct samples retained by three
  asynchronous receivers. Two immediate reruns passed. Revised the comparison
  quota equally for B3/B4 to 64 (4096 total); keep exact delivery+drop accounting,
  fixed 16-entry rings and separate deterministic quota-exhaustion tests.
