/// <reference lib="webworker" />
export {};

const worker = self as unknown as DedicatedWorkerGlobalScope;
worker.onmessage = async ({data}) => {
  const { file, width, height } = data;
  try {
    const image = await createImageBitmap(file, { resizeWidth:width, resizeHeight:height, resizeQuality:'high' });
    const canvas = new OffscreenCanvas(width,height);
    try { canvas.getContext('2d')!.drawImage(image,0,0,width,height); }
    finally { image.close(); }
    const blob = await canvas.convertToBlob({ type:'image/webp',quality:0.94 });
    worker.postMessage(blob);
  } catch { worker.postMessage(undefined); }
};
