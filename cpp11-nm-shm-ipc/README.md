# cpp11-nm-shm-ipc

Cross-platform (Linux + Windows), strict C++11, N:M **zero-copy**
shared-memory IPC library in the spirit of iceoryx2.

- **Up to 64 publishers × 64 subscribers** on one named channel.
- **Bounded per-publisher ownership**: one shared pool per channel, with a
  per-slot quota covering both loaned and published chunks. No per-publisher
  data segment or fixed pool partition. The crash journal rebuilds usage
  counters from authoritative chunk descriptors after an interrupted update.
- **No raw pointers in shared memory**: everything crossing a process boundary is a
  `uint32_t` chunk index or slot index.
- **Zero-copy data path**: a publisher borrows a chunk (`LOANED`), writes the payload
  directly into shared memory, and publishes the chunk index into every active
  subscriber's ring. Subscribers read the payload in place and release.
- **Crash-recoverable channel metadata transactions**: queue position changes,
  chunk references, slot registration/reuse and reclamation share a kernel-
  released cross-process lock. A shared journal
  identifies an interrupted publish or dequeue. The first subsequent metadata
  operation repairs it before making any new changes.
- **Zero-copy payload access is outside the metadata lock**. This version
  prioritizes recovery over lock-free progress; metadata calls can contend and
  wait for the lock even though they do not wait for messages or queue space.
- **Crash detection through kernel-released OS locks**:
  - Linux: `shm_open` / `ftruncate` / `mmap` + per-slot `fcntl(F_SETLK)` lock
    files, a `flock(LOCK_EX)` initialization lock and a process-shared
    robust pthread mutex for metadata. The uncontended metadata path avoids
    repeated file-lock system calls. Lock paths use a fixed
    directory instead of each process's TMPDIR.
  - Windows: `CreateFileMappingA` / `MapViewOfFile` + named mutexes and
    a process-local mutex (unchanged metadata locking strategy).
- **Crash recovery** rolls back an uncommitted ring tail, preserves fully
  committed deliveries, recomputes the interrupted publish's reader bits,
  completes an interrupted dequeue reservation, and frees zero-reader chunks.
  `reclaim_dead_peers()` additionally clears dead endpoint slots and references.
  Recovery is repeatable if the repairing process itself dies.
- Ordinary borrows also sweep dead peers periodically (every 256 attempts)
  and immediately retry reclamation if no chunk is free. Slot exhaustion triggers
  reclamation before retrying registration. An idle channel has no background
  recovery thread; invoke `Channel::reclaim(name)` when immediate cleanup is needed.
- **Atomic CAS segment initialization**: header is validated with
  `magic + version + init_state == READY`; `init_state` transitions
  `0 (uninit) -> 1 (initializing) -> 2 (ready)` via atomic CAS, serialized by an
  OS-level init lock (flock lock file / named mutex).
- **Trivially-copyable payload enforcement**:
  `static_assert(std::is_trivially_copyable<T>::value, ...)` on `borrow<T>()`,
  `payload<T>()`, and `publish<T>()`.

## Layout

```
cpp11-nm-shm-ipc/
├── CMakeLists.txt
├── include/shm_ipc/ipc.hpp       # recommended typed API
├── include/shm_ipc/shm_ipc.hpp   # advanced API + shared-memory layout
├── src/
│   ├── shm_ipc.cpp               # channel / publisher / subscriber / reclaim core
│   ├── os_layer.hpp              # platform abstraction
│   ├── os_layer_posix.cpp        # Linux: shm_open/mmap + fcntl(F_SETLK)
│   ├── os_layer_win32.cpp        # Windows: CreateFileMappingA + named Mutex
│   └── name_util.hpp             # deterministic channel naming/hashing
└── tests/
    ├── test_single_process.cpp   # basic pub/sub, refcount, graceful close
    ├── test_nm_mpmc.cpp          # multi-process N:M integrity & counts
    ├── test_publisher_crash.cpp  # kill publisher holding LOANED chunks
    ├── test_subscriber_crash.cpp # kill subscriber holding unread/borrowed chunks
    ├── test_concurrent_init.cpp  # racing segment creation/attachment
    ├── test_bounded_resources.cpp# pool exhaustion, ring overflow, zero leak
    ├── test_typed_api.cpp        # typed API, RAII, capacity and overflow
    ├── test_typed_process.cpp    # typed interprocess exchange and crash cleanup
    ├── test_threaded_churn.cpp   # concurrent threads, slot reuse during traffic
    ├── test_mixed_crash_load.cpp # repeated hard kills under live traffic
    ├── test_fault_injection.cpp  # deterministic crash boundary diagnostics
    ├── process_util.{hpp,cpp}    # cross-platform child process spawn/kill/wait
    └── test_util.hpp / test_macros.hpp
```

## Shared-memory state machine

```
chunk.state_owner (64-bit atomic: high32 = state, low32 = owner token)

FREE --(borrow CAS)--> LOANED --(publish CAS)--> PUBLISHED --(last reader release / reclaim CAS)--> FREE
                         │
                         └─(cancel / publisher death reclaim)--> FREE

reader_mask (64-bit atomic): bit i = subscriber slot i still holds the chunk.
```

