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

## B5 verified results (code 4648764b002b9eefb6ce7749c2971d0b9ad6ef5a)
- Actions 52412489095: Linux 101/101 (23 functional x3, 29 faults, 2 benchmarks, 1 real ENOSPC), Windows 106/106 (25 functional x3, 29 faults, 2 benchmarks). Both jobs successful.
- Default A regression 52412488933: 8/8 jobs successful.
- Exact capacity/FIFO tests and logical_fifo_crash passed on both OSes.
- 64:64 (128 unique PIDs, 65,536 deliveries) median B4/B5 elapsed:
  Linux 269/272 ms; Windows 2809/2802 ms. Both churn seeds and grouped tests passed.
- P99 RTT (16B / 4KiB / 64KiB, us): Linux B4 4.008/4.118/3.607,
  B5 3.467/3.677/4.078; Windows B4 150.5/145.4/150.4,
  B5 147.6/148.4/146.6. Hosted runner results, not real-time guarantees.
- Backing 2MiB per slot: 0 initially, 65536 bytes first loan,
  2097152 at full occupancy in both versions and OSes.
- Windows 96 lifetimes per version, no handle growth or data files.
- Remaining limits: fixed topic maximum, eagerly allocated ring metadata,
  payload commitment not decommitted until destruction, real Windows
  system commit exhaustion untested, long multi-topic soak still pending.
  Separate v9b namespace; no production merge.

## B6/B7 local verification
- B6 baseline local Linux: 5/5 (4/16/32/64 apps, 4/8/16/32 topics,
  100-round case). 64 apps: 32,056 exact surviving deliveries; 100 rounds:
  408,888 exact deliveries. Each case killed two applications retaining
  8 loans and 8 taken samples, reclaimed 8 pub and 8 sub slots, restarted.
- B7 local Linux: 16 subscribers shared one read view; eight simultaneous
  subscriber threads also shared one view. FD count returned to baseline.
  64-app and 100-round cases passed; no changes to SHM wire layout.
- B8 installs the B7 candidate separately, adds explicit diagnostics and
  mixed-version+1000-round trials. No production merge or deployed change.

## B8 qualification checkpoint (code de64061a8b5c0326b95600bad08dc514e2a7c2cc)
- Actions 52453206080 Linux job 162264044486: 97/97 executions
  (20 multi-topic, 42 context/functional, 29 fault, 1 ENOSPC,
  2 benchmarks, 2 mixed/soak, 1 installed consumer). All successful.
- Linux 1000 rounds, 32 apps/16 topics: 4,095,288 exact survivor deliveries,
  58,515 ms; both 64-app/32-topic 256:256 variants passed.
- Linux read mapping count 16 -> 1; open/mapped FD counts 44/60 (B5)
  vs 44/45 (B8); all returned to baseline. Local A regression 23/23 passed.
- Linux P99 RTT us 16B/4KiB/64KiB B5 3.996/3.565/4.016,
  B8 4.206/4.216/3.205. No claim of consistent latency improvement.
- Windows job 162264044912: 99/99 executions (20 multi-topic,
  45 context/functional, 29 fault, 2 benchmarks, 2 mixed/soak,
  1 installed consumer). All successful. Combined 196/196.
- Windows 1000 rounds: 4,095,288 exact survivor deliveries, 237,637 ms.
  96 section lifetimes returned to initial handle count; no data files.
- Windows 16-subscriber + one-publisher process: handles 1191 -> 167
  (same baseline 51); added handles 1140 -> 116 (-89.8%).
  Other repeats 1185 -> 161 with baseline 45. Unique views 16 -> 1.
- Windows P99 RTT us B5 163.7/165.5/160.5, B8 164.4/164.8/164.4.
- B8 installed external C++11 consumer passes GCC and MSVC; B5/B8
  mixed processes in same topic passed on both OSes.
- Limitations: 1000-round sustained trial is not a 24-hour soak; fixed
  physical FIFO metadata and high-water payload commitment unchanged;
  live-but-hung peer holding topic metadata lock not solved; actual
  Windows system-wide commit exhaustion not exercised. No merge to main.

## B9 stage 1 (experimental)

B8 is retained. Added internal generation-scoped SPSC data/return rings and
publisher-local per-link credits, with independent pause/kill verification.
The public N:M API still uses B8's metadata lock. Lifecycle and crash-safe
payload ownership integration are outstanding; do not deploy as replacement.

### B9 stage 1 qualification (2026-12-29)

