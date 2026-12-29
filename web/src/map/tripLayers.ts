import { useWalk } from '../recording/store';
import type { GeoJSONSource, Map as MlMap } from 'maplibre-gl';
import type { LngLat } from '../lib/geo';
import { useApp } from '../state/store';
import { useLibrary } from '../planner/library';
import { useTransfer } from '../planner/transfer';
import { usePlan } from '../planner/plan';
import { useFollow } from '../planner/follow';
import { courseLine, type Course } from '../planner/progress';
import { same } from '../planner/model';
import type { IndexRow, Leg, Waypoint } from '../planner/model';

const PINS = 'trip-saved';
const PATH = 'trip-path';
const NODES = 'trip-nodes';
const ink = '#70299c';
const marker = '#ae4029';
const walked = '#176a99';

function data(map: MlMap, id: string, features: GeoJSON.Feature[], layers: () => void) {
  const geo: GeoJSON.FeatureCollection = { type: 'FeatureCollection', features };
  const source = map.getSource<GeoJSONSource>(id);
  if (source) source.setData(geo);
  else if (features.length) {
    map.addSource(id, { type: 'geojson', data: geo, tolerance: 0.25, maxzoom: 17 });
    layers();
  }
}

function point(at: LngLat, properties: Record<string, unknown>): GeoJSON.Feature<GeoJSON.Point> {
  return { type: 'Feature', geometry: { type: 'Point', coordinates: at }, properties };
}

// Personal lines sit below the live position, regardless of which source loads first.
const belowPosition = (map: MlMap) => map.getLayer('position-accuracy') ? 'position-accuracy' : undefined;

function setPins(map: MlMap, rows: IndexRow[]) {
  const pins = [];
  for (const r of rows) if (r.type === 'place') pins.push(point(r.point.at, { id: r.id, name: r.name }));
  data(map, PINS, pins, () => {
    const before = map.getLayer(PATH) ? PATH : map.getLayer(NODES) ? 'trip-halo' : belowPosition(map);
    map.addLayer({ id: PINS, type: 'circle', source: PINS, paint: {
      'circle-color': marker, 'circle-stroke-width': 2, 'circle-stroke-color': 'white',
      'circle-radius': ['interpolate', ['linear'], ['zoom'], 5, 3, 12, 6],
    } }, before);
    map.addLayer({ id: 'trip-pin-names', type: 'symbol', source: PINS, minzoom: 11, layout: {
      'text-font': ['Noto Sans Medium'], 'text-field': ['get', 'name'], 'text-size': 12,
      'text-offset': [0, 0.8], 'text-anchor': 'top', 'text-max-width': 12,
    }, paint: { 'text-color': '#722811', 'text-halo-color': '#fff', 'text-halo-width': 1.5 } }, before);
  });
}

function setLine(map: MlMap, legs: Leg[], directed: boolean, loop?: LngLat[]) {
  const lines: GeoJSON.Feature<GeoJSON.LineString | GeoJSON.Polygon>[] = [];
  if (loop) lines.push({ type: 'Feature', properties: { directed: false },
    geometry: { type: 'Polygon', coordinates: [[...loop, loop[0]]] } });
  for (const leg of legs) for (const run of leg.runs) {
    if (run.line.length < 2) continue;
    lines.push({ type: 'Feature', geometry: { type: 'LineString', coordinates: run.line },
      properties: { directed, dashed: run.kind === 'straight' || !!run.closed, closed: !!run.closed, walk: run.kind === 'recorded' } });
  }
  data(map, PATH, lines, () => {
    const before = map.getLayer(NODES) ? 'trip-halo' : belowPosition(map);
    map.addLayer({ id: 'trip-loop-fill', type: 'fill', source: PATH,
      filter: ['==', ['geometry-type'], 'Polygon'], paint: { 'fill-color': ink, 'fill-opacity': 0.13 } }, before);
    for (const casing of [true, false]) for (const dashed of [false, true]) {
      const id = casing ? (dashed ? 'trip-gap-case' : PATH) : (dashed ? 'trip-gap' : 'trip-line');
      map.addLayer({ id, type: 'line', source: PATH, filter: ['==', ['get', 'dashed'], dashed],
        layout: { 'line-join': 'round', 'line-cap': 'round' },
        paint: {
          'line-color': casing ? '#ffffff' : ['case', ['get', 'closed'], marker, ['get', 'walk'], walked, ink],
          'line-width': casing ? 7.5 : 4.5, 'line-opacity': casing ? 0.9 : 1,
          ...(dashed ? { 'line-dasharray': casing ? [1.8, 1.8] : [3, 3] } : {}),
        } }, before);
    }
    map.addLayer({ id: 'trip-direction', type: 'symbol', source: PATH, filter: ['get', 'directed'],
      layout: {
        'symbol-placement': 'line', 'symbol-spacing': 118,
        'text-font': ['Noto Sans Medium'], 'text-field': '>', 'text-size': 17,
        'text-rotation-alignment': 'map', 'text-keep-upright': false,
        'text-allow-overlap': true, 'text-ignore-placement': true,
      }, paint: {
        'text-color': '#fff', 'text-halo-width': 1.5,
        'text-halo-color': ['case', ['get', 'closed'], marker, ['get', 'walk'], walked, ink],
      } }, before);
  });
}

