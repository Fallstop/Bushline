// Simulated content for the Alidade concept. Geography is illustrative, not survey data.
window.BL = window.BL || {};
BL.data = (() => {
  // Track control points in world units (map is 1000 × 1300).
  const TAC = [
    [70, 760], [110, 752], [160, 748], [215, 742], [270, 735], [320, 722], [355, 705],
    [385, 690], [410, 668], [428, 645], [450, 628], [485, 615], [530, 605], [565, 598],
    [600, 582], [628, 562], [648, 542], [662, 526], [690, 520], [712, 522], [728, 512],
    [728, 488], [722, 458], [722, 430], [728, 400], [738, 368], [748, 336], [760, 300],
    [772, 266], [786, 232], [800, 200], [812, 170], [826, 140], [838, 110], [852, 82], [866, 55],
  ];
  const emeraldIdx = TAC.findIndex(([x, y]) => x === 712 && y === 522);
  const TNC = [[118, 800], [134, 776], ...TAC.slice(2, emeraldIdx + 1),
    [742, 548], [770, 574], [800, 600], [830, 624], [858, 648], [882, 668], [905, 690]];

  const POIS = [
    { id: 'rdend', name: 'Mangatepōpō Road End', type: 'park', x: 70, y: 760 },
    { id: 'mhut', name: 'Mangatepōpō Hut', type: 'hut', x: 118, y: 800 },
    { id: 'soda', name: 'Soda Springs', type: 'spring', x: 385, y: 690 },
    { id: 'stair', name: "Devil's Staircase", type: 'feature', x: 428, y: 645 },
    { id: 'scrater', name: 'South Crater', type: 'feature', x: 515, y: 608 },
    { id: 'red', name: 'Red Crater', type: 'peak', x: 675, y: 552, height: 1886 },
    { id: 'emerald', name: 'Emerald Lakes', type: 'lake', x: 736, y: 534 },
    { id: 'central', name: 'Central Crater', type: 'feature', x: 722, y: 440 },
    { id: 'blue', name: 'Blue Lake', type: 'lake', x: 766, y: 352 },
    { id: 'ket', name: 'Ketetahi Shelter', type: 'shelter', x: 800, y: 200 },
    { id: 'ketend', name: 'Ketetahi Road End', type: 'park', x: 866, y: 55 },
    { id: 'ohut', name: 'Oturere Hut', type: 'hut', x: 905, y: 690 },
    { id: 'ngau', name: 'Ngauruhoe', type: 'peak', x: 480, y: 840, height: 2291 },
    { id: 'tong', name: 'Tongariro', type: 'peak', x: 585, y: 470, height: 1978 },
  ];

  const AREA_LABELS = [
    { text: 'TONGARIRO NATIONAL PARK', x: 300, y: 1020, size: 13, spaced: true },
    { text: 'Rangipo Desert', x: 880, y: 960, size: 12, italic: true },
    { text: 'Lake Rotoaira', x: 105, y: 52, size: 12, italic: true, water: true },
    { text: 'Mangatepōpō Valley', x: 210, y: 705, size: 11, italic: true },
    { text: 'Oturere Valley', x: 905, y: 610, size: 11, italic: true },
  ];

  const LAKES = [
    { name: 'Emerald Lakes', emerald: true, d: 'M724 528c3-6 13-6 16-1 2 5-3 9-9 10-6 0-9-4-7-9zM741 517c2-4 9-5 11-1 2 4-2 8-6 8-4 0-7-3-5-7zM719 543c2-3 7-3 8 0 1 3-2 5-5 5-3 0-4-2-3-5z' },
    { name: 'Blue Lake', d: 'M748 349c4-10 22-14 34-8 8 5 6 14-3 18-11 5-27 3-31-3-1-2-1-5 0-7z' },
    { name: 'Lake Rotoaira', d: 'M0 0H262c-6 18-14 34-30 50-22 22-52 38-86 50-38 13-80 18-112 12-14-3-26-8-34-14z' },
  ];

  const HIKES = [
    {
      id: 'tac', name: 'Tongariro Alpine Crossing', short: 'Alpine Crossing', kind: 'Day walk', pts: TAC,
      blurb: 'One-way crossing between two volcanic craters, past the Emerald Lakes. Exposed alpine terrain; weather turns fast.',
      section: ['soda', 'red'],
    },
    {
      id: 'tnc', name: 'Mangatepōpō Hut to Oturere Hut', short: 'Northern Circuit', kind: 'Great Walk section', pts: TNC,
      blurb: 'Day two of the Tongariro Northern Circuit, over the Red Crater ridge and down the Oturere Valley lava fields.',
      section: ['mhut', 'emerald'],
    },
  ];

  const HUTS = {
    mhut: {
      kind: 'Great Walk hut', bunks: 20,
      facilities: ['Mattresses', 'Water supply · treat first', 'Toilets', 'Gas cooking in season'],
      note: 'Bookings required in the Great Walks season.',
    },
    ohut: {
      kind: 'Great Walk hut', bunks: 26,
      facilities: ['Mattresses', 'Water supply · treat first', 'Toilets', 'Gas cooking in season'],
      note: 'Bookings required in the Great Walks season. Waterfall a short walk away.',
    },
  };

  // Layer colours validated for CVD separation (dataviz validator, light surface).
  const LAYERS = [
    { id: 'osm', name: 'OSM vector', detail: 'Roads, tracks, POIs · vector', color: '#245E94', kbTile: 24, maxZ: 14 },
    { id: 'topo', name: 'Topo50 style', detail: 'Contours & bush cover · raster', color: '#D4892F', kbTile: 42, maxZ: 17 },
    { id: 'img', name: 'Imagery', detail: 'Aerial colour · raster', color: '#7A4FA5', kbTile: 34, maxZ: 17 },
    { id: 'dem', name: 'Terrain', detail: 'Elevation for 3D & profiles', color: '#1FA08A', kbTile: 14, maxZ: 13 },
  ];

  const PACKS = [
    { id: 'p-tnc', name: 'Tongariro Northern Circuit', area: { kind: 'corridor', route: 'tnc', width: 2000 },
      layers: ['topo', 'dem'], maxZ: 16, date: '28 Oct', onMap: true },
    { id: 'p-wgtn', name: 'Wellington city & Te Ahumairangi', area: null, layers: ['osm'], maxZ: 14,
      date: '12 Oct', onMap: false, fixedMb: { osm: 38.4 }, areaKm2: 290 },
  ];

  const DEVICE = { totalGb: 128, otherGb: 104.6 };

  return { TAC, TNC, POIS, AREA_LABELS, LAKES, HIKES, HUTS, LAYERS, PACKS, DEVICE };
})();
