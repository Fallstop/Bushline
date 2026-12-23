// Copies the Android app's bundled map glyphs into public/, so both apps draw
// the same type from the same files.
import { cpSync, existsSync, readFileSync, writeFileSync } from 'node:fs';
const from = new URL('../../androidApp/src/main/assets/glyphs/', import.meta.url);
const to = new URL('../public/glyphs/', import.meta.url);
if (!existsSync(from)) throw new Error(`missing ${from.pathname}`);
cpSync(from, to, { recursive: true });

// Keep notices paired with the exact font and library versions in the build.
// pnpm links direct dependencies into node_modules regardless of store location.
const notices = [
  ['Noto Sans', 'public/glyphs/OFL.txt'],
  ['Roboto', 'node_modules/@fontsource-variable/roboto/LICENSE'],
  ['Roboto Condensed', 'node_modules/@fontsource-variable/roboto-condensed/LICENSE'],
  ['Roboto Mono', 'node_modules/@fontsource/roboto-mono/LICENSE'],
  ['MapLibre GL JS', 'node_modules/maplibre-gl/LICENSE.txt'],
  ['React, React DOM and Scheduler', 'node_modules/react/LICENSE'],
  ['Zustand', 'node_modules/zustand/LICENSE'],
  ['Vector Topo renderer', '../androidApp/src/main/assets/notices/topo-renderer.txt'],
];
const text = notices.map(([name, file]) =>
  name + '\n\n' + readFileSync(new URL('../' + file, import.meta.url), 'utf8').trim());
writeFileSync(new URL('../public/licences/bundled.txt', import.meta.url), text.join('\n\n─────\n\n') + '\n');
