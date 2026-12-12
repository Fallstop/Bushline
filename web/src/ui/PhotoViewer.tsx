// DOC photos in a light lightbox: a paper card over a translucent scrim, so the page
// and map stay in view. Swipe or arrow keys move between photos; tap outside, Escape
// or a swipe down closes. The one-line credit under the photo opens the full credit
// (docs/doc-guide.md "Showing credits").

import { useEffect, useRef, useState, type PointerEvent } from 'react';
import { dismissBeforePage } from '../state/history';
import { createPortal } from 'react-dom';
import { variant, type GuidePhoto } from '../lib/guide';
import { Icon } from './icons';

/** "Jo Bloggs / DOC · CC BY 4.0" → "CC BY 4.0", and the author part, "Jo Bloggs / DOC". */
const licenceName = (p: GuidePhoto) => p.attribution.split(' · ').pop() ?? p.licence ?? '';
const author = (p: GuidePhoto) => p.attribution.split(' · ').slice(0, -1).join(' · ') || p.credit || 'DOC';

const link = (href: string | undefined, text: string) =>
  href ? (
    <a href={href} target="_blank" rel="noopener">
      {text}
    </a>
  ) : (
    text
  );

export function PhotoViewer({ photos, start, onClose }: { photos: GuidePhoto[]; start: number; onClose: () => void }) {
  const strip = useRef<HTMLDivElement>(null);
  const card = useRef<HTMLElement>(null);
  const drag = useRef<{ x: number; y: number } | null>(null);
  const box = useRef<HTMLDivElement>(null);
  const full = useRef<HTMLDivElement>(null);
  const [at, setAt] = useState(start);
  const [credit, setCredit] = useState(false);
  const p = photos[at];
  useEffect(() => dismissBeforePage(onClose),[onClose]);

  const go = (i: number) => {
    const el = strip.current;
    if (el && i >= 0 && i < photos.length) el.scrollTo({ left: i * el.clientWidth, behavior: 'smooth' });
  };

  // While open, the app underneath is inert (no focus, no screen reader); on close, focus goes
  // back to what opened the photos.
  // Read while rendering: by the time effects run, autoFocus has moved focus to Close.
  const [opener] = useState(() => document.activeElement as HTMLElement | null);
  useEffect(() => {
    const root = document.getElementById('root');
    root?.setAttribute('inert', '');
    return () => {
      root?.removeAttribute('inert');
      opener?.focus?.();
    };
  }, [opener]);

  useEffect(() => {
    if (credit) full.current?.focus();
  }, [credit]);

  useEffect(() => {
    const el = strip.current;
    if (el) el.scrollLeft = start * el.clientWidth;
    // Capture: Escape here closes the photos, not the page under them.
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
      else if (e.key === 'Tab') {
        // Focus stays among the photos' own controls.
        const els = [...(box.current?.querySelectorAll<HTMLElement>('button:not(:disabled), a[href], [tabindex="0"]') ?? [])].filter((x) => x.offsetParent);
        if (!els.length) return;
        const i = els.indexOf(document.activeElement as HTMLElement);
        els[(i + (e.shiftKey ? -1 : 1) + els.length) % els.length].focus();
      }
      else if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
        const el = strip.current;
        const i = el ? Math.round(el.scrollLeft / el.clientWidth) : 0;
        go(e.key === 'ArrowRight' ? i + 1 : i - 1);
      } else return;
      e.stopPropagation();
      e.preventDefault();
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, []);

  const onScroll = () => {
    const el = strip.current;
    if (!el) return;
    const i = Math.round(el.scrollLeft / el.clientWidth);
    if (i !== at) {
      setAt(i);
      setCredit(false);
    }
  };

  // Swipe down to close: the card follows the finger, and goes if pulled far enough.
  const down = (e: PointerEvent) => {
    if (e.pointerType !== 'mouse') drag.current = { x: e.clientX, y: e.clientY };
  };
  const move = (e: PointerEvent) => {
    const d = drag.current;
    if (!d || !card.current) return;
    const dy = e.clientY - d.y;
    if (dy > 0 && dy > Math.abs(e.clientX - d.x)) {
      // No easing while the finger holds it, so the card stays under the finger.
      card.current.style.transition = 'none';
      card.current.style.transform = `translateY(${dy}px)`;
    }
  };
  const up = (e: PointerEvent) => {
    const d = drag.current;
    drag.current = null;
    if (!d || !card.current) return;
    const dy = e.clientY - d.y;
    card.current.style.transition = '';
    if (dy > 90 && dy > 2 * Math.abs(e.clientX - d.x)) onClose();
    else card.current.style.transform = '';
  };

  return createPortal(
    <div
      ref={box}
      className="lightbox"
      role="dialog"
      aria-modal="true"
      aria-label="Photos"
      onClick={(e) => e.target === e.currentTarget && onClose()}
      onPointerDown={down}
      onPointerMove={move}
      onPointerUp={up}
      onPointerCancel={up}
    >
      <figure ref={card} className="lb-card">
        <div className="lb-head">
          {photos.length > 1 && (
            <span className="lb-count">
              {at + 1} of {photos.length}
            </span>
          )}
          <button className="round-icon lb-close" onClick={onClose} aria-label="Close photos" autoFocus>
            <Icon name="close" size={17} />
          </button>
        </div>
        <div ref={strip} className="lb-strip" onScroll={onScroll}>
          {photos.map((ph) => {
            const v = variant(ph, 'full');
            return (
              <div key={v.url} className="lb-slide">
                <img src={v.url} width={v.w} height={v.h} alt={ph.alt ?? ''} decoding="async" draggable={false} />
              </div>
            );
          })}
        </div>
        <figcaption className="lb-caption">
          {credit ? (
            <div className="lb-credit-full" ref={full} tabIndex={-1}>
              {p.title && <p className="lb-title">{p.title}</p>}
              <p>
                Photo: {link(p.creditUrl, author(p))} · {link(p.licenceUrl, licenceName(p))}
              </p>
              {p.source && <p>{link(p.source, 'From doc.govt.nz')}</p>}
            </div>
          ) : (
            <button className="lb-credit" onClick={() => setCredit(true)} aria-label={`Photo credit: ${p.attribution}. Show full credit`}>
              {p.attribution}
            </button>
          )}
        </figcaption>
      </figure>
      {photos.length > 1 && (
        <div className="lb-arrows">
          <button className="island" onClick={() => go(at - 1)} disabled={at === 0} aria-label="Previous photo">
            <Icon name="back" size={20} />
          </button>
          <button className="island" onClick={() => go(at + 1)} disabled={at === photos.length - 1} aria-label="Next photo">
            <Icon name="next" size={20} />
          </button>
        </div>
      )}
    </div>,
    document.body,
  );
}
