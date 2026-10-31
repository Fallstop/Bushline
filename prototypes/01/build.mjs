// Inlines src/ into the self-contained presentation artifact index.html.
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = dirname(fileURLToPath(import.meta.url));
const read = (p) => readFileSync(join(root, 'src', p), 'utf8');
const CSS = ['css/base.css', 'css/panels.css', 'css/modes.css'];
const JS = ['js/util.js', 'js/terrain.js', 'js/data.js', 'js/map.js', 'js/profile.js', 'js/explore.js',
  'js/offline.js', 'js/download.js', 'js/follow.js', 'js/gnss.js', 'js/plot.js', 'js/app.js'];

const js = JS.map((f) => `// ---- ${f}\n${read(f)}`).join('\n');
if (/<\/script/i.test(js)) throw new Error('JS contains a closing script tag');
const html = read('shell.html')
  .replace('/*@CSS@*/', () => CSS.map((f) => `/* ---- ${f} */\n${read(f)}`).join('\n'))
  .replace('/*@JS@*/', () => js);
writeFileSync(join(root, 'index.html'), html);
console.log(`index.html: ${html.split('\n').length} lines, ${(html.length / 1024).toFixed(0)} KB`);
