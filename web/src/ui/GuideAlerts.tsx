// DOC's current alerts for a hut, campsite or walk, and how old they are (docs/tile-api.md
// "Live data"): past 3 days they may be out of date; past 14 the refresh has stopped, so DOC's
// text is held back and the page sends people to DOC instead.

import { alertAge, formatDay } from '../lib/alertAge';
import type { Alerts } from '../lib/guide';
import { useMap } from '../map/controller';
import { Blocks } from './guide';
import { Icon } from './icons';

const DocSite = ({ url }: { url?: string }) => (url ? <a href={url} target="_blank" rel="noopener">check doc.govt.nz</a> : <>check doc.govt.nz</>);

/** Nothing until the guide has loaded; then the alerts, or, once alert data is stale, one quiet line. */
export function GuideAlerts({ alerts, url, now = new Date() }: { alerts?: Alerts; url?: string; now?: Date }) {
  const guide = useMap((s) => s.datasets.find((d) => d.id === 'doc-guide'));
  if (!guide) return null;
  const list = alerts?.alerts ?? [];
  if (list.length === 0) {
    const age = alertAge(guide.alertsAt, guide.snapshotDate, now);
    if (age?.freshness !== 'stale') return null;
    return (
      <p className="g-quiet g-alerts-unchecked">
        Alerts not checked since {formatDay(age.at)} — <DocSite url={url} />
      </p>
    );
  }
  const age = alertAge(alerts?.fetchedAt, guide.snapshotDate, now);
  const headings = list.map((a, i) => (
    <span key={i} className="g-alert-heading">
      {a.heading}
    </span>
  ));
  if (age?.freshness === 'stale')
    return (
      <div className="g-alerts g-alerts-stale">
        <div className="g-alerts-row">
          <Icon name="alert" size={16} />
          <span className="g-alert-headings">{headings}</span>
        </div>
        <p className="g-alert-asof">
          DOC alerts as of {formatDay(age.at)}, so they may have changed — <DocSite url={url} />
        </p>
      </div>
    );
  return (
    <details className="g-alerts">
      <summary>
        <Icon name="alert" size={16} />
        <span className="g-alert-headings">
          {headings}
          {age?.freshness === 'aging' && <span className="g-alert-aging">As of {formatDay(age.at)}, may be out of date</span>}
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
            {age.freshness === 'aging' && (
              <>
                {' '}— may be out of date, <DocSite url={url} />
              </>
            )}
          </p>
        )}
      </div>
    </details>
  );
}
