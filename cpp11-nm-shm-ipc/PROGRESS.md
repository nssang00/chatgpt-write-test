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