Source commit `da20fdb06140e6ba7d86c5dea6fc64e1d74fd810`.
[GitHub Actions run 52496419293](https://github.com/nssang00/chatgpt-write-test/actions/runs/52496419293) completed successfully.
Each job ran 12 cases three times, confirmed against the job logs:

| Platform | Build | Passed | CTest wall time |
| --- | --- | ---: | ---: |
| Ubuntu | Debug | 36/36 | 3.59 s |
| Ubuntu | Release | 36/36 | 2.69 s |
| Windows | Debug | 36/36 | 7.79 s |
| Windows | Release | 36/36 | 8.01 s |
| Total | | 144/144 | |

Includes 8 deterministic pre/post commit kill boundaries, independent-link progress during a live pause and after OS termination, full/empty and counter wrap, stale/duplicate return checks, slow-link isolation, plus 16 producer and 16 consumer child processes with 160,000 checked in-place payloads per scale execution. The fixture pins shared mappings. This result applies to the B9 connection prototype only, not to public N:M discovery, fanout, allocator or crash-safe generation reclamation. B8 remains the current API backend with its shared metadata mutex. The general legacy CI workflow is separate and was not part of this count.

## B9 stage 2: shared ownership and recovery

Implemented the generation-scoped atomic ledger and source-of-truth
receipts, with isolated reference recovery (including recovery interruption)
and actual full N:M fanout. Stage 1 queues remain in use. This is still an
internal qualification target; public B8 API integration, generation naming
and OS-backed automatic discovery/cleanup need a separate implementation.

### B9 stage 2 qualification (2026-12-29)

Source commit `c80459b142e2e530aa284de8d8a8e40c3056746b`.
[Actions run 52502535919](https://github.com/nssang00/chatgpt-write-test/actions/runs/52502535919) completed successfully. 12 stage-1 regression and 17 new ownership tests, each repeated three times per job. Job logs verified:

| Platform | Build | Executions passed | CTest wall time |
| --- | --- | ---: | ---: |
| Ubuntu | Debug | 87/87 | 5.77 s |
| Ubuntu | Release | 87/87 | 5.69 s |
| Windows | Debug | 87/87 | 14.76 s |
| Windows | Release | 87/87 | 15.47 s |
| Total | | 348/348 | |

Local GCC C++11: all 29 cases passed; all 17 new cases also passed with UBSan. 16:16 and 64:64 full fanout, 16 sends per publisher, exact per-source FIFO and payload checks, 4,096 and 65,536 deliveries respectively per scale test. 10 deterministic ownership fault boundaries; two repair interruptions and dual endpoint death; 20,000 sends with held/slow reader; old-generation held sample retained while a distinct pool communicates. No shared topic mutex in this experimental module. It is not the public backend: pre-created mappings and OS-confirmed child exits are provided by the test harness, and automatic discovery, independent registration, actual generation lifetime/backing management, B8 aggregate FIFO/loan semantics, and public API integration remain. The separate legacy CI workflow is excluded from these counts.

## B9 stages 3–6: integrated v10b candidate

Implemented opt-in `nmipc_b9` public API backend, per-slot recovery leases,
generation-tagged receipt/ticket commit, lazy per-publisher B8 data storage
and explicit package install. The production A/B8 targets remain unchanged.
Integrated queues use bounded atomic subscriber ticket slots with per-link
receipts instead of physical SPSC/return rings (prototype tests retained).
See README for the bounded-resource and initialization-lock limitations.

Added mixed schemas and 8B–1MiB full-payload checks (4/16 applications),
typed multi-topic endpoints, exact commit/partial fanout, paused registration/
allocation/publish/receive/return/retire/recovery boundaries, automatic
recovery, real ENOSPC request and old regression workloads. Final cross-
platform qualification will be recorded from Actions logs.

### B9 stages 3–6 qualification (2026-12-29)

Source commit `04c5148a2540af5371232d0be3891f586e5b0037`.
[Actions run 52506439719](https://github.com/nssang00/chatgpt-write-test/actions/runs/52506439719): all four jobs completed successfully; job logs verified.

| OS | Build | Short (3 repeats) | 1000-round soak | Soak internal elapsed |
| --- | --- | ---: | ---: | ---: |
| Ubuntu | Release | 207/207 | 1/1 | 60.279 s |
| Ubuntu | Debug | 207/207 | 1/1 | 61.252 s |
| Windows | Release | 210/210 | 1/1 | 236.837 s |
| Windows | Debug | 210/210 | 1/1 | 248.255 s |
| Total | | 834/834 | 4/4 | |

838 B9 CTest executions passed (including retained prototype regressions and the four soaks). Additional B8 comparison tests (8), external installed C++11 consumer tests (4), and actual Linux ENOSPC tests (2) also passed; not counted in the 838. Each soak used 32 application processes, 16 topics, 128 publishers, 128 subscribers, 1000 rounds, two killed apps, recovered 8 publishers/8 subscribers/8 loans and exactly 4,095,288 expected survivor deliveries. Short mixed-schema payloads covered 8 B, 64 B, 256 B, 1 KiB, 4 KiB, 64 KiB, 256 KiB, 1 MiB, with full payload checks. Separate 64:64 scale coverage is not a 1 MiB fanout test. Local GCC/UBSan: all 25 integrated scenarios passed.

B9 is an opt-in qualification candidate, not a proof of fault-freedom: finite publisher pools, multiple slow readers, live held loans, bounded topic initialization, process-local locks and active/explicit (not idle-background) reclaim remain. B8 is unaffected. The integrated format is intentionally incompatible with B8. Legacy CI is separate.
