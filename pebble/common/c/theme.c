#include "theme.h"

// 0xRRGGBB, each channel a multiple of 0x55, as GColor8.
#define C(rgb) (0xc0 | ((rgb) >> 22 & 3) << 4 | ((rgb) >> 14 & 3) << 2 | ((rgb) >> 6 & 3))
#define FLAT(a) { C(a), C(a), C(a), C(a) }
#define HALF(a, b) { C(b), C(a), C(a), C(b) }

const Theme THEME_DAY = {
  FLAT(0xffffff),
  HALF(0xffffff, 0xaaaaaa),
  HALF(0xaaffaa, 0xaaff55),
  HALF(0xaaff55, 0x55aa55),
  HALF(0xffffff, 0xffff55),
  HALF(0xffff55, 0xaaaa55),
  HALF(0x55aaff, 0xaaffff),
  FLAT(0x0055aa),
  FLAT(0xaa5500),
  FLAT(0x550000),
  FLAT(0xff5500),
  FLAT(0xff0000),
  FLAT(0x000000),
  FLAT(0x555555),
  HALF(0xffffff, 0xaaffff),
  HALF(0xffffff, 0xaaaaaa),
};

const Theme THEME_FAINT = {
  FLAT(0xffffff),
  FLAT(0xffffff),
  HALF(0xffffff, 0xaaffaa),
  FLAT(0xaaffaa),
  FLAT(0xffffff),
  FLAT(0xffffaa),
  HALF(0xffffff, 0xaaffff),
  FLAT(0xaaffff),
  FLAT(0xffffaa),
  FLAT(0xffaaaa),
  FLAT(0xffaa55),
  FLAT(0xffaaaa),
  FLAT(0xaaaaaa),
  FLAT(0xaaaaaa),
  FLAT(0xffffff),
  FLAT(0xffffff),
};