- `owner token = (slot_epoch << 8) | publisher_slot`, which distinguishes publisher slot generations until the 24-bit epoch wraps.
- Slot state is packed `(epoch << 32) | state`, with `state ∈ {FREE, CLAIMED, ACTIVE}`.
- Subscriber ring cells carry the subscriber's epoch, so stale entries from a
  previous generation of a recycled slot are discarded on dequeue.
- When a subscriber's bounded ring is full, the publisher drops the message **for
  that slow subscriber only** and clears that subscriber's reader bit (the chunk is
  freed once no reader remains). Overflow does not wait for
  the slow subscriber to consume messages.

## Recommended API (C++11)

Include `shm_ipc/ipc.hpp` and use `shm_ipc::typed`. Only the channel name
and the message type are required. Open subscribers before sending; the
channel does not retain messages for future subscribers.

```cpp
#include "shm_ipc/ipc.hpp"
namespace ipc = shm_ipc::typed;

struct Msg { uint32_t seq; uint32_t value; };

int main() {
  ipc::Subscriber<Msg> sub;
  ipc::Publisher<Msg> pub;
  if (!sub.open("example") || !pub.open("example")) return 1;

  Msg msg = {1, 42};
  auto result = pub.publish(msg);
  if (!result || result.delivered == 0) return 2;
  Msg received;
  if (sub.receive(received)) {
    // received.seq == 1, received.value == 42
  }
}
```

`publish(value)` and `receive(value)` copy one fixed-size message into/out
of shared memory. Use move-only loans and samples for **zero-copy**:

```cpp
if (auto loan = pub.loan()) {
  loan->seq = 2;
  loan->value = 99;
  auto result = loan.publish(); // consumes the loan, even on failure
  // result.accepted, result.delivered
} // An unpublished loan is automatically cancelled.

if (auto sample = sub.take()) {
  // Read sample->seq or sample->value directly in shared memory.
} // Automatically releases the chunk.
```

### Configuration and behavior

- `open("channel")`: default subscriber queue depth 256.
- `open("channel", 64)`: optional queue depth; rounded up to a power of two
  (minimum 2). Pool size is twice the effective queue depth, and payload
  capacity is derived from `sizeof(T)` (minimum 8 bytes). The first opener
  sets the sizes; subsequent openers adopt them. For a pool of N chunks,
  the automatic per-publisher quota is floor(N/2)+1 for N > 2, otherwise 1.
  With the typed API default, N=512 and the quota is 257: a full 256-entry
  subscriber queue still leaves one transient send for that publisher.
  The segment must fit the
  OS shared-memory limit and the library's 2 GiB limit.
- `PublishResult.accepted` indicates whether publishing succeeded, not
  guaranteed delivery. `delivered` counts queues that accepted the message.
  Full queues drop incoming messages for those subscribers. No subscriber
  or a full queue can produce an accepted publish with zero deliveries.
- `loan()`, `take()` and `receive()` do not wait for data/free chunks,
  but may wait for the channel metadata lock. A loan may also fail when
  the publisher quota is full, even if the shared pool has free chunks.
  An empty loan or sample means the operation did not acquire a chunk.
  `last_error()` explains an open failure or detected wrong payload size.
- A channel must use the same message definition in all processes.
  Different payload capacities are rejected on open, and different actual
  payload sizes on receive. Equal-size but incompatible layouts cannot be
  detected. Use different/versioned channel names for different schemas.
  No pointers (including pointer members), strings, containers, or process-
  local handles in a message. Messages must be trivial standard-layout types,
  aligned at most 64 bytes. Initialize every field before publishing a loan.
- Endpoints and guards are thread-affine: use and destroy them on the thread
  that opened the endpoint. A loan/sample keeps its original endpoint and
  mapping alive after the wrapper closes; release guards promptly. Do not
  continue using a payload pointer after publishing/reset/destruction.
- `close()` releases the wrapper's endpoint reference; an endpoint without
  outstanding guards closes immediately. Destructors also close endpoints.
- POSIX named segments persist until `Channel::destroy(name)`; on Windows a
  segment disappears when its last handle closes. Only destroy a channel
  when all participating endpoints (including guards) have stopped.

### Advanced API

The original `shm_ipc/shm_ipc.hpp` API remains available without changing
existing callers: `Channel`, untyped `Publisher`/`Subscriber`, explicit
`ChannelOptions`, chunk indices, manual release, statistics and
`Channel::reclaim(name)` for crash cleanup.

### Compatibility and recovery limits (v4)

Public API signatures stay the same. The **shared-memory format and OS
object names changed** (v4); v1, v2, v3 and v4 endpoints do not communicate even
when given the same channel name. Stop older endpoints and clean up legacy
POSIX objects using their original implementation before migrating. Linux v4
peers must have a compatible pthread mutex ABI. Do not mix
versions or unlink shared memory/lock files while endpoints are active.

