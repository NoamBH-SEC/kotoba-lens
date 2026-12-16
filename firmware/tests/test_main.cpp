#include "test.h"

int main() {
  int failedTests = 0;
  for (auto &t : testRegistry()) {
    int before = testFailures();
    t.fn();
    bool ok = testFailures() == before;
    if (!ok) failedTests++;
    printf("%s %s\n", ok ? "ok  " : "FAIL", t.name);
  }
  printf("%zu tests, %d failed\n", testRegistry().size(), failedTests);
  return failedTests ? 1 : 0;
}
