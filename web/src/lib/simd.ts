/** An empty function but for one vector instruction. */
const PROBE = [0, 97, 115, 109, 1, 0, 0, 0, 1, 5, 1, 96, 0, 1, 123, 3, 2, 1, 0, 10, 10, 1, 8, 0, 65, 0, 253, 15, 253, 98, 11];

/**
 * Whether this browser can run the vector Topo module, which uses WebAssembly's vector instructions. Every browser
 * the site is built for has them, except on old processors, or with WebAssembly switched off.
 */
export const runsTopo = () => typeof WebAssembly === 'object' && WebAssembly.validate(new Uint8Array(PROBE));
