#include "process_util.hpp"

#include <cstdio>
#include <cstdlib>
#include <cstring>

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <signal.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#endif

#if defined(_WIN32)

std::string current_executable_path(const char* argv0) {
  char buf[4096];
  DWORD n = GetModuleFileNameA(0, buf, static_cast<DWORD>(sizeof(buf)));
  if (n > 0 && n < sizeof(buf)) return std::string(buf, n);
  return argv0 ? std::string(argv0) : std::string();
}

int current_process_id() {
  return static_cast<int>(GetCurrentProcessId());
}

static std::string quote_win_arg(const std::string& s) {
  if (!s.empty() && s.find_first_of(" \t\"") == std::string::npos) return s;
  std::string out = "\"";
  for (std::string::const_iterator it = s.begin(); it != s.end(); ++it) {
    if (*it == '"') out += "\\\"";
    else out.push_back(*it);
  }
  out += "\"";
  return out;
}

ChildProcess spawn_child(const std::string& exe,
                         const std::vector<std::string>& args) {
  ChildProcess cp;
  std::string cmd = quote_win_arg(exe);
  for (std::vector<std::string>::const_iterator it = args.begin();
       it != args.end(); ++it) {
    cmd.push_back(' ');
    cmd += quote_win_arg(*it);
  }
  std::vector<char> mutable_cmd(cmd.begin(), cmd.end());
  mutable_cmd.push_back('\0');

  STARTUPINFOA si;
  std::memset(&si, 0, sizeof(si));
  si.cb = sizeof(si);
  PROCESS_INFORMATION pi;
  std::memset(&pi, 0, sizeof(pi));
  BOOL ok = CreateProcessA(exe.c_str(), &mutable_cmd[0], 0, 0, TRUE,
                           CREATE_NO_WINDOW, 0, 0, &si, &pi);
  if (!ok) {
    std::fprintf(stderr, "[process] CreateProcess failed (%lu): %s\n",
                 static_cast<unsigned long>(GetLastError()), cmd.c_str());
    return cp;
  }
  CloseHandle(pi.hThread);
  cp.process_handle = pi.hProcess;
  cp.pid = static_cast<uint32_t>(pi.dwProcessId);
  cp.valid = true;
  return cp;
}

bool wait_child_timeout(ChildProcess& child, int timeout_ms, int* exit_code) {
  if (!child.valid || child.process_handle == 0) return false;
  if (child.finished) {
    if (exit_code) *exit_code = child.exit_code;
    return true;
  }
  DWORD rc = WaitForSingleObject(static_cast<HANDLE>(child.process_handle),
                                 static_cast<DWORD>(timeout_ms));
  if (rc != WAIT_OBJECT_0) return false;
  DWORD code = 0;
  GetExitCodeProcess(static_cast<HANDLE>(child.process_handle), &code);
  child.exit_code = static_cast<int>(code);
  child.finished = true;
  if (exit_code) *exit_code = child.exit_code;
  return true;
}

int wait_child(ChildProcess& child) {
  int code = -1;
  if (!wait_child_timeout(child, 120000, &code)) {
    kill_child_hard(child);
    wait_child_timeout(child, 5000, &code);
  }
  return code;
}

void kill_child_hard(ChildProcess& child) {
  if (child.valid && !child.finished && child.process_handle != 0) {
    TerminateProcess(static_cast<HANDLE>(child.process_handle), 137);
  }
}

void close_child(ChildProcess& child) {
  if (child.process_handle != 0) {
    CloseHandle(static_cast<HANDLE>(child.process_handle));
    child.process_handle = 0;
  }
  child.valid = false;
}

#else // POSIX

std::string current_executable_path(const char* argv0) {
  char buf[4096];
  ssize_t n = ::readlink("/proc/self/exe", buf, sizeof(buf) - 1);
  if (n > 0) {
    buf[n] = '\0';
    return std::string(buf);
  }
  return argv0 ? std::string(argv0) : std::string();
}

int current_process_id() { return static_cast<int>(::getpid()); }

ChildProcess spawn_child(const std::string& exe,
                         const std::vector<std::string>& args) {
  ChildProcess cp;
  pid_t pid = ::fork();
  if (pid < 0) {
    std::perror("[process] fork");
    return cp;
  }
  if (pid == 0) {
    std::vector<char*> argv;
    std::string exe_copy = exe;
    argv.push_back(&exe_copy[0]);
    std::vector<std::string> copies(args.begin(), args.end());
    for (size_t i = 0; i < copies.size(); ++i) {
      argv.push_back(&copies[i][0]);
    }
    argv.push_back(0);
    ::execv(exe.c_str(), &argv[0]);
    ::_exit(127);
  }
  cp.pid = static_cast<int>(pid);
  cp.valid = true;
  return cp;
}

bool wait_child_timeout(ChildProcess& child, int timeout_ms, int* exit_code) {
  if (!child.valid) return false;
  if (child.finished) {
    if (exit_code) *exit_code = child.exit_code;
    return true;
  }
  const int step_ms = 5;
  int waited = 0;
  for (;;) {
    int status = 0;
    pid_t rc = ::waitpid(child.pid, &status, WNOHANG);
    if (rc == child.pid) {
      if (WIFEXITED(status)) child.exit_code = WEXITSTATUS(status);
      else if (WIFSIGNALED(status)) child.exit_code = 128 + WTERMSIG(status);
      else child.exit_code = -1;
      child.finished = true;
      if (exit_code) *exit_code = child.exit_code;
      return true;
    }
    if (rc < 0) {
      child.finished = true;
      child.exit_code = -1;
      if (exit_code) *exit_code = child.exit_code;
      return true;
    }
    if (waited >= timeout_ms) return false;
    struct timespec ts;
    ts.tv_sec = step_ms / 1000;
    ts.tv_nsec = (step_ms % 1000) * 1000000L;
    ::nanosleep(&ts, 0);
    waited += step_ms;
  }
}

int wait_child(ChildProcess& child) {
  int code = -1;
  if (!wait_child_timeout(child, 120000, &code)) {
    kill_child_hard(child);
    wait_child_timeout(child, 5000, &code);
  }
  return code;
}

void kill_child_hard(ChildProcess& child) {
  if (child.valid && !child.finished && child.pid > 0) {
    ::kill(static_cast<pid_t>(child.pid), SIGKILL);
  }
}

void close_child(ChildProcess& child) {
  if (child.valid && !child.finished) {
    // Reap a killed child so it does not linger as a zombie.
    int status = 0;
    ::waitpid(static_cast<pid_t>(child.pid), &status, 0);
    child.finished = true;
  }
  child.valid = false;
}

#endif
