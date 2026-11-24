import { useEffect, useRef } from 'react';
import { useMap } from '../map/controller';

const NICE = [1, 2, 5];

/** The largest round distance whose ticks stay at least `min` pixels apart. */
function step(mpp: number, min: number) {
  const raw = mpp * min;
  const p = 10 ** Math.floor(Math.log10(raw));
  for (const n of NICE) if (n * p >= raw) return n * p;
  return 10 * p;
}

const label = (m: number) => (m >= 1000 ? `${+(m / 1000).toFixed(2)} km` : `${m} m`);

function draw(c: HTMLCanvasElement, mpp: number) {
  const dpr = window.devicePixelRatio || 1;
  const w = c.clientWidth, h = 30;
  // Resizing reallocates the canvas, so only when the size changes; clearRect empties it otherwise.
  if (c.width !== w * dpr) c.width = w * dpr;
  if (c.height !== h * dpr) c.height = h * dpr;
  const g = c.getContext('2d')!;
  g.setTransform(dpr, 0, 0, dpr, 0, 0);
  g.clearRect(0, 0, w, h);
  // The grab bar, centred, as every sheet has.
  g.fillStyle = '#d7d2cc';
  g.beginPath();
  g.roundRect(w / 2 - 18, 6, 36, 4, 2);
  g.fill();
  const major = step(mpp, 56);
  const minor = major / (String(major)[0] === '2' ? 4 : 5);
  const left = 18, right = w - 18;
  g.strokeStyle = '#6b6058';
  g.fillStyle = '#4c4038';
  g.font = '10px "Roboto Mono", monospace';
  g.textBaseline = 'alphabetic';
  for (let i = 0; ; i++) {
    const x = left + (i * minor) / mpp;
    if (x > right) break;
    const isMajor = Math.abs(((i * minor) / major) % 1) < 1e-6 || Math.abs(((i * minor) / major) % 1) > 1 - 1e-6;
    g.lineWidth = isMajor ? 1.2 : 0.8;
    g.beginPath();
    g.moveTo(x, 14);
    g.lineTo(x, isMajor ? 22 : 18);
    g.stroke();
    if (isMajor) {
      const text = i === 0 ? '0' : label(Math.round(i * minor));
      const tw = g.measureText(text).width;
      if (x + tw / 2 < right + 10) g.fillText(text, i === 0 ? x : x - tw / 2, 30);
    }
  }
  g.beginPath();
  g.lineWidth = 1;
  g.moveTo(left, 14);
  g.lineTo(right, 14);
  g.stroke();
}

/** The sheet's handle: a scale ruler for the map at its centre (RulerEdge on Android). */
export function Ruler() {
  const ref = useRef<HTMLCanvasElement>(null);
  // React renders only the label; the canvas redraws straight from the store as the map moves.
  const tick = useMap((s) => label(step(s.mpp, 56)));
  useEffect(() => {
    const c = ref.current;
    if (!c) return;
    let drawn = 0, width = 1;
    const redraw = () => {
      drawn = useMap.getState().mpp;
      width = c.clientWidth;
      draw(c, drawn);
    };
    const resized = new ResizeObserver(redraw);
    resized.observe(c);
    // Its type may arrive after the first draw, and a window can move to a screen of another density.
    void document.fonts?.load('10px "Roboto Mono"').then(redraw, () => {});
    let density: MediaQueryList | undefined;
    const onDensity = () => {
      density?.removeEventListener('change', onDensity);
      // A query for the density of the moment says only that it has changed, so it is made again each time.
      density = matchMedia(`(resolution: ${window.devicePixelRatio || 1}dppx)`);
      density.addEventListener('change', onDensity);
      redraw();
    };
    onDensity();
    // Panning north or south changes the scale by a hair every frame; a change that would move
    // no tick a tenth of a pixel draws the same ruler, so it is not drawn again.
    const stop = useMap.subscribe((s) => {
      if (Math.abs(s.mpp / drawn - 1) * width > 0.1) redraw();
    });
    return () => {
      stop();
      resized.disconnect();
      density?.removeEventListener('change', onDensity);
    };
  }, []);
  return <canvas ref={ref} className="ruler" aria-label={`Scale: ${tick} per tick`} role="img" />;
}
