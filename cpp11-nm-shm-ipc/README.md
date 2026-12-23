# cpp11-nm-shm-ipc

Cross-platform (Linux + Windows), strict C++11, N:M crash-resilient **zero-copy**
shared-memory IPC library in the spirit of iceoryx2.

- **Up to 64 publishers × 64 subscribers** on one named channel.
- **No raw pointers in shared memory**: everything crossing a process boundary is a
  `uint32_t` chunk index or slot index.
- **Zero-copy data path**: a publisher borrows a chunk (`LOANED`), writes the payload
  directly into shared memory, and publishes the chunk index into every active
  subscriber's lock-free ring. Subscribers read the payload in place and release.
- **Lock-free bounded MPMC ring per subscriber** (Vyukov sequence-number ring built
  from `std::atomic<uint64_t>` / `std::atomic<uint32_t>`), so N publishers publish
  concurrently to M subscribers with **no mutex on the data path**.
- **Crash resilience through kernel-released OS locks**:
  - Linux: `shm_open` / `ftruncate` / `mmap` + per-slot `fcntl(F_SETLK)` advisory
    lock files. The kernel releases the lock automatically on `SIGKILL`/crash.
  - Windows: `CreateFileMappingA` / `MapViewOfFile` + per-slot named Mutex
    (`CreateMutexA`). The kernel releases the mutex on `TerminateProcess`/crash and
    probes observe `WAIT_ABANDONED` / `WAIT_TIMEOUT`.
- **`reclaim_dead_peers()`** detects dead slots (OS lock no longer held) and:
  - reclaims `LOANED` chunks owned by a dead publisher back to `FREE`;
  - clears a dead subscriber's bit from every `PUBLISHED` chunk's `reader_mask`
    and frees chunks whose mask reaches zero;
  - releases the dead slot (epoch preserved) for reuse.
- **Atomic CAS segment initialization**: header is validated with
  `magic + version + init_state == READY`; `init_state` transitions
  `0 (uninit) -> 1 (initializing) -> 2 (ready)` via atomic CAS, serialized by an
  OS-level init lock (fcntl lock file / named mutex).
- **Trivially-copyable payload enforcement**:
  `static_assert(std::is_trivially_copyable<T>::value, ...)` on `borrow<T>()`,
  `payload<T>()`, and `publish<T>()`.

## Layout

```
cpp11-nm-shm-ipc/
├── CMakeLists.txt
├── include/shm_ipc/shm_ipc.hpp   # public API + shared-memory POD layout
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

- `owner token = (slot_epoch << 8) | publisher_slot`, so ABA on a recycled slot is
  impossible: a stale reclaimer's CAS `(LOANED, token) -> FREE` cannot match a new
  publisher's chunk.
- Slot state is packed `(epoch << 32) | state`, with `state ∈ {FREE, CLAIMED, ACTIVE}`.
- Subscriber ring cells carry the subscriber's epoch, so stale entries from a
  previous generation of a recycled slot are discarded on dequeue.
- When a subscriber's bounded ring is full, the publisher drops the message **for
  that slow subscriber only** and clears that subscriber's reader bit (the chunk is
  freed once no reader remains). Overflow never blocks publishers and never leaks.

## API sketch

```cpp
#include "shm_ipc/shm_ipc.hpp"
using namespace shm_ipc;

struct Msg { uint32_t seq; uint32_t value; }; // trivially copyable

ChannelOptions opts(512, 4096, 256); // chunks, chunk bytes, ring capacity (pow2)

Publisher pub;
pub.open("my_channel", opts);

uint32_t chunk = pub.borrow<Msg>();          // LOANED
Msg* m = pub.payload<Msg>(chunk);            // zero-copy write
m->seq = 1; m->value = 42;
uint32_t delivered = 0;
pub.publish<Msg>(chunk, &delivered);         // -> PUBLISHED

Subscriber sub;
sub.open("my_channel", opts);
uint32_t idx;
while (sub.dequeue(&idx)) {
  const Msg* r = sub.payload<Msg>(idx);      // zero-copy read
  // ... use r ...
  sub.release(idx);                          // last release -> FREE
}

// Reclaim resources of crashed/killed peers
Channel::ReclaimReport rep = Channel::reclaim("my_channel");
```

Notes:
- A `Publisher`/`Subscriber` must be opened and closed on the same thread
  (Windows named mutexes are thread-owned).
- Channel lifetime differs by platform: POSIX shared memory persists until
  `Channel::destroy`, while a Windows named section object is destroyed as soon
  as its last handle is closed (i.e. when the last `Channel`/`Publisher`/
  `Subscriber` attachment closes). On Windows, keep at least one endpoint or
  `Channel` handle open to keep the channel alive.
- The data path is lock-free and wait-free per ring enqueue/dequeue (Vyukov ring);
  memory ordering is `seq_cst` on chunk state/reader_mask transitions and
  release/acquire on ring cells.

## Build & Test

```bash
cmake -S cpp11-nm-shm-ipc -B cpp11-nm-shm-ipc/build -DCMAKE_BUILD_TYPE=Release
cmake --build cpp11-nm-shm-ipc/build --parallel
ctest --test-dir cpp11-nm-shm-ipc/build --output-on-failure
```

CI runs the same build + `ctest` on `ubuntu-latest` and `windows-latest`
(`.github/workflows/cpp11-ipc-ci.yml`).
