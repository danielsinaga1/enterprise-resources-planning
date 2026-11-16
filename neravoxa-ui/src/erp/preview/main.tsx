/**
 * Entri PRATINJAU modul ERP — hanya untuk pengembangan lokal (`npm run erp:preview`).
 *
 * Memasang ErpApp langsung di `/dashboard/erp` tanpa login, sidebar, maupun topbar platform, dan
 * dipasangkan dengan server pratinjau backend (`./gradlew :erp:previewServer`) yang memakai PostgreSQL
 * embedded dan menjalankan setiap permintaan sebagai super-admin. Lihat vite.erp-preview.config.js.
 *
 * Berkas ini tidak pernah masuk build produksi (entri produksi tetap src/main.tsx), dan tidak memberi
 * akses apa pun ke backend sungguhan: di sana setiap panggilan /api/erp tetap menuntut token.
 */
import { StrictMode, Suspense } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom';
import '../../i18n';
// Gaya global yang sama dengan src/main.tsx, supaya benturan CSS platform ↔ ERP ikut terlihat di pratinjau.
import 'primereact/resources/themes/lara-light-teal/theme.css';
import 'primereact/resources/primereact.min.css';
import 'primeicons/primeicons.css';
import 'primeflex/primeflex.css';
import '../../index.css';
import ErpApp from '../ErpApp';

// Profil ERP selalu diambil ulang dari server pratinjau, bukan dari sesi lain yang tertinggal.
localStorage.removeItem('erp_user');

function PreviewFrame() {
  return (
    <div style={{ minHeight: '100vh' }}>
      <div
        style={{
          display: 'flex', alignItems: 'center', gap: 12, padding: '6px 16px', fontSize: 13,
          background: '#fef3c7', color: '#78350f', borderBottom: '1px solid #fcd34d',
        }}
      >
        <strong>Pratinjau ERP</strong>
        <span style={{ flex: 1 }}>Tanpa login · database sementara (hilang saat server pratinjau dimatikan) · Ctrl+K untuk berpindah halaman</span>
        {/* Slot lonceng notifikasi ERP (di aplikasi sungguhan berada di topbar platform). */}
        <div id="nvx-topbar-actions" style={{ display: 'flex', alignItems: 'center' }} />
      </div>
      <div style={{ padding: 16 }}>
        <Suspense fallback={null}>
          <ErpApp />
        </Suspense>
      </div>
    </div>
  );
}

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter>
      <Routes>
        <Route path="/dashboard/erp/*" element={<PreviewFrame />} />
        <Route path="*" element={<Navigate to="/dashboard/erp" replace />} />
      </Routes>
    </BrowserRouter>
  </StrictMode>,
);
