import fs from 'node:fs';
import path from 'node:path';
import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';

function enforceProductionEnvPlugin() {
  return {
    name: 'enforce-production-env',
    config(config, { command, mode }) {
      if (command === 'build' && mode === 'production') {
        const loaded = loadEnv(mode, process.cwd(), '');
        const apiUrl = (process.env.VITE_API_URL || loaded.VITE_API_URL || '').trim();
        const wsUrl = (process.env.VITE_WS_URL || loaded.VITE_WS_URL || '').trim();
        const configPath = path.resolve(process.cwd(), 'public', 'config.json');
        let hasValidRuntimeConfig = false;
        if (fs.existsSync(configPath)) {
          try {
            const parsed = JSON.parse(fs.readFileSync(configPath, 'utf-8'));
            hasValidRuntimeConfig = Boolean(
              typeof parsed?.apiUrl === 'string' && parsed.apiUrl.trim() &&
              typeof parsed?.wsUrl === 'string' && parsed.wsUrl.trim()
            );
          } catch {
            hasValidRuntimeConfig = false;
          }
        }
        if ((!apiUrl || !wsUrl) && !hasValidRuntimeConfig) {
          throw new Error(
            'Production build aborted: configure VITE_API_URL and VITE_WS_URL or supply public/config.json (no silent localhost fallback).'
          );
        }
      }
    },
  };
}

// https://vitejs.dev/config/
export default defineConfig({
  plugins: [react(), tailwindcss(), enforceProductionEnvPlugin()],
  build: {
    chunkSizeWarningLimit: 500,
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (id.includes('node_modules')) {
            if (id.includes('leaflet') || id.includes('react-leaflet')) {
              return 'vendor-leaflet';
            }
            if (id.includes('i18next') || id.includes('react-i18next')) {
              return 'vendor-i18n';
            }
            if (id.includes('lucide-react')) {
              return 'vendor-icons';
            }
            if (id.includes('react-dom') || id.includes('/react/') || id.includes('\\react\\')) {
              return 'vendor-react';
            }
          }
          return undefined;
        },
      },
    },
  },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: './src/test/setup.jsx',
  },
});
