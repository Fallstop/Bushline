// Loads the module and calls it. A page or a worker has one instance at a time.
//
// A Blood trap, or anything else thrown out of the module, leaves the call unfinished: its stack is not
// unwound and what it was changing may be half changed. So that instance is dropped, the caller gets an Error,
// and the next call starts a fresh instance of the same compiled module, which takes about a millisecond.
// Whoever keeps a handle into the module keeps `instance()` beside it, and makes a new one once they differ.

/** What the module calls. Other files add their functions before the first instance is made. */
export const imports = { env: {} };

let module;
let live;
/** The first instance on its way, for whoever asks while it is. */
let starting;

/** The exports of a new instance, its globals set up. */
function begin({ exports }) {
  exports.__wasm_call_ctors?.();
  return exports;
}

/** The exports of the live instance, made now if there is none. */
export function instance() {
  if (live) return live;
  if (!module) throw Error('The Topo module is not loaded');
  return live = begin(new WebAssembly.Instance(module, imports));
}

/** Let the instance go, and its memory with it. The next call starts a fresh one. */
export function drop() { live = undefined; }

/** Take the module, compiled or as bytes. */
export function initSync({ module: given }) {
  module ??= given instanceof WebAssembly.Module ? given : new WebAssembly.Module(given);
  return instance();
}

/**
 * Take the module as `initSync` does, or fetch it: by default the one beside this file. The page does not wait for it.
 * The promise has no value: whoever kept it would keep the first instance, and all its memory, for good.
 */
export default async function init({ module_or_path: given } = {}) {
  if (module) return;
  starting ??= start(given).finally(() => { starting = undefined; });
  return starting;
}

async function start(given) {
  given = await (given ?? new URL('topo_web_bg.wasm', import.meta.url));
  if (typeof given === 'string' || given instanceof URL || given instanceof Request) given = await fetch(given);
  if (given instanceof Response) {
    if (!given.ok) throw Error(`Topo module: HTTP ${given.status}`);
    const typed = given.headers.get('content-type')?.startsWith('application/wasm');
    given = typed ? await WebAssembly.compileStreaming(given) : await given.arrayBuffer();
  }
  const compiled = given instanceof WebAssembly.Module ? given : await WebAssembly.compile(given);
  const made = await WebAssembly.instantiate(compiled, imports);
  if (!module) [module, live] = [compiled, begin(made)];
}

/** The module's memory now. Do not keep it: growing the memory detaches it. */
export function memory() { return instance().memory.buffer; }

/** UTF-8 text in the module's memory. */
export function text(at, len) { return new TextDecoder().decode(new Uint8Array(memory(), at >>> 0, len >>> 0)); }

function lend(exports, array) {
  const size = array.byteLength;
  if (!size) return 0;
  const at = exports.blood_alloc(size, 16) >>> 0;
  if (!at) throw Error('The Topo module is out of memory');
  new Uint8Array(exports.memory.buffer).set(new Uint8Array(array.buffer, array.byteOffset, size), at);
  return at;
}

/** Call an export. A typed array is copied in for the length of the call, as the slice its parameter takes. */
export function call(name, ...args) {
  const exports = instance(), lent = [];
  try {
    const words = args.flatMap((arg) => {
      if (!ArrayBuffer.isView(arg)) return [arg];
      const at = lend(exports, arg);
      lent.push([at, arg.byteLength]);
      return [at, arg.length];
    });
    const result = exports[name](...words);
    for (const [at, size] of lent) if (at) exports.blood_free(at, size);
    return result;
  } catch (err) {
    if (live === exports) live = undefined;
    throw trapError(exports, err);
  }
}

/** The module stopped in the middle of a call, and everything in that instance with it. */
export class Stopped extends Error {}

/** Why a call stopped: the module notes a trap's kind, function and expression before it stops. */
function trapError(exports, err) {
  if (!(err instanceof WebAssembly.RuntimeError)) return err;
  const [kind, expression, fn, length] = new Uint32Array(exports.memory.buffer, exports.__blood_last_trap_ptr() >>> 0, 4);
  if (!kind) return new Stopped(`The Topo module stopped: ${err.message}`, { cause: err });
  const where = length ? new TextDecoder().decode(new Uint8Array(exports.memory.buffer, fn, length)) : `#${fn}`;
  return new Stopped(`The Topo module stopped: trap ${kind} in ${where}, expression ${expression}`, { cause: err });
}
