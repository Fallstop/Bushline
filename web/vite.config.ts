import { readFileSync } from 'node:fs';
import { defineConfig, loadEnv, transformWithOxc, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath } from 'node:url';

/**
 * Gives index.html's boot script the hashed URLs of the renderer and of its tile workers (nothing in
 * development, where there is no bundle), and src/map/topoCrew.ts, which starts them.
 */
const topoWasm = (): Plugin => ({
  name: 'bushline-topo-wasm',
  transformIndexHtml: {
    order: 'post',
    async handler(html, ctx) {
      const url = (name: RegExp) => Object.keys(ctx.bundle ?? {}).filter((f) => name.test(f)).map((f) => `/${f}`)[0] ?? '';
      const source = new URL('./src/map/topoCrew.ts', import.meta.url);
      const { code } = await transformWithOxc(readFileSync(source, 'utf8'), fileURLToPath(source));
      return html.replace('__TOPO_WASM__', url(/topo_web_bg.*\.wasm$/)).replace('__TOPO_WORKER__', url(/topo\.worker.*\.js$/))
        .replace('/*__TOPO_CREW__*/', () => code.replace(/^export /gm, '').replace(/^\/\/#.*$/gm, ''));
    },
  },
});

// In development the tile API and packs are proxied to the server named by
// BUSHLINE_API_ORIGIN in the repository's ignored .env, as the deployed
// Worker does in production, so the app only ever talks to its own origin.
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, fileURLToPath(new URL('..', import.meta.url)), 'BUSHLINE_');
  const target = env.BUSHLINE_API_ORIGIN;
  const proxy = target ? { '/v1': { target, changeOrigin: true }, '/topo': { target, changeOrigin: true } } : undefined;
  return {
    plugins: [react(), topoWasm()],
    server: { port: 8090, proxy, fs: { allow: ['..'] } },
    preview: { proxy },
    worker: { format: 'es' },
    build: {
      target: 'es2022',
      sourcemap: env.BUSHLINE_SOURCEMAPS === '1',
      // Libraries in chunks of their own, so a release that changes only the app leaves them cached.
      rolldownOptions: {
        // The app, and the site's plain pages, which Cloudflare serves without the .html.
        input: ['index.html', 'download.html', 'privacy.html'],
        output: {
          codeSplitting: {
            groups: [
              { name: 'maplibre', test: /node_modules[\\/]maplibre-gl[\\/]/ },
              { name: 'react', test: /node_modules[\\/](react|react-dom|scheduler|zustand)[\\/]/ },
            ],
          },
        },
      },
    },
  };
});
