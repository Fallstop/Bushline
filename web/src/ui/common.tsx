import type { ReactNode } from 'react';
import { useApp, visit } from '../state/store';
import { Icon, type IconName } from './icons';

export function PageHeader({ eyebrow, title, meta, action, back = true, close = true }: { action?: ReactNode; eyebrow?: string; title: string; meta?: ReactNode; back?: boolean; close?: boolean }) {
  const app = useApp();
  return (
    <header className="page-header" data-grab>
      {back && (app.stack.length > 2 || (app.stack.length === 2 && visit(app.stack[0]).query)) && (
        <button className="round-icon" onClick={app.back} aria-label="Back">
          <Icon name="back" size={19} />
        </button>
      )}
      <div className="titles">
        {eyebrow && <div className="t-eyebrow">{eyebrow}</div>}
        <h1 className="t-title">{title}</h1>
        {meta && <div className="t-meta">{meta}</div>}
      </div>
      {action}
      {close && (
        <button className="round-icon" onClick={app.home} aria-label="Close">
          <Icon name="close" size={19} />
        </button>
      )}
    </header>
  );
}

export const Section = ({ title, children }: { title: string; children: ReactNode }) => (
  <section>
    <h2 className="t-section section-title">{title}</h2>
    {children}
  </section>
);

export const Fact = ({ k, v }: { k: string; v: ReactNode }) => (
  <div className="fact">
    <div className="k">{k}</div>
    <div className="v">{v}</div>
  </div>
);

export type Mark = 'map' | 'route' | 'track' | 'hut' | 'campsite' | 'walk' | 'place' | 'coords';
const MARK_ICON: { [m in Mark]: IconName } = { map: 'map', route: 'route', track: 'route', hut: 'hut', campsite: 'tent', walk: 'walk', place: 'pin', coords: 'pin' };

export const KindMark = ({ kind, alerts }: { kind: Mark; alerts?: number }) => (
  <span className={`kind-mark ${kind}`}>
    <Icon name={MARK_ICON[kind]} size={18} />
    {!!alerts && <span className="site-alert" role="img" aria-label={alerts === 1 ? 'DOC alert' : alerts + ' DOC alerts'}>
      <Icon name="alert" size={15} />
    </span>}
  </span>
);

export function Row({ mark, alerts, title, sub, trail, onClick }: { mark?: Mark; alerts?: number; title: string; sub?: string; trail?: string; onClick?: () => void }) {
  const body = (
    <>
      {mark && <KindMark kind={mark} alerts={alerts} />}
      <span className="row-text">
        <span className="row-title">{title}</span>
        {sub && <span className="row-sub" style={{ display: 'block' }}>{sub}</span>}
      </span>
      {trail && <span className="row-trail">{trail}</span>}
    </>
  );
  return onClick ? (
    <button className={`row${mark ? ' marked' : ''}`} onClick={onClick}>
      {body}
    </button>
  ) : (
    <div className={`row${mark ? ' marked' : ''}`}>{body}</div>
  );
}

export function Tool({ title, name, disabled, run }: { title: string; name: IconName; disabled?: boolean; run: () => void }) {
  return <button className="tool" title={title} aria-label={title} disabled={disabled} onClick={run}><Icon name={name} size={20} /></button>;
}

export const Action = ({ icon, children, primary, onClick, disabled }: { icon?: IconName; children: ReactNode; primary?: boolean; onClick: () => void; disabled?: boolean }) => (
  <button disabled={disabled} className={`action${primary ? ' primary' : ''}`} onClick={onClick}>
    {icon && <Icon name={icon} size={18} />}
    {children}
  </button>
);

export const Switch = ({ label, detail, on, onChange, disabled }: { disabled?: boolean; label: string; detail?: string; on: boolean; onChange: () => void }) => (
  <button className="switch-row" role="switch" disabled={disabled} aria-checked={on} onClick={onChange}>
    <span className="row-text">
      <span className="t-label">{label}</span>
      {detail && <span className="t-small" style={{ display: 'block' }}>{detail}</span>}
    </span>
    <span className={`switch${on ? ' on' : ''}`} />
  </button>
);

export function More({ title, children }: { title: string; children: ReactNode }) {
  return (
    <details className="more">
      <summary>
        <span className="t-section">{title}</span>
        <Icon name="chevron" size={18} />
      </summary>
      {children}
    </details>
  );
}

/** "2026-11-24" → "24 Nov 2026". */
export const snapshot = (date?: string) => (date ? new Date(`${date}T00:00:00`).toLocaleDateString('en-NZ', { day: 'numeric', month: 'short', year: 'numeric' }) : '');

/** "OPEN" → "Open", "Great walk/easy tramping track" unchanged. */
export const sentence = (s: string) => (s === s.toUpperCase() ? s.charAt(0) + s.slice(1).toLowerCase() : s.charAt(0).toUpperCase() + s.slice(1));
