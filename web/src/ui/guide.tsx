// Page parts for the DOC guide: DOC's photos, introduction and sections,
// shown in DOC's own words, with the link back to DOC's page.

import { useState, type ReactNode } from 'react';
import type { Block, GuidePhoto, GuideSection } from '../lib/guide';
import { variant } from '../lib/guide';
import { More } from './common';
import { Icon } from './icons';
import { PhotoViewer } from './PhotoViewer';
import './guide.css';

/** DOC's blocks: small headings, paragraphs, and runs of bullets as one list. */
export function Blocks({ blocks }: { blocks: Block[] }) {
  const out: ReactNode[] = [];
  for (let i = 0; i < blocks.length; i++) {
    const [kind, text] = blocks[i];
    if (kind === 'li') {
      const items: string[] = [];
      while (i < blocks.length && blocks[i][0] === 'li') items.push(blocks[i++][1]);
      i--;
      out.push(
        <ul key={i} className="g-list">
          {items.map((t, j) => (
            <li key={j}>{t}</li>
          ))}
        </ul>,
      );
    } else if (kind === 'h') out.push(<h3 key={i} className="g-h">{text}</h3>);
    else out.push(<p key={i} className="g-p">{text}</p>);
  }
  return <>{out}</>;
}

/** One row of thumbnails; a photo that fails to load drops out. Tapping one opens the viewer. */
export function Photos({ photos }: { photos: GuidePhoto[] }) {
  const [open, setOpen] = useState<number | null>(null);
  const [gone, setGone] = useState<Set<number>>(new Set());
  const shown = photos.map((p, i) => ({ p, i })).filter(({ i }) => !gone.has(i));
  if (shown.length === 0) return null;
  return (
    <>
      <div className="g-strip" role="list" aria-label="Photos">
        {shown.map(({ p, i }) => {
          const t = variant(p, 'thumb');
          return (
            <button key={t.url} role="listitem" className="g-thumb" onClick={() => setOpen(i)} aria-label={p.alt || p.title || 'Photo'}>
              <img
                src={t.url}
                width={t.w}
                height={t.h}
                alt=""
                loading="lazy"
                decoding="async"
                onError={() => setGone((g) => new Set(g).add(i))}
              />
            </button>
          );
        })}
      </div>
      {open != null && (
        <PhotoViewer photos={shown.map((s) => s.p)} start={Math.max(0, shown.findIndex((s) => s.i === open))} onClose={() => setOpen(null)} />
      )}
    </>
  );
}

/** DOC's introduction, and any paragraphs that follow it, in body type. */
export function Intro({ intro, body }: { intro?: string; body?: Block[] }) {
  if (!intro && !body?.length) return null;
  return (
    <div className="g-intro">
      {intro && <p className="g-p">{intro}</p>}
      {body && <Blocks blocks={body} />}
    </div>
  );
}

/** DOC's page sections, each closed until asked for. */
export function Sections({ sections }: { sections?: GuideSection[] }) {
  if (!sections?.length) return null;
  return (
    <div className="g-sections">
      {sections.map((s, i) => (
        <More key={i} title={s.title}>
          <div className="g-section">
            {s.volatile && <p className="g-quiet">Prices and bookings change — check DOC before you book.</p>}
            <Blocks blocks={s.blocks} />
          </div>
        </More>
      ))}
    </div>
  );
}

export const DocLink = ({ url }: { url?: string }) =>
  url ? (
    <a className="g-doc-link" href={url} target="_blank" rel="noopener">
      <span className="t-section">Open on doc.govt.nz</span>
      <Icon name="external" size={18} />
    </a>
  ) : null;

export const GuideDate = ({ date }: { date: string }) => <p className="t-small g-date">DOC guide as of {date}</p>;
