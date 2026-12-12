// Stroke icons from the Android app (theme/Icons.kt): 24 px box, 1.8 stroke, round caps.

const circle = (cx: number, cy: number, r: number) => `M${cx - r} ${cy}a${r} ${r} 0 1 0 ${2 * r} 0a${r} ${r} 0 1 0 ${-2 * r} 0`;

const PATHS = {
  record: [circle(12, 12, 9), circle(12, 12, 4)],
  pause: ['M8 5v14M16 5v14'],
  play: ['M6 4v16l13-8Z'],
  layers: ['M12 3 2.5 8 12 13l9.5-5L12 3Z', 'M2.5 12.5 12 17.5l9.5-5', 'M2.5 16.5 12 21.5l9.5-5'],
  north: ['M12 2.5 17 20l-5-3.2L7 20 12 2.5Z'],
  route: [circle(6, 18, 2.5), circle(18, 6, 2.5), 'M8.5 18H15a3.5 3.5 0 0 0 0-7H9a3.5 3.5 0 0 1 0-7h6.5'],
  back: ['M15 5l-7 7 7 7'],
  close: ['M6 6l12 12M18 6 6 18'],
  chevron: ['M6 15l6-6 6 6'],
  hut: ['M3 11 12 4l9 7v9H3v-9Z', 'M10 20v-5h4v5'],
  tent: ['M2.5 20 12 4l9.5 16h-19Z', 'M9.5 20 12 15l2.5 5'],
  frame: ['M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5', circle(12, 12, 2)],
  info: [circle(12, 12, 9), 'M12 11v6M12 7.5v.5'],
  locate: [circle(12, 12, 6.5), circle(12, 12, 1.6), 'M12 2v3.5M12 18.5V22M2 12h3.5M18.5 12H22'],
  search: [circle(10.5, 10.5, 6.5), 'M15.5 15.5 20 20'],
  pin: ['M12 21s-6.5-6.2-6.5-11a6.5 6.5 0 0 1 13 0c0 4.8-6.5 11-6.5 11Z', circle(12, 10, 2.3)],
  next: ['M9 5l7 7-7 7'],
  share: ['M12 3v12', 'M7.5 7.5 12 3l4.5 4.5', 'M5 12v6.5A2.5 2.5 0 0 0 7.5 21h9a2.5 2.5 0 0 0 2.5-2.5V12'],
  copy: ['M8.5 8.5h11v11h-11z', 'M15.5 8.5v-4h-11v11h4'],
  map: ['M9 4 3 6.5v13.5L9 17.5l6 2.5 6-2.5V4L15 6.5 9 4Z', 'M9 4v13.5', 'M15 6.5V20'],
  library: ['M4 4v16M9 4v16M14 5l5.5 14.5M14 8l3-1M17 17l3-1'],
  ruler: ['M3 15 15 3l6 6L9 21Z','M6 12l3 3M9 9l2 2M12 6l3 3'],
  undo: ['M8 4 3 9l5 5', 'M3 9h11a6 6 0 0 1 0 12H9'],
  redo: ['M16 4l5 5-5 5', 'M21 9H10a6 6 0 0 0 0 12h5'],
  edit: ['M4 16 16 4a2.8 2.8 0 0 1 4 4L8 20l-5 1Z', 'M13.5 6.5l4 4'],
  download: ['M12 3v12M7 10l5 5 5-5', 'M4 15v5h16v-5'],
  plus: ['M12 5v14M5 12h14'],
  minus: ['M5 12h14'],
  notices: ['M6.5 3h8l3.5 3.5V21h-11.5V3Z', 'M14.5 3v3.5H18', 'M9.5 11h5M9.5 14.5h5M9.5 18h3'],
  check: ['M5 12.5l4.5 4.5L19 7.5'],
  alert: ['M12 3.5 2.5 20h19L12 3.5Z', 'M12 10v4.5M12 17.5v.5'],
  walk: ['M12 21V3', 'M12 5h6.5l2 2.5-2 2.5H12', 'M12 12H5.5l-2 2.5 2 2.5H12'],
  external: ['M14 4h6v6', 'M20 4 11 13', 'M18 14v4.5a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 4 18.5v-11A1.5 1.5 0 0 1 5.5 6H10'],
  noSignal: ['M5 20v-3', 'M10 20v-6', 'M15 20v-6', 'M20 20V7', 'M3.5 3.5l17 17'],
} as const;

export type IconName = keyof typeof PATHS;

export function Icon({ name, size = 22, className, style }: { name: IconName; size?: number; className?: string; style?: React.CSSProperties }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={1.8} strokeLinecap="round" strokeLinejoin="round" aria-hidden className={className} style={style}>
      {PATHS[name].map((d) => (
        <path key={d} d={d} />
      ))}
    </svg>
  );
}
