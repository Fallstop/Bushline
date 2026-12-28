// What route.c gives is of the machine's own memory, and preview.c lets go of it.
#include "pebble.h"
#undef malloc
#undef free
#include "../../app/src/c/preview.c"
