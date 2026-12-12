export interface LocalImage { blob: Blob; width: number; height: number }
const tooLarge = 'Choose an image up to 24 MB and 48 megapixels. Crop the map border first if needed.';

export function fitPixels(width: number, height: number) {
  if (!Number.isFinite(width*height) || width*height > 48_000_000 || Math.min(width,height) < 2) throw new Error(tooLarge);
  const ratio = Math.min(1,3072/Math.max(width,height),Math.sqrt(6_000_000/(width*height)));
  return { width:Math.max(2,Math.floor(width*ratio)), height:Math.max(2,Math.floor(height*ratio)) };
}

/** The browser applies camera orientation before reporting the image dimensions.
 * Use a local object URL. No file contents or metadata leave this tab. */
export async function localImage(file: File, signal: AbortSignal) {
  if (file.size > 24_000_000) throw new Error(tooLarge);
  if (!/^image\/(png|jpeg|webp)$/.test(file.type)) throw new Error('Choose a PNG, JPEG or WebP image.');
  const url = URL.createObjectURL(file);
  try {
    const img = new Image();
    await new Promise<void>((resolve,reject) => {
      img.onload = () => resolve();
      img.onerror = () => reject(new Error('Can’t read the image. Choose another map.'));
      img.src = url;
    });
    const size = fitPixels(img.naturalWidth,img.naturalHeight);
    signal.throwIfAborted();
    // Small PNG map scans can be retained exactly. Re-encode camera shots to
    // normalise orientation and avoid storing a large original a second time.
    if (file.type === 'image/png' && size.width === img.naturalWidth && size.height === img.naturalHeight && file.size < 2_000_000) {
      const header = new Uint8Array(await file.slice(0,8).arrayBuffer());
      if (header.join() === '137,80,78,71,13,10,26,10') return { blob:file,...size };
    }
    return await new Promise<LocalImage>((resolve,reject) => {
      const worker = new Worker(new URL('./image.worker.ts',import.meta.url), { type:'module' });
      const close = () => { worker.terminate(); signal.removeEventListener('abort',abort); };
      const abort = () => { close(); reject(signal.reason); };
      const fail = () => { close(); reject(new Error('Couldn’t prepare this image. Try a smaller PNG.')); };
      signal.addEventListener('abort',abort,{once:true});
      worker.onmessage = ({data}) => {
        if (!(data instanceof Blob) || !data.size) return fail();
        close();
        resolve({ blob:data,...size });
      };
      worker.onerror = worker.onmessageerror = fail;
      worker.postMessage({file,...size});
    });
  } finally { URL.revokeObjectURL(url); }
}
