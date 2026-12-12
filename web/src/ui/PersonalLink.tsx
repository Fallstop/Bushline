import { useState } from 'react';
import { usePersonal, writeLayer } from '../custom/catalog';
import { provider, type Layer } from '../custom/model';
import { useApp } from '../state/store';
import { Switch } from './common';
import { Icon } from './icons';

export function LayerSwitch({ layer }: { layer: Layer }) {
  const [failed, setFailed] = useState(false);
  const error = usePersonal(s => s.problems[layer.id]);
  const detail = layer.kind === 'image' ? 'Image on this device' : provider(layer.url);
  return <>
    <Switch label={layer.name} detail={detail + ' · ' + Math.round(layer.opacity*100) + '%'} on={layer.visible}
      onChange={() => {
        setFailed(false);
        void writeLayer({ ...layer, visible:!layer.visible }).catch(() => setFailed(true));
      }} />
    {(failed || error) && <p className="note warn" role="alert">{failed ? 'Couldn’t update this layer. Check the latest version and try again.' : error}</p>}
  </>;
}

export function PersonalLink({ controls = false }: { controls?: boolean }) {
  const rows = usePersonal(s => s.rows);
  return <>
    <button className="offline-link" onClick={() => useApp.getState().open({ page:'personal' },'half')}>
      <Icon name="layers" size={20} />Your layers
      <span className="t-small">{rows.length ? rows.length + ' saved' : 'Image or tile URL'}</span>
      <Icon name="next" size={17} />
    </button>
    {controls && rows.map(row => <LayerSwitch key={row.id} layer={row} />)}
  </>;
}
