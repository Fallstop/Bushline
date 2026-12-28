// Builds a project for the watch: node tools/build.mjs watchface|app [origin]
//
// The server's address comes from the last argument, BUSHLINE_WEB_DOMAIN or the
// repository's .env, and is never written to a file that is committed.
import { execFileSync, spawnSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { onePage } from './onepage.mjs';

const pebble = dirname(dirname(fileURLToPath(import.meta.url)));
const repo = dirname(pebble);
const [name, given] = process.argv.slice(2);
const project = join(pebble, name);

function fromEnvFile(key) {
  const file = join(repo, '.env');
  if (!existsSync(file)) return;
  return readFileSync(file, 'utf8').match(new RegExp(`^${key}=(.*)$`, 'm'))?.[1].trim().replace(/^["']|["']$/g, '');
}

const domain = process.env.BUSHLINE_WEB_DOMAIN ?? fromEnvFile('BUSHLINE_WEB_DOMAIN');
if (!given && !domain) throw Error('Say which server: pass an origin, or set BUSHLINE_WEB_DOMAIN');
const origin = new URL(given ?? `https://${domain}`).origin;

// esbuild comes with the website, which this shares its packages with.
const fromWeb = createRequire(join(repo, 'web/package.json'));
const { build } = createRequire(fromWeb.resolve('vite'))('esbuild');

// Fonts we draw ourselves, over the map, and those the system draws.
const symbols = ['--symbols', join(pebble, 'fonts/symbols.txt')];
const fonts = {
  watchface: [
    ['time.bin', 'RobotoCondensed-Bold', 80, '--letters', '0123456789:'],
    ['big.bin', 'RobotoCondensed-Bold', 104, '--letters', '0123456789:'],
    ['text.bin', 'RobotoCondensed-Bold', 18],
    ['plain.bin', 'RobotoCondensed-Regular', 14],
    ['strong.bin', 'RobotoCondensed-Bold', 13, ...symbols],
    ['stacked.bin', 'AlfaSlabOne-Regular', 118, '--gap', '7'],
    ['tall.bin', 'LeagueGothic-Regular', 147],
  ],
  app: [
    ['plain.bin', 'RobotoCondensed-Regular', 14],
    ['strong.bin', 'RobotoCondensed-Bold', 13, ...symbols],
    ['clock.bin', 'RobotoCondensed-Bold', 20, '--letters', '0123456789:NESW'],
    ['big.pbf', 'RobotoCondensed-Bold', 38, '--letters', '0123456789.,:% kmhinap½¼¾-°ABCDEFGHJKLMNPQRSTUVWXYZ'],
    ['head.pbf', 'RobotoCondensed-Bold', 24],
    ['bold.pbf', 'RobotoCondensed-Bold', 18],
    ['body.pbf', 'RobotoCondensed-Regular', 18],
    ['mono.pbf', 'RobotoMono-Regular', 13],
  ],
};
const resources = join(project, 'resources');
mkdirSync(resources, { recursive: true });
for (const [out, font, size, ...more] of fonts[name]) {
  const to = join(resources, out), from = join(pebble, `fonts/${font}.ttf`);
  const tool = join(pebble, 'tools', out.endsWith('.pbf') ? 'textfont.py' : ['stacked.bin', 'tall.bin'].includes(out) ? 'figures.py' : 'glyphs.py');
  // Remade only when what it is made of has changed.
  const made = existsSync(to) ? statSync(to).mtimeMs : 0;
  if (made > Math.max(...[from, tool, symbols[1], fileURLToPath(import.meta.url)].map((f) => statSync(f).mtimeMs))) continue;
  execFileSync('uv', ['run', '-q', tool, from, String(size), to, ...more], { stdio: 'inherit' });
}
copyFileSync(join(repo, 'toporender/crates/topo-watch/src/priors.bin'), join(resources, 'priors.bin'));

// The SDK's own bundler stops at ES2015 and does not know `import`.
await build({
  entryPoints: [join(project, 'phone/main.ts')],
  outfile: join(project, 'src/pkjs/index.js'),
  bundle: true,
  format: 'cjs',
  target: 'es2015',
  charset: 'utf8',
  define: { ORIGIN: JSON.stringify(origin) },
});

writeFileSync(join(project, 'config/page.html'), onePage(project));
writeFileSync(join(project, 'package.json'), readFileSync(join(project, 'pebble.json'), 'utf8').replace('$DOMAIN', new URL(origin).hostname));
process.exitCode = spawnSync('pebble', ['build'], { cwd: project, stdio: 'inherit' }).status ?? 1;

// The SDK always packs a source map: half of the file, and it names folders of this computer.
const withoutMap = `
import os, sys, zipfile
path = sys.argv[1]
with zipfile.ZipFile(path) as whole, zipfile.ZipFile(path + ".new", "w") as out:
    for item in whole.infolist():
        if not item.filename.endswith(".map"):
            out.writestr(item, whole.read(item))
os.replace(path + ".new", path)`;
if (!process.exitCode) execFileSync('uv', ['run', '-q', '--no-project', 'python', '-c', withoutMap, join(project, `build/${name}.pbw`)], { stdio: 'inherit' });