The protocol is designed for process termination and committed message
integrity, not exactly-once delivery or persistence. An interrupted publish
may be delivered only to a subset of subscribers. It is not safe against
arbitrary memory corruption, machine power loss, a live indefinitely hung
metadata-lock holder, or using endpoints in forked children without exec.
A hung process needs external supervision/termination; a process death
releases the kernel lock. Endpoints remain thread-affine. Named segments
are intended for mutually trusted local processes.

## Build & Test

```bash
cmake -S cpp11-nm-shm-ipc -B cpp11-nm-shm-ipc/build -DCMAKE_BUILD_TYPE=Release
cmake --build cpp11-nm-shm-ipc/build --parallel
ctest --test-dir cpp11-nm-shm-ipc/build --output-on-failure
```

CI builds Debug and Release with GCC, Clang (Release), and MSVC, runs all tests, and repeats multiprocess and typed API tests to check regressions (`.github/workflows/cpp11-ipc-ci.yml`).

## Deterministic abnormal-termination diagnostics

The optional test-only build pauses child processes at specific state
transitions. The parent terminates them using SIGKILL/TerminateProcess,
calls reclamation, and checks that existing subscribers and a restarted
endpoint can exchange intact messages without reopening the channel. It
also checks for orphaned chunks before closing surviving endpoints.
No fault hooks are compiled into the normal `nmipc` library.

```bash
cmake -S cpp11-nm-shm-ipc -B cpp11-nm-shm-ipc/fault-build -DNMIPC_BUILD_FAULT_TESTS=ON
cmake --build cpp11-nm-shm-ipc/fault-build --config Release --target test_fault_injection
ctest --test-dir cpp11-nm-shm-ipc/fault-build -C Release -L fault_injection --output-on-failure
```

The 21 cases cover object creation, incomplete initialization, slot
claims, interrupted publishing (before and after publication, queue reservation,
partial fanout, completed fanout), interrupted dequeue/release/close,
66 repeated publisher and subscriber deaths across slot reuse, cumulative
pool exhaustion, a second crash during repair/reclamation, two quota-accounting interruption points, and automatic
repair/reclaim without an explicit administrator call. A lost in-flight
message is permitted; permanent queue blockage, a lost fully enqueued
message, failure to send subsequent messages, or resource leaks are failures.

Normal CI also runs concurrent thread/slot churn and repeated forced process
termination under live traffic. Fault diagnostics run separately on Linux
and Windows and report genuine failures, not expected-failure exceptions.

## Application-level validation and performance

Three independent-process workflows are executable via CTest, and require no
additional public API settings:

| Test | Scenario | Required behavior |
| --- | --- | --- |
| app_telemetry | 100 sensor readings, slow subscriber fills its 8-entry queue and is killed | Fast subscriber receives every reading in sequence; restart has an empty queue and receives new data; all 16 chunks return |
| app_service | Request/response on two named channels, service killed while holding a request | Client observes no response, restarts worker and retries the same ID; verifies 100 correlated responses and both pools recover |
| app_frames | 64 KiB frame fanout, one reader killed while holding a frame | Surviving pinned sample remains byte-for-byte intact through 200 new frames; all eight chunks return after release |

The service example retries a side-effect-free calculation; IPC itself does not
provide exactly-once execution or automatic request retries. Applications with
side effects must implement their own idempotency and timeout policy.

```bash
ctest --test-dir cpp11-nm-shm-ipc/build -C Release -L application --output-on-failure
ctest --test-dir cpp11-nm-shm-ipc/build -C Release -L benchmark -V
```

The benchmark reports medians of three runs for 16 B, 4 KiB and 64 KiB
payloads, in both same-process loan/publish/take/release and two-process
request/response round trips. Only a sequence and boundary bytes are touched:
this measures metadata/IPC overhead, not full-payload memory bandwidth.
The application frame test validates every pixel. Timing is informational,
not a hard CI performance threshold.

CI repeats all three application workflows three times per compiler/configuration
in addition to the existing concurrency and crash tests. Linux also runs the
normal tests under UndefinedBehaviorSanitizer. Remaining validation priorities:
long-duration soak and randomized mixed peer restarts, maximum endpoint counts
with independent processes, resource exhaustion or denied permissions at OS
boundaries, and stress on ARM64 Linux / longer Windows workloads. These are
not implied by the current test coverage.

## Publisher quota and scale tests (v4)

The single channel pool is shared on demand; quota does not reserve or
partition memory. A publisher slot is charged once per non-FREE chunk
regardless of how many subscribers reference it. On final release or cancel,
the charge is returned. Published chunks of closed/dead publishers remain
valid until their readers release them. If the slot is reused, previous
generation chunks still count against its capacity until released. This is a
resource cap per slot, not a process-wide limit or a guarantee of allocation
fairness across all publishers. Multiple producers and pinned readers can
still exhaust the entire shared pool. Never reclaim a live reader's sample.

The normal typed API requires no new settings. Advanced callers can use
`ChannelOptions(chunks, bytes, ring, publisher_chunk_limit)` when first
creating a channel; zero selects automatic and an explicit value equal to
the pool size restores the older full-pool behavior. Other attachers adopt
the effective value. Quota rejection returns the existing empty loan /
invalid chunk result. No waiting for subscriber consumption is introduced.

