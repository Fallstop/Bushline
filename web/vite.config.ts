import { defineConfig, loadEnv, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath } from 'node:url';

/** Gives index.html's boot script the renderer's hashed URL to preload (nothing in development, where there is no bundle). */
const topoWasm = (): Plugin => ({
  name: 'bushline-topo-wasm',
  transformIndexHtml: {
    order: 'post',
    handler(html, ctx) {
      const file = Object.keys(ctx.bundle ?? {}).find((f) => /topo_web_bg.*\.wasm$/.test(f));
      return html.replace('__TOPO_WASM__', file ? `/${file}` : '');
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
