#pragma once
// As much of the watch as storing and drawing the map needs, off the watch.
// Its flash is a model of PebbleOS's settings file, which persist_* write to.
#include <setjmp.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

// --- Flash

#define PERSIST_DATA_MAX_LENGTH 256
int persist_read_data(uint32_t key, void *to, size_t size);
int persist_write_data(uint32_t key, const void *from, size_t size);
int32_t persist_read_int(uint32_t key);
int persist_write_int(uint32_t key, int32_t value);
int persist_delete(uint32_t key);

typedef struct {
  int reads, writes;    // calls
  long walked;          // records passed over in searching
  int rewrites;         // of the whole file, which stop the watch for seconds
  int live, size;       // bytes in use, and of the file
  int most;             // of `live`, beyond which writes fail. Below 0 nothing can change
  int writes_left;      // until the power is cut, or -1 for never
  jmp_buf cut;          // where to go then
} Flash;
extern Flash g_flash;
void flash_erase(void);
// Changes a byte of what a key holds.
void flash_spoil(uint32_t key, int at);

// --- Memory: what is free, of which none is lost to small pieces

extern long g_free;
#define heap_bytes_free() ((size_t)g_free)
void *watch_malloc(size_t size);
void *watch_calloc(size_t count, size_t size);
void watch_free(void *p);
#define malloc watch_malloc
#define calloc watch_calloc
#define free watch_free

// --- Resources: the handle is the resource's number, and g_resources names its file

typedef uint32_t ResHandle;
extern const char *g_resources[8];
#define resource_get_handle(resource) (resource)
size_t resource_size(ResHandle handle);
size_t resource_load(ResHandle handle, uint8_t *to, size_t size);
size_t resource_load_byte_range(ResHandle handle, uint32_t from, uint8_t *to, size_t size);

// --- Drawing

typedef union { uint8_t argb; } GColor;
#define GColorBlack ((GColor) { 0xc0 })
#define GColorWhite ((GColor) { 0xff })
#define GColorDukeBlue ((GColor) { 0xc2 })
#define GColorIndigo ((GColor) { 0xd2 })
#define GColorBulgarianRose ((GColor) { 0xd0 })
#define GColorDarkGray ((GColor) { 0xd5 })
#define GColorPictonBlue ((GColor) { 0xdb })
#define ARRAY_LENGTH(a) (sizeof(a) / sizeof(a)[0])
typedef struct { int16_t x, y; } GPoint;
typedef struct { int16_t w, h; } GSize;
typedef struct { GPoint origin; GSize size; } GRect;
#define GPoint(x, y) ((GPoint) { x, y })
#define GRect(x, y, w, h) ((GRect) { { x, y }, { w, h } })
bool grect_equal(const GRect *a, const GRect *b);

typedef struct GBitmap GBitmap;
typedef struct GContext GContext;
typedef struct { uint8_t *data; int16_t min_x, max_x; } GBitmapDataRowInfo;
extern uint8_t g_screen[260 * 260];
GBitmap *graphics_capture_frame_buffer(GContext *ctx);
void graphics_release_frame_buffer(GContext *ctx, GBitmap *held);
GBitmapDataRowInfo gbitmap_get_data_row_info(const GBitmap *b, int y);

#define TRIG_MAX_RATIO 0xffff
#define TRIG_MAX_ANGLE 0x10000
int32_t sin_lookup(int32_t angle);
int32_t cos_lookup(int32_t angle);
int32_t atan2_lookup(int16_t y, int16_t x);
