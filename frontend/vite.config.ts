import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    strictPort: true,
    // Same origin as far as the browser knows, so the API needs no CORS setup.
    proxy: {
      '/api': {
        target: process.env.API_URL ?? 'http://localhost:8085',
        rewrite: (path) => path.replace(/^\/api/, ''),
      },
    },
  },
  // three.js alone is about this big. It is loaded after the page is usable.
  build: { chunkSizeWarningLimit: 1000 },
});
