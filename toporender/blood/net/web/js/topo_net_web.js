// The walking network in WebAssembly, as a routing worker uses it. A worker has one instance of the module at a time.
//
// A Blood trap leaves a call unfinished: its stack is not unwound and what it was changing may be half changed. So
// that instance is dropped, the caller gets an Error, and each session is opened again by its next call, without its
// tiles and without a search in progress.

let module;
let live;
/** The first instance on its way, for whoever asks while it is. */
let starting;
let reply, refusal;

const seen = (at, len) => new Uint8Array(live.memory.buffer, at >>> 0, len >>> 0);
const text = (at, len) => new TextDecoder().decode(seen(at, len));
const imports = {
  env: {
    net_reply(at, len) { reply = seen(at, len).slice(); },
    net_refuse(at, len) { refusal = text(at, len); },
  },
};

function begin({ exports }) {
  exports.__wasm_call_ctors?.();
  return exports;
}

/** The exports of the live instance, made now if there is none. */
function instance() {
  if (!live && !module) throw Error('The walking module is not loaded');
  return live ??= begin(new WebAssembly.Instance(module, imports));
}

/** Take the module, compiled or as bytes. */
export function initSync({ module: given }) {
  module ??= given instanceof WebAssembly.Module ? given : new WebAssembly.Module(given);
  return instance();
}

/** Take the module as `initSync` does, or fetch it: by default the one beside this file. The promise has no value. */
export default async function init({ module_or_path: given } = {}) {
  if (!module) await (starting ??= start(given).finally(() => { starting = undefined; }));
}

async function start(given) {
  given = await (given ?? new URL('topo_net_web_bg.wasm', import.meta.url));
  if (typeof given === 'string' || given instanceof URL || given instanceof Request) given = await fetch(given);
  if (given instanceof Response) {
    if (!given.ok) throw Error(`Walking module: HTTP ${given.status}`);
    const typed = given.headers.get('content-type')?.startsWith('application/wasm');
    given = typed ? await WebAssembly.compileStreaming(given) : await given.arrayBuffer();
  }
  module = given instanceof WebAssembly.Module ? given : await WebAssembly.compile(given);
  live = begin(await WebAssembly.instantiate(module, imports));
}

/** Call an export, with bytes for its last argument if there are any. Returns its result; `reply` is what it showed. */
function ask(name, args, bytes) {
  const exports = instance();
  reply = refusal = undefined;
  try {
    let at = 0;
    if (bytes?.length) {
      at = exports.blood_alloc(bytes.length, 16) >>> 0;
      if (!at) throw Error('The walking module is out of memory');
      seen(at, bytes.length).set(bytes);
    }
    const result = bytes ? exports[name](...args, at, bytes.length) : exports[name](...args);
    if (at) exports.blood_free(at, bytes.length);
    if (refusal === undefined) return result;
  } catch (err) {
    live = undefined;
    throw err instanceof WebAssembly.RuntimeError ? Error(`The walking module stopped: ${where(exports) ?? err.message}`, { cause: err }) : err;
  }
  throw Error(refusal);
}

/** The module notes a trap's kind, function and expression before it stops. */
function where(exports) {
  const [kind, expression, fn, length] = new Uint32Array(exports.memory.buffer, exports.__blood_last_trap_ptr() >>> 0, 4);
  if (!kind) return undefined;
  const name = length ? new TextDecoder().decode(new Uint8Array(exports.memory.buffer, fn, length)) : `#${fn}`;
  return `trap ${kind} in ${name}, expression ${expression}`;
}

/** One network and one search at a time. Points are longitude and latitude; answers are the bytes that session.blood describes. */
export class WalkSession {
  #head;
  #handle;
  /** The instance the handle is good for. */
  #home;

  /** @param {Uint8Array} head the start of a network file, at least its header */
  constructor(head) {
    this.#head = head.slice();
    this.#open();
  }

  #open() {
    this.#handle = ask('net_open', [], this.#head);
    this.#home = live;
  }

  #ask(name, args, bytes) {
    if (!this.#head) throw Error('This walk session has been freed');
    if (this.#home !== instance()) this.#open();
    ask(name, [this.#handle, ...args], bytes);
    return reply;
  }

  /** Give the session a tile it asked for: the bytes of its block in the file. */
  insert(tile, block) { this.#ask('net_insert', [tile], block); }

  /** The nearest place on the network within `radius` metres, or the tiles needed first. */
  snap(lon, lat, radius) { return this.#ask('net_snap', [lon, lat, radius]); }

  /** Start a search, in place of any in progress. */
  begin(fromLon, fromLat, toLon, toLat) { this.#ask('net_begin', [fromLon, fromLat, toLon, toLat]); }

  /** Go on with the search: the tiles needed next, or the finished route. Undefined without a search. */
  step() { return this.#ask('net_step', []); }

  free() {
    if (this.#head && this.#home === live) ask('net_free', [this.#handle]);
    this.#head = undefined;
  }
}
if (Symbol.dispose) WalkSession.prototype[Symbol.dispose] = WalkSession.prototype.free;
