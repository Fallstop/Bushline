#pragma once

// docs/formats.md, "Messages", describes the bodies. common/phone/messages.ts is the twin.
enum {
  // From the watch.
  ASK_HELLO = 1,
  ASK_WHERE,
  ASK_TILES,
  ASK_LIST,
  ASK_CARD,
  ASK_ROUTE,
  ASK_WALK,
  ASK_KEEP,
  ASK_RELIEF,
  ASK_PHONE,
  ASK_LINE,

  // From the phone.
  TELL_READY = 0x81,
  TELL_FIX,
  TELL_TILES,
  TELL_LIST,
  TELL_CARD,
  TELL_ROUTE,
  TELL_WALK,
  TELL_KEEP,
  TELL_RELIEF,
  TELL_PHONE,
  TELL_LINE,
  TELL_SHOW,
  TELL_SORRY = 0x8f,
};

// In a type: to Bushline's own app on the phone, or from it. Without it, the phone script.
#define BY_APP 0x40
// What the app may be asked, a bit for each type, and one for each kind of LIST and of ROUTE. The watchface has
// no such app: only the watch app's wscript defines PHONE_APP.
#define LIST_BIT 16
#define ROUTE_BIT 24
#ifdef PHONE_APP
#define FOR_APP (1u << ASK_TILES | 1u << ASK_KEEP | 1u << ASK_PHONE | 1u << ASK_LINE | 1u << (LIST_BIT + LIST_YOURS) | \
  1u << (ROUTE_BIT + ROUTE_YOURS) | 1u << (ROUTE_BIT + ROUTE_BACK) | 1u << (ROUTE_BIT + ROUTE_RECORDED) | 1u << (ROUTE_BIT + ROUTE_PHONE))
#else
#define FOR_APP 0u
#endif

enum { WHERE_CHEAP, WHERE_ONCE, WHERE_LIVE, WHERE_STOP };
enum { LIST_STAYS, LIST_WALKS, LIST_YOURS, LIST_SEARCH };
enum { ROUTE_WALK, ROUTE_YOURS, ROUTE_TRACKS, ROUTE_BACK, ROUTE_RECORDED, ROUTE_PHONE };
enum { WALK_ON = 1, WALK_PAUSED, WALK_ENDED, WALK_DISCARDED };
enum { PHONE_SAY, PHONE_PAUSE, PHONE_CARRY_ON, PHONE_END };         // what the watch asks of the phone's walk
enum { PHONE_IDLE, PHONE_RECORDS, PHONE_PAUSED, PHONE_STOPPED };  // and how it is
// The first is what the link says of a question that nobody is there to answer, and Bushline of a route that takes too long.
enum { SORRY_NO_ANSWER, SORRY_NO_PERMISSION, SORRY_NO_FIX, SORRY_NO_NETWORK, SORRY_NO_WAY, SORRY_GONE, SORRY_FAR, SORRY_THERE, SORRY_ON_PHONE };

// Of a place in a list or on a card. Kinds up to 10 are those of the map's labels. A flag of BY_APP: its route is the app's to give.
enum { KIND_WALK = 11, KIND_ROUTE, KIND_RECORDED };
enum { PLACE_CLOSED = 1, PLACE_BOOKABLE = 2, PLACE_ALERT = 4, PLACE_LINE = 8, PLACE_NOT_DOC = 16, PLACE_END = 32 };

#define PROTOCOL 1
