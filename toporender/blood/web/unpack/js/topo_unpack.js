// The zstd decoder in WebAssembly. Each file has an instance of its own, so that its memory, which holds the file both
// packed and unpacked, can go as soon as the file is out.

let module;

/** Fetch and compile the module, by default the one beside this file. A failure is not kept: the next call tries again. */
export function load(given) {
  return module ??= compiled(given).catch((err) => {
    module = undefined;
    throw err;
  });
}

async function compiled(given = new URL('topo_unpack_bg.wasm', import.meta.url)) {
  if (!(given instanceof URL)) return WebAssembly.compile(given);
  const res = await fetch(given);
  if (!res.ok) throw Error(`Decoder: HTTP ${res.status}`);
  const typed = res.headers.get('content-type')?.startsWith('application/wasm');
  return typed ? WebAssembly.compileStreaming(res) : WebAssembly.compile(await res.arrayBuffer());
}

/** The file in a zstd frame, which must have `size` bytes. */
export async function unpack(frame, size) {
  let file;
  const seen = (at, len) => new Uint8Array(exports.memory.buffer, at >>> 0, len >>> 0);
  const env = { unpack_reply(at, len) { file = seen(at, len).slice().buffer; } };
  const { exports } = await WebAssembly.instantiate(await load(), { env });
  exports.__wasm_call_ctors?.();
  const at = exports.blood_alloc(frame.length, 16);
  if (!at) throw Error('No memory to unpack a file in');
  seen(at, frame.length).set(frame);
  if (!exports.unpack_file(at, frame.length, size)) throw Error('A file could not be unpacked');
  return file;
}
