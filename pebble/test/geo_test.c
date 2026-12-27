#include "../common/c/geo.h"
#include "check.h"
#include <stdlib.h>

int main(void) {
  printf("dividing\n");
  uint64_t seed = 1;
  for (int i = 0; i < 2000000; i++) {
    seed = seed * 6364136223846793005u + 1442695040888963407u;
    uint32_t by = (uint32_t)(seed >> 32) >> (seed >> 5 & 31);
    int32_t q = (int32_t)(seed >> 13) >> (seed & 31);
    if (!by) continue;
    int64_t n = (int64_t)q * by + (q < 0 ? -1 : 1) * (int64_t)((seed >> 7) % by);
    if (n / by == q) SAME(divide(n, by), q);
  }
  SAME(divide(12345, 0), 0);
  SAME(divide(-(1ll << 31), 1), INT32_MIN);
  SAME(share(3, 4, -100), -75);
  SAME(share(2000000000, 2000000001, 2000000001), 2000000000);
  return DONE();
}
