// Simulated content for the concept. Figures are illustrative; check DOC before relying on any of it.
const HIKES = [
  { id: 'kepler', name: 'Kepler Track', region: 'Fiordland', kind: 'Great Walk', km: 60.1, days: '3–4 days',
    season: 'Great Walk season late Oct – Apr', mapped: true,
    blurb: 'A loop from Lake Te Anau up through beech forest, across the open tops above the bushline, then down the Iris Burn to Lake Manapouri.' },
  { id: 'routeburn', name: 'Routeburn Track', region: 'Fiordland · Mt Aspiring', kind: 'Great Walk', km: 33, days: '2–4 days', mapped: false },
  { id: 'milford', name: 'Milford Track', region: 'Fiordland', kind: 'Great Walk', km: 53.5, days: '4 days', mapped: false },
  { id: 'tongariro', name: 'Tongariro Northern Circuit', region: 'Central Plateau', kind: 'Great Walk', km: 50, days: '3–4 days', mapped: false },
  { id: 'abeltasman', name: 'Abel Tasman Coast Track', region: 'Nelson Tasman', kind: 'Great Walk', km: 60, days: '3–5 days', mapped: false },
  { id: 'heaphy', name: 'Heaphy Track', region: 'Kahurangi', kind: 'Great Walk', km: 78.4, days: '4–6 days', mapped: false },
];

const DAYS = [
  { from: 'gates', to: 'luxmore', label: 'Day 1' },
  { from: 'luxmore', to: 'iris', label: 'Day 2' },
  { from: 'iris', to: 'moturau', label: 'Day 3' },
  { from: 'moturau', to: 'gates2', label: 'Day 4' },
];

const HUTS = {
  luxmore: { kind: 'Great Walk hut', bunks: 54, heating: 'Wood burner', cooking: 'Gas rings in season', water: 'Tap, treat before drinking',
    booking: 'Book in season', note: 'Short walk to the Luxmore caves. Beyond the hut the ridge is open, exposed to wind, and avalanche-prone in winter.' },
  iris: { kind: 'Great Walk hut', bunks: 50, heating: 'Wood burner', cooking: 'Gas rings in season', water: 'Tap, treat before drinking',
    booking: 'Book in season', note: 'Side trip to Iris Burn Falls, about 20 minutes return through the forest.' },
  moturau: { kind: 'Great Walk hut', bunks: 40, heating: 'Wood burner', cooking: 'Gas rings in season', water: 'Tap, treat before drinking',
    booking: 'Book in season', note: 'Sits beside Lake Manapouri. Expect sandflies on the beach at dusk.' },
  forestburn: { kind: 'Day shelter', bunks: 0, heating: 'None', cooking: 'None', water: 'Rain tank, treat', booking: 'No booking',
    note: 'Emergency and lunch stop on the open tops. No overnight stays.' },
  hanging: { kind: 'Day shelter', bunks: 0, heating: 'None', cooking: 'None', water: 'Rain tank, treat', booking: 'No booking',
    note: 'Last shelter before the long zig-zag descent into the Iris Burn.' },
  brod: { kind: 'Campsite', bunks: 0, heating: 'None', cooking: 'Bring your own', water: 'Stream, treat', booking: 'Book in season',
    note: 'Lakeside campsite and the last flat ground before the climb.' },
};

const LAYERS = [
  { id: 'osm', name: 'OpenStreetMap', short: 'OSM', desc: 'Vector tracks, huts and water' },
  { id: 'topo', name: 'Topo50 style', short: 'Topo50', desc: 'Contours, forest tint, 1 km grid' },
  { id: 'imagery', name: 'Imagery', short: 'Imagery', desc: 'Illustrative aerial texture' },
  { id: 'terrain3d', name: '3D terrain', short: '3D', desc: 'Tilted relief, shaded' },
];

// MB per km² by layer detail. Invented rates for the estimate UI, not measured tile sizes.
const DL_LAYERS = [
  { id: 'osm', name: 'Vector map', note: 'OpenStreetMap', details: [['Trails', 0.012], ['Full detail', 0.03]], on: true, pick: 1 },
  { id: 'topo', name: 'Topo50 raster', note: '1:50k sheets', details: [['Standard', 0.16], ['Hi-dpi', 0.42]], on: true, pick: 0 },
  { id: 'imagery', name: 'Imagery', note: 'Aerial', details: [['Low', 0.18], ['Medium', 0.95], ['High', 4.2]], on: true, pick: 0 },
  { id: 'dem', name: 'Terrain', note: 'For 3D and profiles', details: [['30 m', 0.004], ['8 m', 0.045]], on: true, pick: 1 },
];

const PACKS = [
  { id: 'p1', name: 'Fiordland overview', layers: 'Vector · trails', mb: 74, date: '12 Oct', state: 'ok' },
  { id: 'p2', name: 'Tongariro sheets', layers: 'Topo50 · Terrain 8 m', mb: 212, date: '3 Sep', state: 'update' },
];

const DEVICE = { totalGb: 128, otherGb: 96.4 };

const CONSTELLATIONS = {
  G: { name: 'GPS', color: '#2D5B3D', shape: 'circle' },
  E: { name: 'Galileo', color: '#3D6E8C', shape: 'square' },
  R: { name: 'GLONASS', color: '#9A5B2E', shape: 'triangle' },
  C: { name: 'BeiDou', color: '#6B5A8E', shape: 'diamond' },
  J: { name: 'QZSS', color: '#8A7A2A', shape: 'circle' },
};

function makeSatellites() {
  const plan = { G: 10, E: 8, R: 6, C: 7, J: 2 };
  const out = [];
  let seed = 7;
  const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
  for (const [c, n] of Object.entries(plan)) {
    for (let i = 0; i < n; i++) {
      const el = 5 + rnd() * 80;
      const cn0 = Math.round(18 + (el / 85) * 22 + rnd() * 9);
      out.push({ id: c + String(2 + Math.floor(rnd() * 30)).padStart(2, '0'), c, az: rnd() * 360, el, cn0,
        used: cn0 > 27 && el > 12, dual: c !== 'R' && rnd() > 0.45 });
    }
  }
  return out;
}
