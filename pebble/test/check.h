#pragma once
#include <stdio.h>
#include <string.h>

static int s_failed;

#define CHECK(ok, ...) do {                                 \
  if (!(ok)) {                                              \
    if (s_failed++ < 20) {                                  \
      printf("%s:%d: ", __FILE__, __LINE__);                \
      printf(__VA_ARGS__);                                  \
      printf("\n");                                         \
    }                                                       \
  }                                                         \
} while (0)
#define SAME(got, want) CHECK((long)(got) == (long)(want), #got " is %ld, not %ld", (long)(got), (long)(want))
#define NEAR(got, want, by) CHECK((got) >= (want) - (by) && (got) <= (want) + (by), \
    #got " is %.2f, not %.2f", (double)(got), (double)(want))
#define READS(got, want) do {                               \
  const char *g = got;                                      \
  CHECK(!strcmp(g, want), #got " is \"%s\", not \"%s\"", g, want); \
} while (0)
#define DONE() (printf("%s: %s\n", __FILE__, s_failed ? "FAILED" : "ok"), s_failed != 0)
