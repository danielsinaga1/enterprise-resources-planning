import process from 'node:process'
import { defineConfig, mergeConfig } from 'vite'
import base from './vite.config.js'

/**
 * Pratinjau modul ERP tanpa login platform — HANYA untuk pengembangan lokal.
 *
 * Dipasangkan dengan server pratinjau backend (`./gradlew :erp:previewServer`, PostgreSQL embedded,
 * 127.0.0.1:8091). Entri aplikasi diganti ke `src/erp/preview/main.tsx` yang memasang ErpApp langsung
 * di `/dashboard/erp`, sehingga halaman ERP bisa dibuka tanpa sesi platform.
 *
 *   npm run erp:preview   →  http://127.0.0.1:5181/dashboard/erp
 *
 * Tidak memengaruhi `vite build`: build produksi tetap memakai vite.config.js + src/main.tsx.
 */
const PREVIEW_BACKEND = process.env.ERP_PREVIEW_BACKEND_URL || 'http://127.0.0.1:8091'

export default defineConfig((env) => {
  const merged = mergeConfig(base(env), {
    plugins: [
      {
        name: 'erp-preview-entry',
        transformIndexHtml: (html) => html.replace('/src/main.tsx', '/src/erp/preview/main.tsx'),
      },
    ],
    server: { host: '127.0.0.1', port: 5181, strictPort: true },
  })
  merged.server.proxy = {
    '/api': { target: PREVIEW_BACKEND, changeOrigin: true },
    '/uploads': { target: PREVIEW_BACKEND, changeOrigin: true },
  }
  return merged
})