New verification:
- `quota_isolation`: 5 retained chunks (including a directly held sample)
  block the heavy publisher while another sends 100 messages; the final pool
  is fully recovered.
- `quota_reuse`: recycle the exact publisher slot with outstanding published
  chunks; charges survive the generation transition and free on final release.
- `quota_crash`: hard-kill a process holding its full 5-chunk quota while a
  surviving peer communicates, and verify recovery.
- `test_max_endpoints`: 64 publishers and 64 subscribers across 8 independent
  processes; reject a 65th endpoint of each type, verify 256 messages and
  16,384 deliveries, then reuse the slots.
- `test_rate_mix`: 2 publishers and 3 subscribers in independent processes,
  with intended periods of 1/4 and 1/8 ms plus a paused subscriber. Verify
  ordered per-source deliveries, payload checks, exact received+dropped
  accounting, and pool recovery. OS timer granularity is not a pass threshold.
- Fault injection at descriptor allocation/free before quota-counter update.

No changes to the typed send/receive API or lock-free claims. This is a
bounded CI workload, not 24-hour validation.

### Independent-process scaling

The grouped 64:64 endpoint test remains in place. Three additional scale
cases use **one endpoint per actual OS child process**, rather than grouping
several endpoints inside one process.

| CTest case | Publisher processes | Subscriber processes | Published | Expected deliveries |
| --- | ---: | ---: | ---: | ---: |
| scale_16pub_4sub | 16 | 4 | 256 | 1,024 |
| scale_32pub_8sub | 32 | 8 | 512 | 4,096 |
| scale_64pub_64sub | 64 | 64 | 1,024 | 65,536 |

All PIDs must be distinct and every endpoint must be registered before the
start barrier. Each publisher loans and publishes 16 messages at one of four
requested pacing intervals (burst, 1 ms, 3 ms, 7 ms); subscribers verify every
source's exact sequence and checksum with zero dropped messages. Some receivers
also pause intermittently. The 2,048-chunk pool and 2,048-entry rings can hold
the entire stream, so this is a no-overflow concurrency test, not a sustained
throughput benchmark. The maximum case rejects the 65th publisher and
subscriber, and every case verifies complete resource reclamation and a new
connection after the children exit. The original quota/overflow/crash tests
remain separate.

```bash
ctest --test-dir cpp11-nm-shm-ipc/build -C Release -L process_scale --output-on-failure
```

GitHub Actions runs these three cases in the regular matrix and repeats each
three times; UBSan runs each once. No production API or shared-memory layout
changes are required. The requested sleep intervals are not real-time timing
guarantees, and this bounded test is not a 24-hour soak test.

### 128-process crash and restart under live traffic

Two deterministic random seeds exercise 64 independent publisher processes and
64 independent subscriber processes on one channel. In three rounds per run,
the harness hard-kills two randomly selected publishers and two randomly
selected subscribers (12 terminations/restarts per run), while other endpoints
continue communicating at different rates. The permanent witness publisher and
subscriber must exchange a fresh, round-tagged sample after each kill and
before replacement processes are launched. No explicit administrator reclaim
is called; replacement endpoints must reconnect and restore 64:64 without
recreating the segment. A fixed seed reproduces victim selection; actual crash
instruction boundaries are scheduler-dependent, complemented by the separate
21 deterministic fault-injection cases.

During live traffic, dropped or interrupted sends are allowed by the documented
bounded-queue policy, but delivered payloads must pass checksum, sequence and
generation checks. Each replacement must actually send or receive traffic. A
pause/drain barrier then verifies all 4,096 chunks are free while all endpoints
remain open. Finally every publisher sends two more messages, and every
subscriber must receive exactly two sequential, intact samples per publisher
(8,192 total deliveries, zero additional drops), followed by a second full
pool and endpoint reclamation check. No production code or format changes.

```bash
ctest --test-dir cpp11-nm-shm-ipc/build -C Release -L process_churn -V
```

The normal Linux/Windows compiler matrix runs both seeds once and repeats
each three more times. UBSan runs both once. This is a short bounded stress
test, not long-duration soak or a guarantee of lossless delivery during a crash.

## Experimental A/B: separate publisher data segments

Branch `experiment/publisher-segments`, opt-in `-DNMIPC_BUILD_AB=ON`.
The normal `nmipc` library and v4 namespace remain A, while
`nmipc_segmented` (v5b namespace) is B. Do not mix libraries for one
logical channel; they intentionally create different objects.

B has a single control SHM with the existing crash journal, descriptor
table and subscriber FIFOs. The total configured chunk count is divided
equally into 64 fixed publisher-slot partitions. It must be a positive
multiple of 64; the fourth option may further reduce the per-slot
capacity, and zero selects the partition size. The typed API retains
its signature and rounds a small pool up to 64 chunks. For equal-budget
tests, both backends use identical total chunk counts. In B unused
publisher slots reserve their partition; the default 512 chunks allows
only 8 per slot. This is a deliberate experimental policy, not a
production recommendation or a drop-in capacity-equivalent replacement.

