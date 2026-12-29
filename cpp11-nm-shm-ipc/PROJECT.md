# cpp11-nm-shm-ipc
- C++11, Linux/Windows, brokerless N:M, typed API and zero-copy loan/take.
- Baseline B3: per-topic control, per-publisher data segment, bounded FIFO,
  OS slot liveness and crash journal. Windows payload files prohibited.
- Approved B4 experiment: reserve bounded data range and acquire backing on
  demand, no extra data segments or shared-memory handle transfers. Existing
  topic capacity and API stay compatible at source level. B4 has separate v8b
  wire format; no production merge.
- Acceptance: preserve queued payload, no cross-publisher quota interference,
  bounded growth, reuse without allocating, safe failed commit and process
  death before/after commit, Linux/Windows 64:64 and grouped 128 endpoints,
  compare backing bytes and RTT to B3.
- Build: cmake -S . -B build -DNMIPC_BUILD_AB=ON -DCMAKE_BUILD_TYPE=Release
- CI: cpp11-ipc-reserve.yml; original default regression is cpp11-ipc-ci.yml.
- Windows test-injected allocation failure is not a real system-wide OOM test. Linux also runs a real ENOSPC test only in a private 8 MiB tmpfs mount.

## B5 experiment (v9b)
- Independent per-publisher outstanding message capacity and per-subscriber
  FIFO depth, exact logical limit even for non-power-of-two sizes.
- Typed default 32/32 on new topics, explicit TopicOptions must match an
  existing topic. Optional subscriber-specific depth up to the topic bound.
- B4 backing activation unchanged. Legacy numeric open retains B4 sizing.
- No production merge; separate target nmipc_capacity and CI comparison.

## B6–B8 candidate
- B6: unchanged B5 baseline, 4/16/32/64 independent apps, four PUB/SUB pairs
  each, 4/8/16/32 topics, exact FIFO/fanout, kill two apps retaining samples
  and loans, recovery/restart, zero retained chunks after each phase.
- B7: shared process-local read-only data views and Windows section pins
  per topic, weak lifetime registry; writers, slots and FIFOs independent.
  Same v9b wire layout; no topic-global extra locks, no pipe/UDS.
- B8: opt-in CMake install/export nmipc::ipc, consistent error strings,
  independent installed consumer, mixed B5/B8 process and sustained test.
- Acceptance: all B5 affected tests, GNU/MSVC package consumer, 29 fault
  points, 1000-round soak, actual resource deltas. No production deployment.
- Deferred: changing shared FIFO physical layout, decommit, hang detection;
  these need separate design and qualification. Process crash is not hang.
