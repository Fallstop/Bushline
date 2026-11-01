import { defineConfig } from 'vite';

// Relative base so the build works from any static path; the bundle lives in dist/bench.
export default defineConfig({
  base: './',
  publicDir: 'public',
  build: { outDir: 'dist', emptyOutDir: true, target: 'es2022', assetsDir: 'app' },
  server: { port: 8093, strictPort: true },
});