Each partition has a distinct OS SHM object. Each attached endpoint
pins all 64 data mappings as read-only, including unused slots, so
committed samples survive publisher death even with Windows pagefile
mappings. A publisher additionally maps its own partition read-write.
The v4 generation/reference rules prevent reusing retained old samples.
The OS view protects accidental subscriber payload writes; it is not
a sandbox or authorization boundary. Control metadata is still shared
and writable, and the common transaction lock is retained to isolate
the effects of physical separation from a lock redesign. An alive but
hung lock owner can still block the topic. A last-holder crash exactly
during a new attach can fail that attach; retry after all incomplete
mappings close. Linux objects persist until explicit channel destroy
(as in A); destroy only with all endpoints closed. B reserves 64 views
per attached endpoint (plus one writer view), which is deliberately
measured as part of this conservative lifetime scheme. Lazy mapping
and split metadata locks remain future work.

Run:
```sh
cmake -S . -B build-ab -DNMIPC_BUILD_AB=ON
cmake --build build-ab --config Release --parallel
ctest --test-dir build-ab -C Release -V -L ab_functional
ctest --test-dir build-ab -C Release -V -L ab_fault
ctest --test-dir build-ab -C Release -V -L ab_benchmark
```

A/B use the same process-scale, grouped endpoint, live kill/restart and
benchmark sources. The isolation test compares automatic capacity and
matched 4-chunk quota (256 total chunks), verifies retained samples
after exact slot reuse, and deliberately attempts an illegal payload
write in a sacrificial subscriber (A permits the write, B faults and
other subscribers see intact data). B fault diagnostics adapt the pool
size to 8 chunks/slot and omit the A-specific global-pool saturation case.
The 64:64 scale and churn tests hold the same total memory and FIFO
configuration. Timings are informational, not latency guarantees.

### B2: on-demand backing and mapping (v6b)

The separate experiment branch `experiment/publisher-segments-lazy` adds
`nmipc_lazy`; A and B1 targets and their namespaces remain available.
B2 retains the same 64 fixed *logical* slot budgets, but creates a physical
data backing only on first successful registration of a publisher slot.
Subscribers initially map only the control segment, then map a read-only
payload segment on first dequeue from that slot. A publisher maps only its
own writable data segment. Views are cached per endpoint until close.
The initialized backing and its name stay stable across slot generations
until channel destroy or a fresh control lifetime; a retained sample is
never overwritten by a new publisher. Thus a long-lived channel that cycles
through all slots may eventually have 64 initialized backings.

* Linux: POSIX SHM data objects, same-user mode 0600.
* Windows: the control is still pagefile SHM; data uses **local temporary
  file-backed shared mappings**. This is intentional: with pagefile-only
  named sections, a publisher could die before the subscriber's first map,
  destroying the data despite an outstanding reference. The backing file
  lives until explicit cleanup, so the receiver may map it after the crash.
  Requires the same user/session and same local fixed-drive TEMP directory.
  Not a persistence/durability guarantee. Files can remain after an
  all-process crash; destroy the channel after peers stop or reopen the
  same topic to remove old lifetime files. Windows may write payload bytes
  to disk, so do not use this experiment for data requiring strict
  memory-only storage. No secure erasure is provided.

Publisher claim/activation are separate short metadata transactions; OS
data creation/open happens between them, while the slot liveness lock
protects a CLAIMED but not advertised publisher. A readiness bit is
committed after the mapping succeeds. Interrupted first creation can be
recreated safely; an already-ready backing is never silently recreated.
Subscriber dequeue commits the reference before releasing the topic lock
and mapping data. On mapping failure the sample is counted as dropped and
its reference released, with last_error available. Publisher close and
dead-publisher reclaim scan just that slot's partition, not all chunks.
The common metadata lock, journal and per-subscriber FIFO still serialize
fanout and reference updates; no guarantee against a live hung owner
inside these critical sections. No new application configuration parameters.

Diagnostics `Stats::data_segments` and `Stats::local_data_mappings` expose
logical ready backing count and endpoint-local data views respectively
(excluding the control view in B1/B2); not OS RSS/commit measurements.
`lazy_lifetime_*` verifies zero initial views, exact received data after
publisher death before first map, slot reuse and cleanup/recreate.
`lazy_fault` includes paused creation/first map with unrelated communication
continuing before kill, plus repeated partial-object creation crashes
across slot reuse. The benchmark additionally reports per-roundtrip
P50/P99/P99.9, including per-sample timing overhead.

```sh
cmake -S . -B build-ab -DNMIPC_BUILD_AB=ON
cmake --build build-ab --config Release --parallel
ctest --test-dir build-ab -C Release -V -L lazy_lifetime
ctest --test-dir build-ab -C Release -V -L lazy_functional
ctest --test-dir build-ab -C Release -V -L lazy_fault
ctest --test-dir build-ab -C Release -V -R "^(ab_benchmark_b|lazy_benchmark_b2)$"
```