type NodePoint = Waypoint & { control?: boolean };

function setNodes(map: MlMap, points: NodePoint[], selected: number | undefined, numbered: boolean, walk: boolean, directed: boolean) {
  // Imported GPX waypoints can number in the thousands. Keep their full list in the sheet.
  const loop = !directed && points.length > 1 && same(points[0].at, points.at(-1)!.at);
  const count = loop ? points.length - 1 : points.length;
  if (loop && selected === count) selected = 0;
  const features = Array.from({ length: count }, (_,i) => {
    const p = points[i];
    return point(p.at, { index: i, directed: directed && !p.control, control: !!p.control,
      label: directed ? p.name : String(i+1), selected: selected === i,
      walk, number: numbered && count <= 512 });
  });
  data(map, NODES, features, () => {
    const before = belowPosition(map);
    map.addLayer({ id: 'trip-halo', type: 'circle', source: NODES, filter: ['get', 'selected'],
      paint: { 'circle-color': ink, 'circle-opacity': 0.25, 'circle-radius': 22 } }, before);
    map.addLayer({ id: NODES, type: 'circle', source: NODES, paint: {
      'circle-color': ['case', ['get', 'selected'], '#381252', ['get', 'walk'], walked, ink], 'circle-stroke-width': 2, 'circle-stroke-color': 'white',
      'circle-radius': ['case', ['get', 'number'], 11, 6],
    } }, before);
    map.addLayer({ id: 'trip-numbers', type: 'symbol', source: NODES, filter: ['get', 'number'],
      layout: { 'text-font': ['Noto Sans Medium'], 'text-field': ['get', 'label'], 'text-size': 11.5,
        'text-allow-overlap': true, 'text-ignore-placement': true }, paint: { 'text-color': '#ffffff' } }, before);
    map.addLayer({ id: 'trip-controls', type: 'symbol', source: NODES, filter: ['get', 'control'],
      layout: { 'text-font': ['Noto Sans Medium'], 'text-field': ['get', 'label'], 'text-size': 12,
        'text-variable-anchor': ['top', 'bottom', 'left', 'right'], 'text-radial-offset': 0.9 },
      paint: { 'text-color': ink, 'text-halo-width': 2, 'text-halo-color': '#fff' } }, before);
    map.addLayer({ id: 'trip-endpoints', type: 'symbol', source: NODES, filter: ['get', 'directed'],
      layout: { 'text-font': ['Noto Sans Medium'], 'text-field': ['get', 'label'], 'text-size': 14,
        'text-offset': ['case', ['==', ['get', 'index'], 0], ['literal', [0, -1.3]], ['literal', [0, 1.3]]],
        'text-allow-overlap': true },
      paint: { 'text-color': ['case', ['get', 'walk'], walked, ink], 'text-halo-width': 2, 'text-halo-color': '#fff' } }, before);
  });
}

function liveLine(map: MlMap, id: string, coordinates: LngLat[][]) {
  const features: GeoJSON.Feature<GeoJSON.MultiLineString>[] = coordinates.length ? [{
    type: 'Feature', properties: {}, geometry: { type: 'MultiLineString', coordinates },
  }] : [];
  data(map, id, features, () => {
    const before = belowPosition(map);
    for (const casing of [true, false]) map.addLayer({
      id: id + (casing ? '-case' : ''), type: 'line', source: id,
      layout: { 'line-join': 'round', 'line-cap': 'round' },
      paint: { 'line-color': casing ? '#fff' : walked, 'line-width': casing ? 7 : 4 },
    }, before);
  });
}

/** Install no sources for an empty library. Changes to the camera, route title or point
 * selection never send a potentially large line through the GeoJSON worker again. */
