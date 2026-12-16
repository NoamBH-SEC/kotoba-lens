// A tiny test runner for the firmware's portable code (no hardware, no libraries). See README.md.
#pragma once
#include <stdio.h>
#include <string.h>
#include <vector>
#include <functional>

struct TestCase { const char *name; std::function<void()> fn; };
inline std::vector<TestCase> &testRegistry() { static std::vector<TestCase> r; return r; }
inline int &testFailures() { static int f = 0; return f; }
struct TestReg { TestReg(const char *n, std::function<void()> f) { testRegistry().push_back({n, f}); } };

#define TEST(name) static void name(); static TestReg reg_##name(#name, name); static void name()
#define CHECK(cond) do { if (!(cond)) { printf("  FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); testFailures()++; } } while (0)
#define CHECK_EQ(a, b) do { auto _a = (a); auto _b = (b); if (!(_a == _b)) { \
    printf("  FAIL %s:%d: %s == %s (%lld vs %lld)\n", __FILE__, __LINE__, #a, #b, (long long)_a, (long long)_b); testFailures()++; } } while (0)
