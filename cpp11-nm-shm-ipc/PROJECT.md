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