export function mountTrips(map: MlMap) {
  const empty: never[] = [];
  let pins: IndexRow[] | undefined, legs: Leg[] = empty, nodes: Waypoint[] = empty, picked: number | undefined;
  let outline: number[] | LngLat[] | undefined;
  let focused: { course: Course; reverse: boolean; legs: Leg[]; points: Waypoint[] } | undefined;
  let history: LngLat[][] = empty, tail: LngLat[] = empty;
  function syncWalk() {
    const { trace, active } = useWalk.getState();
    const visible = active || useApp.getState().stack.at(-1)?.page === 'record';
    const fixed = visible && trace ? trace.history : empty;
    const live = visible && trace ? trace.tail : empty;
    if (history !== fixed) liveLine(map, 'trip-history', history = fixed);
    if (tail !== live) {
      tail = live;
      liveLine(map, 'trip-live', tail.length > 1 ? [tail] : empty);
    }
  }
  function sync() {
    syncWalk();
    const pages = useApp.getState().stack;
    const keep = pages.slice(pages.findLastIndex((p) => p.page === 'plan') + 1).findLast((p) => p.page === 'keep');
    const area = keep?.bounds;
    const shape = keep?.rectangle ? undefined : keep?.outline;
    if (outline !== (shape ?? area)) {
      outline = shape ?? area;
      const [w,s,e,n] = area ?? [0,0,0,0];
      data(map,'trip-area',area ? [{ type: 'Feature', properties: {}, geometry: {
        type: 'Polygon', coordinates: [shape ? [...shape, shape[0]] : [[w,s],[e,s],[e,n],[w,n],[w,s]]],
      } }] : [], () => {
        map.addLayer({ id: 'trip-area-edge', type: 'line', source: 'trip-area', paint: { 'line-width': 5, 'line-color': '#ffffff' } });
        map.addLayer({ id: 'trip-area', type: 'line', source: 'trip-area', paint: {
          'line-width': 3, 'line-color': '#0f6b5a', 'line-dasharray': [4,2],
        } });
      });
    }
    const { rows, opened } = useLibrary.getState();
    const { preview, plan } = usePlan.getState();
    const page = keep?.sketch ? undefined : pages.findLast((p) => ['plan','saved','import','follow'].includes(p.page));
    const importing = page?.page === 'import' ? useTransfer.getState().shown : undefined;
    const trip = importing?.type === 'route' ? importing : page?.page === 'plan' ? preview : page?.page === 'saved' && page.id === opened?.id ? opened : undefined;
    const session = page?.page === 'follow' ? useFollow.getState().session : undefined;
    if (!session) focused = undefined;
    else if (focused?.course !== session.course || focused.reverse !== session.reverse) {
      const { course, reverse } = session;
      const start = course.points.at(reverse ? -1 : 0)!, finish = course.points.at(reverse ? 0 : -1)!;
      const points: NodePoint[] = same(start, finish) ? [{ at: start, name: 'Start & finish' }]
        : [{ at: start, name: 'Start' }, { at: finish, name: 'Finish' }];
      for (const p of course.controls) {
        if (p.metres > 0 && p.metres < course.length)
          points.push({ at: p.at, name: p.name, control: true });
      }
      focused = { course, reverse, legs: courseLine(course, reverse), points };
    }
    const next = focused?.legs ?? trip?.legs ?? empty;
    const points = importing?.type === 'place' ? [importing.point] : focused?.points ?? trip?.points ?? empty;
    const walk = focused ? next[0].runs[0]?.kind === 'recorded' : !!trip && 'walk' in trip && !!trip.walk;
    const index = page?.page === 'plan' ? plan?.selected?.index : undefined;
    if (pins !== rows) setPins(map, pins = rows);
    if (next !== legs) setLine(map, legs = next, !!focused,
      page?.page === 'plan' && preview?.loop?.area ? preview.loop.outline : undefined);
    if (points !== nodes || picked !== index) setNodes(map, nodes = points, picked = index, !!trip && !walk && (!('source' in trip) || !trip.source), walk, !!focused);
  }
  sync();
  const subscriptions = [
    useApp.subscribe((s, prev) => { if (s.stack !== prev.stack) sync(); }),
    useFollow.subscribe(({ session }, prev) => {
      if (session?.course !== prev.session?.course || session?.reverse !== prev.session?.reverse) sync();
    }),
    useWalk.subscribe(syncWalk), usePlan.subscribe(sync), useLibrary.subscribe(sync), useTransfer.subscribe(sync),
  ];
  return () => subscriptions.forEach((off) => off());
}