### B3 experiment: handle-only Windows section pins

Build with `-DNMIPC_BUILD_AB=ON`, then link `nmipc_handles`. A, B1 and B2
remain separate comparison targets; B3 uses the v7b namespace and version 7.
The public typed API and segmented per-publisher capacity remain unchanged.

* Windows: the topic's 64 named pagefile-backed data sections are created at
  initial topic creation with `CreateFileMapping(INVALID_HANDLE_VALUE, ...)`.
  Every attached endpoint holds 64 **read-only section handles**, but initially
  maps no payload. A publisher maps only its own slot writable (one additional
  handle); subscribers map a slot read-only only on first dequeue. Even a
  passive subscriber with no mapped payload keeps queued data available after
  publisher death. No temporary payload file, remote handle duplication,
  background worker, pipe or broker. Handles/views vanish on last close.
* Linux: same on-demand POSIX SHM backing and lazy view mapping as B2.
* Tradeoff: Windows allocates all 64 section objects at topic initialization;
  pagefile commit reservation is not lazy. Handle count is per endpoint (not
  per process); one subscriber holds 64 handles even with one publisher.
  Subscriber views are cached until close. The common control lock remains.
  This is not durable messaging and does not promise survival after all
  endpoints exit or a machine restart.
* `Stats::local_data_handles` measures Windows payload section handles only,
  not process handle count or memory consumption. `data_segments` measures
  physical backing count (64 in Windows B3, lazy on Linux).
* CI compares A/B1/B2/B3 on the same runners with identical benchmark and
  scale options; capacity, lazy lifetime, slow and paused subscribers, crash
  recovery, exact slot reuse, and Windows section cleanup are checked.

### B4 experiment: bounded reserve/commit data pool

Link `nmipc_reserve` with `-DNMIPC_BUILD_AB=ON`. B3 remains unchanged as
`nmipc_handles`. B4 has its own v8b namespace and version 8.
The maximum logical capacity is unchanged (explicit ChannelOptions or the
existing typed defaults); this is lazy **backing**, not unbounded queue growth.
The current default typed per-publisher maximum is still eight chunks.
* Windows: 64 named pagefile section handles are pinned (same lifetime model as
  B3), but data sections use SEC_RESERVE. A writer maps the reserved size;
  VirtualAlloc MEM_COMMIT acquires backing before a loan. No extra handles.
* Linux: lazy POSIX SHM as B3; posix_fallocate acquires backing before the loan
  to detect allocation errors rather than exposing unbacked writable memory.
* Activation is a monotonic per-slot prefix, normally 64 KiB of chunks (at
  least one), clipped to the configured publisher quota. Free activated
  chunks are reused first. Commit is outside the topic lock. A crash before
  publishing the prefix leaves it safe to retry; slot reuse preserves it.
* Committed backing is intentionally retained until topic cleanup; it is not
  individually decommitted. The control descriptor table is still fixed
  at the maximum. Linux already uses sparse backing in B3; B4 may allocate
  more early to avoid allocation failures at payload write time.
* Stats::activated_chunks is logical high-water count, not RSS or actual
  committed bytes. Growth tests inspect Windows VirtualQuery MEM_COMMIT and
  Linux st_blocks separately. Windows virtual address space is reserved;
  commit capacity is distinct from resident physical RAM.
* CI compares B3 and B4 and tests three commit boundaries, repeated interrupted
  commits, injected failure, exact quota, FIFO, and handle cleanup.

### B5 experiment: independent capacities
Build with `-DNMIPC_BUILD_AB=ON` and link `nmipc_capacity` (v9b).
```cpp
using namespace shm_ipc::typed;
TopicOptions limits(64, 16); // max outstanding per publisher, max FIFO per subscriber
Publisher<MyMessage> pub;
Subscriber<MyMessage> sub, low_latency;
pub.open("sensor", limits);
sub.open("sensor");                  // adopts the topic options
low_latency.open("sensor", limits, 4); // exact local FIFO limit
```
Check every open result. Either role may create the topic. Explicit limits
must match an existing topic, while no-argument options adopt it or create
with 32/32 defaults. The old numeric overload retains first-opener B4 sizing.
Publisher capacity includes loans, queued messages and taken samples still
held by any subscriber. Each publisher's data backing grows on demand to
its fixed maximum; the FIFO metadata is allocated up front (rounded to a
power of two internally). A full subscriber drops the incoming reference
without blocking other subscribers; exhausted publisher capacity returns
an unsuccessful publish/loan. This is bounded growth, not unlimited FIFO.
B5 and B4 endpoints cannot communicate across their separate namespaces.

### B8 candidate (B7 shared read cache)
The experimental target `nmipc_context` uses the same B5 v9b shared layout,
with a weak process-local cache of read-only payload views and Windows pins.
A writer still has a private writable view; each subscriber has its own FIFO.
The cache is released by the last local endpoint (including outstanding
RAII samples), not by closing an arbitrary publisher. Endpoints remain
thread-affine; different endpoints may be used from different threads.
B5 and B8 processes can join the same topic. Do not link both implementations
into one process; do not destroy a topic while any endpoint is alive.

