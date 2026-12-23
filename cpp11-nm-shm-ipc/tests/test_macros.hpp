#ifndef SHM_IPC_TEST_MACROS_HPP
#define SHM_IPC_TEST_MACROS_HPP

#include <cstdio>

static int g_failures = 0;

#define CHECK(cond)                                                          \
  do {                                                                       \
    if (!(cond)) {                                                           \
      std::fprintf(stderr, "CHECK failed at %s:%d: %s\n", __FILE__, __LINE__, \
                   #cond);                                                   \
      std::fflush(stderr);                                                   \
      ++g_failures;                                                          \
    }                                                                        \
  } while (0)

#define REQUIRE(cond)                                                       \
  do {                                                                      \
    if (!(cond)) {                                                          \
      std::fprintf(stderr, "REQUIRE failed at %s:%d: %s\n", __FILE__,       \
                   __LINE__, #cond);                                        \
      std::fflush(stderr);                                                  \
      return 1;                                                             \
    }                                                                       \
  } while (0)

#endif // SHM_IPC_TEST_MACROS_HPP
