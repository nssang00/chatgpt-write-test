# cpp11-nm-shm-ipc

Cross-platform (Linux + Windows), strict C++11, N:M **zero-copy**
shared-memory IPC library in the spirit of iceoryx2.

- **Up to 64 publishers × 64 subscribers** on one named channel.
- **No raw pointers in shared memory**: everything crossing a process boundary is a
  `uint32_t` chunk index or slot index.
- **Zero-copy data path**: a publisher borrows a chunk (`LOANED`), writes the payload
  directly into shared memory, and publishes the chunk index into every active
  subscriber's ring. Subscribers read the payload in place and release.
- **Bounded CAS-based MPMC ring per subscriber** (Vyukov sequence-number ring built
  from `std::atomic<uint64_t>` / `std::atomic<uint32_t>`), so N publishers publish
  concurrently to M subscribers with **no mutex on the data path**.
- **Best-effort crash cleanup through kernel-released OS locks**:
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
  freed once no reader remains in ordinary operation). Overflow does not wait for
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
  sets the sizes; subsequent openers adopt them. The segment must fit the
  OS shared-memory limit and the library's 2 GiB limit.
- `PublishResult.accepted` indicates whether publishing succeeded, not
  guaranteed delivery. `delivered` counts queues that accepted the message.
  Full queues drop incoming messages for those subscribers. No subscriber
  or a full queue can produce an accepted publish with zero deliveries.
- `loan()`, `take()` and `receive()` do not wait for data/free chunks.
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
`Channel::reclaim(name)` for crash cleanup. Reclaim only provides the
existing best-effort recovery behavior; it is not a guarantee of recovery
from interruption at every instruction (e.g. an interrupted queue enqueue).
The CAS-based ring is nonblocking in the ordinary full/empty case but does
not provide a wait-free or arbitrary publisher-crash recovery guarantee.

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

The cases cover incomplete initialization, slot claims, interrupted
publishing (before and after publication, queue reservation, partial
fanout, completed fanout), interrupted dequeue/release/close, 66 repeated
publisher and subscriber deaths across slot reuse, and cumulative pool
exhaustion. A lost *in-flight* message is permitted; permanent queue
blockage, a lost fully enqueued message, failure to send subsequent
messages, or resource leaks are failures.

**Known failures:** the current core can leak chunks if a publisher
dies after marking a chunk PUBLISHED but before completing fanout, or if
the last subscriber dies after clearing its reader bit before freeing
the chunk. A publisher death after reserving a ring cell can additionally
block that live subscriber's queue. Repeated partial publishes can
exhaust the pool. The diagnostic job intentionally reports these as real
failures on CI until the core recovery protocol is fixed; the original
regression job is separate and still checks normal behavior.
