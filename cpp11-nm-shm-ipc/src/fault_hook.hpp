#ifndef NMIPC_FAULT_HOOK_HPP
#define NMIPC_FAULT_HOOK_HPP
// No diagnostic callbacks in production builds.
#ifdef NMIPC_TEST_FAULTS
extern void nmipc_test_fault(const char* point);
#define NMIPC_FAULT(point) ::nmipc_test_fault(point)
#else
#define NMIPC_FAULT(point) ((void)0)
#endif
#endif
