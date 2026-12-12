// Shared by the terrain profile and relief workers. drawImage and getImageData
// are synchronous so concurrent downloads can share one scratch canvas per worker.
let scratch: OffscreenCanvasRenderingContext2D | undefined;

export async function terrainPixels(blob: Blob, size: number): Promise<ImageData> {
  const image = await createImageBitmap(blob, { colorSpaceConversion: 'none', premultiplyAlpha: 'none' });
  try {
    if (image.width !== size || image.height !== size) throw Error('Unexpected elevation tile dimensions');
    if (!scratch || scratch.canvas.width !== size) {
      const g = new OffscreenCanvas(size, size).getContext('2d', { willReadFrequently: true });
      if (!g) throw Error('No canvas for elevation tiles');
      g.globalCompositeOperation = 'copy'; // Transparent water must erase the previous tile.
      scratch = g;
    }
    scratch.drawImage(image, 0, 0);
    return scratch.getImageData(0, 0, size, size);
  } finally { image.close(); }
}

// The map uses opaque 0 m for missing relief. A profile always reads the raw
// mask instead. Neither path treats partially blended colours as heights.
export function fillSea(px: Uint8ClampedArray) {
  for (let i = 0; i < px.length; i += 4) {
    if (px[i + 3] === 255) continue;
    px[i] = 1; px[i + 1] = 134; px[i + 2] = 160; px[i + 3] = 255;
  }
}

export function terrainMetres(px: Uint8ClampedArray, i: number) {
  if (px[i + 3] !== 255) return NaN;
  return Math.fround((px[i] * 65536 + px[i+1] * 256 + px[i+2]) * 0.1 - 10000);
}