```sh
cmake -S . -B build -DNMIPC_BUILD_AB=ON -DCMAKE_BUILD_TYPE=Release
cmake --build build --config Release --target nmipc_context
cmake --install build --config Release --prefix ./install
```
An independent CMake application uses `find_package(nmipc 1 CONFIG REQUIRED)`
and `target_link_libraries(my_app PRIVATE nmipc::ipc)` plus C++11.
The original default target remains unchanged. This is a candidate, not a
production deployment. Empty FIFO is normal (false and empty last_error);
closed endpoint and publisher exhaustion have explicit error strings.
Accepted publish with delivered=0 is valid (no subscriber or full FIFOs).
Payload commit stays monotonic and FIFO metadata stays bounded/preallocated.

### B9 stage 1: isolated SPSC transport experiment

Branch `experiment/publisher-segments-b9`, opt-in `-DNMIPC_BUILD_B9=ON`.
B8 (`nmipc_context` and the installed `nmipc::ipc`) is unchanged. **This is
an internal transport prototype, not a new N:M library/backend yet.**

* `src/b9_connection.hpp` provides two independent bounded SPSC rings per
  immutable publisher/subscriber generation pair: data tokens and returns.
  Only the producer of a ring advances its committed write position; only the
  consumer advances the read position. No shared mutex or CAS retry loop.
  The write-position release store is the commit point; an interrupted
  uncommitted write is invisible. A committed token survives the writer's
  death while the backing remains mapped.
* Publisher-local per-link credits bound outstanding references, including
  taken samples, independently of other links. Returns must match serial,
  chunk and size. A failed send must roll back the reservation. In this
  stage credits are not shared/persistent, and link depth caps outstanding
  references rather than B8's aggregate queued-only subscriber limit.
* A connection is never reset while either endpoint might still access it.
  Use a new generation; an old publisher's data backing must remain pinned
  while an old subscriber holds data. The prototype does not implement OS
  endpoint discovery, generation allocation, dead-peer reclamation or
  old-generation mapping lifetime management. The test fixture's controller
  keeps the shared mapping alive. It does not reclaim a paused peer.
* C++11, native lock-free 32/64-bit atomics, tested on shared mappings;
  thread-affine SPSC roles. This tests cooperative processes, not arbitrary
  corrupted shared memory. The queue primitive has bounded steps but the
  OS/allocator/whole library is not claimed to be wait-free.

Tests: counter wrap, FIFO/full/empty, invalid/duplicate return, slow link
credits, concurrent links (16), 16 independent producer and 16 independent
consumer processes validating 160,000 in-place payloads and returns, and
8 deterministic pre/post commit pause+kill boundaries across send, take,
return and collect. While a victim is paused, a different link exchanges
20,000 tokens and returns; post-death commit visibility and replacement-link
traffic are checked. This is not a test of N:M discovery/fanout or B8 mutex
removal. Test fault hooks are not enabled in production targets.

```sh
cmake -S . -B build-b9 -DNMIPC_BUILD_B9=ON -DCMAKE_BUILD_TYPE=Release
cmake --build build-b9 --config Release --target test_b9_connection
ctest --test-dir build-b9 -C Release -L b9_connection -V --repeat until-fail:3
```

Next gates before wiring into the public API: crash-safe generation-scoped
payload lifetime and reclamation with recovery interruption, subscriber-wide
queue budget and fair polling across publisher links, reserved headroom for
healthy subscribers, independent registration/discovery progress, then run
existing B8 N:M, churn and deterministic fault qualification on a new wire
namespace. Preserve B8 until all gates pass.

### B9 stage 2: shared ownership and crash replay

`src/b9_ownership.hpp` adds a generation-scoped publisher-owned pool and
atomic per-reader receipts. The data queue is still SPSC; taking a sample
records Held **before** committing dequeue. Returning a sample records
Returned before attempting the SPSC return notification. The receipt, not
the return notification, is authoritative. A paused reader's live sample
must not be reclaimed; a returned sample may be reused even if the return
notification is interrupted. Queued receipts without a committed token can
be reclaimed once the exact publisher generation has irrevocably exited.
A reader racing publisher recovery can transition Queued to Held; the
recovery CAS cannot clear Held. Recovery is repeatable after interruption.

A publisher admits one outstanding unpublished loan and each link has a
fixed outstanding (queued + held) credit cap. The prototype reserves pool
capacity above the sum of all link credits so permanently slow readers
cannot exhaust the healthy writer's ability to loan. This is a deliberately
conservative memory policy, not yet B8's lazy allocation or subscriber-wide
FIFO budget. All references across process boundaries are indices and
generation/serial values; mappings are pre-created and kept alive by the
test harness. A generation is never reset in place while any reader may
still hold it.

The recovery calls require external proof of exact endpoint exit. Tests
use OS-confirmed child termination, not a heartbeat timeout. They do **not**
implement automatic process discovery, liveness authority, generation
allocation, unlink/lifetime coordination, or dynamic connection restart
in the public API. B8 is unchanged; this is a transport/ownership
qualification, not a deployable B9 replacement.

