// DOC's current alerts for a hut, campsite or walk (docs/tile-api.md "Live data"). Each heading
// says how long DOC has had it up. When the copy is a few days old the check date shows closed only
// if an alert is recent enough to have changed; past 14 days it always shows. Kept quiet: one small line.

import { alertAge, alertSince, formatDay, formatSince, showChecked } from '../lib/alertAge';
import type { Alerts } from '../lib/guide';
import { useApp } from '../state/store';
import { useMap } from '../map/controller';
import { Blocks } from './guide';
import { Icon } from './icons';

const DocSite = ({ url }: { url?: string }) => (url ? <a href={url} target="_blank" rel="noopener">doc.govt.nz</a> : <>doc.govt.nz</>);

/** Nothing until the guide has loaded; then the alerts, or, once alert data is stale, one quiet line. */
export function GuideAlerts({ alerts, url, compact, now = new Date() }: { alerts?: Alerts; url?: string; compact?: boolean; now?: Date }) {
  const guide = useMap((s) => s.datasets.find((d) => d.id === 'doc-guide'));
  if (!guide) return null;
  const list = alerts?.alerts ?? [];
  if (list.length === 0) {
    const age = alertAge(guide.alertsAt, guide.snapshotDate, now);
    if (age?.freshness !== 'stale') return null;
    return (
      <p className="g-quiet g-alerts-unchecked">
        No DOC alerts as of {formatDay(age.at)} · <DocSite url={url} />
      </p>
    );
  }
  const age = alertAge(alerts?.fetchedAt, guide.snapshotDate, now);
  const since = list.map(alertSince);
  return (
    <details className={compact ? 'g-alerts g-alerts-compact' : 'g-alerts'} onToggle={e => {
      if (compact && e.currentTarget.open) useApp.getState().setDetent('full');
    }}>
      <summary>
        <Icon name="alert" size={16} />
        <span className="g-alert-headings">
          {(compact ? list.slice(0,1) : list).map((a, i) => (
            <span key={i} className="g-alert-heading">
              {compact && (list.length > 1 ? list.length + ' DOC alerts · ' : 'DOC alert · ')}{a.heading}
              {!compact && since[i] && <span className="g-alert-since"> · {formatSince(since[i]!, now)}</span>}
            </span>
          ))}
          {age && showChecked(age, since) && <span className="g-alert-aging">Checked with DOC on {formatDay(age.at)}</span>}
        </span>
        <span className="g-alerts-title">{list.length > 1 ? 'DOC alerts' : 'DOC alert'}</span>
        <Icon name="chevron" size={16} className="g-chevron" />
      </summary>
      <div className="g-alert-body">
        {list.map((a, i) => (
          <div key={i}>
            <h3 className="g-h">{a.heading}</h3>
            <Blocks blocks={a.blocks} />
            {a.links && (
              <p className="g-p g-alert-links">
                {a.links.map((l, j) => (
                  <span key={j}>
                    {j > 0 && ' · '}
                    <a href={l.url} target="_blank" rel="noopener">
                      {l.text}
                    </a>
                  </span>
                ))}
              </p>
            )}
            {a.date && !a.blocks.some(([, t]) => t.includes(a.date!)) && <p className="g-p">{a.date}</p>}
          </div>
        ))}
        {age && (
          <p className="g-alert-asof">
            DOC alerts as of {formatDay(age.at)}
            {age.freshness !== 'fresh' && (
              <>
                {' '}· latest on <DocSite url={url} />
              </>
            )}
          </p>
        )}
      </div>
    </details>
  );
}
