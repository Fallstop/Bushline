/** The twin of common/c/messages.h. docs/formats.md, "Messages", describes the bodies. */
export const PROTOCOL = 1;
/** In a type: to Bushline's own app on the phone, or from it. */
export const BY_APP = 0x40;
export const ASK = { hello: 1, where: 2, tiles: 3, list: 4, card: 5, route: 6, walk: 7, keep: 8, relief: 9, phone: 10, line: 11 } as const;
export const TELL = { ready: 0x81, fix: 0x82, tiles: 0x83, list: 0x84, card: 0x85, route: 0x86, walk: 0x87, keep: 0x88, relief: 0x89, phone: 0x8a, line: 0x8b, show: 0x8c, sorry: 0x8f } as const;
export const WHERE = { cheap: 0, once: 1, live: 2, stop: 3 } as const;
export const LIST = { stays: 0, walks: 1, yours: 2, search: 3 } as const;
export const ROUTE = { walk: 0, yours: 1, tracks: 2, back: 3, recorded: 4, phone: 5 } as const;
export const WALK = { on: 1, paused: 2, ended: 3, discarded: 4 } as const;
export const SORRY = { noPermission: 1, noFix: 2, noNetwork: 3, noWay: 4, gone: 5, far: 6, there: 7, onPhone: 8 } as const;

/** Kinds up to 10 are those of the map's labels. */
export const KIND = { hut: 0, campsite: 1, shelter: 10, walk: 11, route: 12, recorded: 13 } as const;
export const PLACE = { closed: 1, bookable: 2, alert: 4, line: 8, notDoc: 16, end: 32 } as const;
