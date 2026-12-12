import { useMemo } from 'react';
import { resetNorth, useMap } from '../map/controller';
import { currentPage, useApp } from '../state/store';
import { compassPoint } from '../lib/geo';
import { Icon } from './icons';

const PX_PER_DEG = 3.4;

/** The heading tape, ticked every 5° for three turns so it can slide without wrapping. */
function Tape() {
  return useMemo(() => {
    const ticks = [];
    for (let d = -360; d <= 720; d += 5) {
      const x = (d + 360) * PX_PER_DEG;
      const a = ((d % 360) + 360) % 360;
      const major = a % 15 === 0;
      ticks.push(<line key={`t${d}`} x1={x} x2={x} y1={48} y2={major ? 34 : 40} stroke="#4c4038" strokeWidth={major ? 1.3 : 0.9} strokeLinecap="round" />);
      if (a % 30 === 0) {
        const cardinal = ({ 0: 'N', 90: 'E', 180: 'S', 270: 'W' } as { [k: number]: string })[a];
        ticks.push(
          <text key={`l${d}`} x={x} y={30} textAnchor="middle" fontFamily="Roboto Condensed, sans-serif" fontSize={cardinal ? 12 : 10.5} fontWeight={cardinal ? 700 : 500} fill={cardinal ? '#2a211b' : '#6b6058'}>
            {cardinal ?? a}
          </text>,
        );
      }
    }
    return (
      <svg width={1080 * PX_PER_DEG} viewBox={`0 0 ${1080 * PX_PER_DEG} 48`} className="tape">
        {ticks}
      </svg>
    );
  }, []);
}

export function TopBar() {
  const bearing = useMap((s) => s.bearing);
  const app = useApp();
  const page = currentPage(app).page;
  const layersOpen = page === 'layers' || page === 'key';
  const heading = ((Math.round(bearing) % 360) + 360) % 360;
  return (
    <div className="topbar">
      <button className={`island${heading !== 0 ? ' ink' : ''}`} onClick={resetNorth} aria-label={heading ? 'Turn the map north up' : 'North is up'} title="North up">
        <Icon name="north" style={{ transform: `rotate(${-bearing}deg)`, transition: 'transform 80ms linear' }} />
      </button>
      <div className="bezel" onClick={resetNorth} role="img" aria-label={`Map bearing ${heading}°, ${compassPoint(heading)} up`}>
        <div style={{ position: 'absolute', inset: 0, transform: `translateX(${-(bearing + 360) * PX_PER_DEG}px)` }}>
          <Tape />
        </div>
        <span className="readout">
          {String(heading).padStart(3, '0')}° {compassPoint(heading)}
        </span>
      </div>
      <button className="island" aria-pressed={layersOpen} aria-label="Map layers" title="Map layers" onClick={() => (layersOpen ? app.back() : app.open({ page: 'layers' }, 'half'))}>
        <Icon name="layers" />
      </button>
    </div>
  );
}
