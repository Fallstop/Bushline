// Full-screen DOC photos: swipe (or arrow keys) between them; the one-line credit sits
// in a corner and opens the full credit (docs/doc-guide.md "Showing credits").

import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { variant, type GuidePhoto } from '../lib/guide';
import { Icon } from './icons';

/** "Jo Bloggs / DOC · CC BY 4.0" → "CC BY 4.0", and the author part, "Jo Bloggs / DOC". */
const licenceName = (p: GuidePhoto) => p.attribution.split(' · ').pop() ?? p.licence ?? '';
const author = (p: GuidePhoto) => p.attribution.split(' · ').slice(0, -1).join(' · ') || p.credit || 'DOC';

export function PhotoViewer({ photos, start, onClose }: { photos: GuidePhoto[]; start: number; onClose: () => void }) {
  const strip = useRef<HTMLDivElement>(null);
  const [at, setAt] = useState(start);
  const [credit, setCredit] = useState(false);
  const p = photos[at];

  const go = (i: number) => {
    const el = strip.current;
    if (el && i >= 0 && i < photos.length) el.scrollTo({ left: i * el.clientWidth, behavior: 'smooth' });
  };

  useEffect(() => {
    const el = strip.current;
    if (el) el.scrollLeft = start * el.clientWidth;
    // Capture: Escape here closes the viewer, not the page under it.
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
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

  return createPortal(
    <div className="viewer" role="dialog" aria-modal="true" aria-label="Photos">
      <div ref={strip} className="viewer-strip" onScroll={onScroll}>
        {photos.map((ph) => {
          const v = variant(ph, 'full');
          return (
            <div key={v.url} className="viewer-slide" onClick={() => setCredit(false)}>
              <img src={v.url} width={v.w} height={v.h} alt={ph.alt ?? ''} decoding="async" />
            </div>
          );
        })}
      </div>
      <div className="viewer-top">
        {photos.length > 1 && (
          <span className="viewer-count">
            {at + 1} of {photos.length}
          </span>
        )}
        <button className="viewer-button" onClick={onClose} aria-label="Close photos" autoFocus>
          <Icon name="close" size={20} />
        </button>
      </div>
      {photos.length > 1 && (
        <div className="viewer-arrows">
          <button className="viewer-button" onClick={() => go(at - 1)} disabled={at === 0} aria-label="Previous photo">
            <Icon name="back" size={20} />
          </button>
          <button className="viewer-button" onClick={() => go(at + 1)} disabled={at === photos.length - 1} aria-label="Next photo">
            <Icon name="next" size={20} />
          </button>
        </div>
      )}
      {credit ? (
        <div className="viewer-credit-card">
          {p.title && <p className="viewer-title">{p.title}</p>}
          <p>
            Photo:{' '}
            {p.creditUrl ? (
              <a href={p.creditUrl} target="_blank" rel="noopener">
                {author(p)}
              </a>
            ) : (
              author(p)
            )}
            {' · '}
            {p.licenceUrl ? (
              <a href={p.licenceUrl} target="_blank" rel="noopener">
                {licenceName(p)}
              </a>
            ) : (
              licenceName(p)
            )}
          </p>
          {p.source && (
            <p>
              <a href={p.source} target="_blank" rel="noopener">
                From doc.govt.nz
              </a>
            </p>
          )}
        </div>
      ) : (
        <button className="viewer-credit" onClick={() => setCredit(true)} aria-label={`Photo credit: ${p.attribution}`}>
          {p.attribution}
        </button>
      )}
    </div>,
    document.body,
  );
}
