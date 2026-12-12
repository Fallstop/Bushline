import { retryMap } from '../map/controller';
import { retryData } from '../map/mapData';
import { references, useMap, type Reference } from '../map/mapState';
import { PageHeader } from './common';
import { Icon } from './icons';

const label = { doc: 'DOC map data', 'doc-guide': 'DOC guide', places: 'place names' };

/** An unavailable download is different from a search that found no matching record. */
export function ReferenceStatus({ id }: { id: 'doc' | 'doc-guide' }) {
  const state = useMap(s => s.availability[id]);
  if (state === 'loading' || state === 'ready') {
    return <PageHeader title="Loading" meta={<span className="loading-dots">{label[id]}</span>} />;
  }
  return <div data-peek>
    <PageHeader title={label[id] + ' unavailable'} meta={state === 'absent'
      ? 'This map edition doesn’t include it.' : 'Check your connection and try again.'} />
    {state === 'failed' && <Retry id={id} />}
  </div>;
}

function Retry({ id }: { id?: Reference }) {
  return <button className="retry-route" onClick={() => { if (!retryData(id)) retryMap(); }}>Retry {id ? label[id] : 'downloads'}</button>;
}

/** Keep partial results and saved lines usable while another file is missing. */
export function MissingData({ guideOnly = false }: { guideOnly?: boolean }) {
  const availability = useMap(s => s.availability);
  const failed = references.filter(id => (!guideOnly || id === 'doc-guide') && availability[id] === 'failed');
  if (!failed.length) return null;
  return <div className="missing-data" role="status">
    <Icon name="noSignal" size={17} />
    <span className="t-small">{guideOnly ? 'DOC alerts unavailable' : 'Unavailable · ' + failed.map(id => label[id]).join(', ')}</span>
    <Retry id={failed.length === 1 ? failed[0] : undefined} />
  </div>;
}
