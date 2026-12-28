#pragma once
// A phone whose Bushline has a Library, and whose script has what that lacks, beside the app's places.c and preview.c.
#pragma GCC diagnostic ignored "-Wunused-function"
#include "screens.h"
#include "../writer.h"

typedef struct { uint32_t id; uint8_t kind; const char *name; bool given; } Kept;  // `given`: the script knows that Bushline has it
typedef struct { Kept has[40]; int count; } Shelf;
static Shelf s_library, s_script;
static bool s_shut;              // Bushline says that it cannot give its list
static int s_wide;               // bytes of a note beside each name
static uint32_t s_gave, s_told;  // the last route that Bushline gave, and that the script did
static int32_t s_beside;         // what the script was last told of Bushline

static void add(Shelf *shelf, uint8_t kind, uint32_t id, const char *name) { shelf->has[shelf->count++] = (Kept) { id, kind, name, false }; }

static void list(Side *side, const Shelf *shelf, bool rest) {
  static uint8_t body[4096];
  char note[60] = "";
  memset(note, 'x', s_wide);
  Writer w = writer(body, sizeof body);
  put_u8(&w, LIST_YOURS);
  for (int i = 0; i < shelf->count; i++) {
    const Kept *k = &shelf->has[i];
    if (k->kind == KIND_WALK || (rest && k->given)) continue;
    put_i32(&w, k->id), put_u8(&w, k->kind), put_u8(&w, PLACE_LINE | (side == &g_app ? BY_APP : 0)), put_i32(&w, 0), put_i32(&w, 0);
    put_raw(&w, &(int16_t) { INT16_MIN }, 2), put_str(&w, k->name), put_str(&w, note);
  }
  phone_says(side, 20, TELL_LIST, body, w.at - body);
}

// A route of either, whose name is that of its row.
static void give(Side *side, const Shelf *shelf, const uint8_t *body) {
  static uint8_t answer[9000];
  uint32_t id;
  memcpy(&id, body + 1, 4);
  for (int i = 0; i < shelf->count; i++) {
    const Kept *k = &shelf->has[i];
    if (k->id != id || body[0] != (k->kind == KIND_ROUTE ? ROUTE_YOURS : k->kind == KIND_WALK ? ROUTE_WALK : ROUTE_RECORDED)) continue;
    memcpy(answer, body, 5);
    *(side == &g_app ? &s_gave : &s_told) = id;
    return phone_says(side, 20, TELL_ROUTE, answer, 5 + route(answer + 5, k->name));
  }
  phone_says(side, 20, TELL_SORRY, (uint8_t[]) { ASK_ROUTE, SORRY_GONE }, 2);
}

static void app_hears(uint8_t type, const uint8_t *body, int length) {
  if (type == ASK_LIST && s_shut) phone_says(&g_app, 20, TELL_SORRY, (uint8_t[]) { type, SORRY_GONE }, 2);
  else if (type == ASK_LIST) list(&g_app, &s_library, false);
  else if (type == ASK_ROUTE && (body[0] == ROUTE_YOURS || body[0] == ROUTE_RECORDED)) give(&g_app, &s_library, body);
  else hears(type, body, length);
}
static void script_hears(uint8_t type, const uint8_t *body, int length) {
  if (type == ASK_LIST) {
    SAME(length, 9);
    memcpy(&s_beside, body + 1, 4);
    list(&g_script, &s_script, s_beside);
  } else if (type == ASK_ROUTE) {
    give(&g_script, &s_script, body);
  } else {
    phone_says(&g_script, 20, type | 0x80, body, length);
  }
}

#define SHOWS (1u << (LIST_BIT + LIST_YOURS) | 1u << (ROUTE_BIT + ROUTE_YOURS) | 1u << (ROUTE_BIT + ROUTE_RECORDED))
static void begin(bool with) {
  Side app = APP;
  app.there = with;
  app.answers |= SHOWS;
  g_app_hears = app_hears;
  g_script_hears = script_hears;
  phone_open(SCRIPT, app);
  init();
  run(2000);
}
