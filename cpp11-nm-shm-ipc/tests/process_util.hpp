#ifndef SHM_IPC_TEST_PROCESS_UTIL_HPP
#define SHM_IPC_TEST_PROCESS_UTIL_HPP

#include <cstdint>
#include <string>
#include <vector>

// Cross-platform child process helper used by the multi-process tests.
// On POSIX: fork + execv. On Windows: CreateProcessA.

struct ChildProcess {
#if defined(_WIN32)
  void* process_handle;
  uint32_t pid;
#else
  int pid;
#endif
  bool valid;
  bool finished;
  int exit_code;

  ChildProcess()
#if defined(_WIN32)
      : process_handle(0), pid(0), valid(false), finished(false), exit_code(0) {}
#else
      : pid(-1), valid(false), finished(false), exit_code(0) {}
#endif
};

std::string current_executable_path(const char* argv0);
int current_process_id();

ChildProcess spawn_child(const std::string& exe,
                         const std::vector<std::string>& args);

// Wait for exit (blocking). Returns exit code (POSIX signal deaths are
// reported as 128 + signal).
int wait_child(ChildProcess& child);

// Wait at most timeout_ms. Returns true if the child exited within timeout.
bool wait_child_timeout(ChildProcess& child, int timeout_ms, int* exit_code);

// Force-kill the child (SIGKILL / TerminateProcess).
void kill_child_hard(ChildProcess& child);

void close_child(ChildProcess& child);

#endif // SHM_IPC_TEST_PROCESS_UTIL_HPP
