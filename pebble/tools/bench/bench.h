#pragma once
#include <time.h>

// Put before every source of the watchface by run.py: the time it shows is ours to set.
time_t bench_time(time_t *to);
#define time(to) bench_time(to)