New tests cover held samples, late/duplicate returns, 10 publication/read/
return fault boundaries, two interrupted-recovery cases, dual endpoint
death, replacement-generation retention, and real 16:16 / 64:64 independent
process fanout (4,096 / 65,536 deliveries, all payloads checked). The lossless
scale test uses a test-only four-message burst barrier; it is not a
throughput benchmark. Run with `ctest -L b9_ownership`.

### B9 integrated candidate (stages 3–6, v10b)

The opt-in target `nmipc_b9` uses the existing C++11 public typed and raw
APIs and B8's per-publisher reserved/lazily committed Data SHM, read-only
subscriber mapping and process-local read cache. It has a distinct wire
version and OS namespace (`v10b`); B8 remains unchanged and B8/B9 cannot
communicate on the same topic. Do not link both backends in one process.

The integrated design uses the stage-2 atomic receipt ownership approach,
with a deliberate refinement: a bounded subscriber ticket mailbox (MPSC
atomic slots, not a physical SPSC ring per link) preserves the existing
aggregate subscriber FIFO depth without an extra cross-process credit
transaction. Per-publisher/subscriber receipts are independently tagged
with subscriber generation. An atomic ticket CAS commits the delivery;
taking transitions Queued→Held before clearing the ticket. Returning
clears Held atomically, so a separate return ring is not needed. Stage 1/2
SPSC targets are retained as reference/regression tests. Publisher order
is maintained with a publication sequence watermark; no total order is
promised across concurrent publishers.

The publisher alone changes the phase of its own chunks. A recovery
participant may do so only after acquiring that exact publisher slot's
kernel lease. Subscriber generations are ended under their exclusive
kernel lease; a stale generation can never release a new sample.
A committed and held sample survives publisher death and exact slot
reuse, while an abandoned uncommitted receipt is collected. A generation
never wraps its 24-bit slot epoch; exhausted slots fail closed. Normal
borrow/publish/dequeue/release do not use the B8 topic-wide metadata
mutex or crash journal. Lifecycle slots use nonblocking per-slot OS
leases, current slot state and atomic transitions. Ordinary borrows
periodically sweep dead peers and retry on exhaustion. Topic creation
and attachment retain an init lock with a 3-second interprocess timeout;
local cache and registry mutexes remain process-local. A live paused
endpoint is not reclaimed. Closing a topic while any peer remains is
unsupported; same-user trusted processes and thread-affine endpoints only.

Capacity tradeoffs: same B8 fixed publisher quota and aggregate
subscriber queue depth, with lazy backing. When more than one subscriber
is active and publisher quota exceeds one, a per-link quota of publisher
capacity minus one protects a spare chunk against a single stalled
reader. This changes delivery behavior at that boundary. Several
slow readers holding disjoint samples, a lone reader that fills the
pool before another joins, or application-held loans may still exhaust
a publisher's bounded pool. Publish/loan fails promptly or a subscriber
delivery is dropped; other publishers' pools are unaffected. Absolute
no-impact progress for every link under arbitrary retained samples would
require larger reserved headroom/quotas or a different delivery contract.
No arbitrary memory corruption, OS/hardware failure, or real-time bound
is claimed. The existing typed API remains a single type per topic;
the raw API supports multiple message forms/sizes within the topic's
configured maximum. Applications must define and validate a type tag.

Build, optionally install as the existing package API (explicit opt-in):

```sh
cmake -S . -B build-b9 -DNMIPC_BUILD_B9=ON -DNMIPC_INSTALL_B9=ON
cmake --build build-b9 --config Release --target nmipc_b9
cmake --install build-b9 --config Release --prefix ./install-b9
```

Use `target_link_libraries(app PRIVATE nmipc_b9)` in-tree or
`find_package(nmipc 1 CONFIG REQUIRED)` and `nmipc::ipc` when installed.
Use separate install prefixes for B8 and B9.

Multiple topic types: create independent typed publishers/subscribers
with one named topic per stable schema. For mixed schemas on one topic,
use `shm_ipc::Publisher::borrow_sized(n)`, `payload_raw(index)`,
`publish(index,n)` and `Subscriber::dequeue`, `payload_size(index)`,
`payload_raw(index)`, `release(index)`. Include a type/version field in
the payload. The integration test sends 8, 64, 256, 1024, 4096, 65536,
262144 and 1048576 bytes from each of 4 and 16 independent applications
(each has a publisher and subscriber). It checks type, length, per-source
sequence and every payload byte. The separate typed test exercises 8B
Status, 64B Command and 4KiB Blob endpoints in the same application.

Run the `b9_integration`, `b9_api`, `b9_soak`, `b9_connection` and
`b9_ownership` CTest labels after building their targets. Actions runs
Linux/Windows Debug/Release, repeats short tests, tests 64:64 live churn,
32 apps / 16 topics / 1000 rounds, Linux private tmpfs ENOSPC, compares
B8 benchmarks on the same runner and tests the installed C++11 package.
This is an experimental integration candidate, not a production guarantee.
