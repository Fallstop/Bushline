import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath } from 'node:url';

// In development the tile API and packs are proxied to the server named by
// BUSHLINE_API_ORIGIN in the repository's ignored .env, as the deployed
// Worker does in production, so the app only ever talks to its own origin.
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, fileURLToPath(new URL('..', import.meta.url)), 'BUSHLINE_');
  const target = env.BUSHLINE_API_ORIGIN;
  const proxy = target ? { '/v1': { target, changeOrigin: true }, '/topo': { target, changeOrigin: true } } : undefined;
  return {
    plugins: [react()],
    server: { port: 8090, proxy, fs: { allow: ['..'] } },
    preview: { proxy },
    worker: { format: 'es' },
    build: {
      target: 'es2022',
      sourcemap: true,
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
