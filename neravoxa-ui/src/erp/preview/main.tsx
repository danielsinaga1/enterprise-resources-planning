/**
 * Entri PRATINJAU modul ERP — hanya untuk pengembangan lokal (`npm run erp:preview`).
 *
 * Memasang ErpApp langsung di `/dashboard/erp` tanpa login, sidebar, maupun topbar platform, dan
 * dipasangkan dengan server pratinjau backend (`./gradlew :erp:previewServer`) yang memakai PostgreSQL
 * embedded dan menjalankan setiap permintaan sebagai super-admin. Lihat vite.erp-preview.config.js.
 *
 * Pemilih "Sebagai" di bilah atas mengganti pengguna/role pratinjau (cookie `erp_preview_as`, dibaca
 * ErpPreviewServer) untuk mencoba alur multi-pengguna — mis. pengaju vs penyetuju SPP — dan tampilan
 * per-role. Pengguna baru tercatat di ERP saat pertama kali dipakai.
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

const AS_COOKIE = 'erp_preview_as';
/** Pengguna pratinjau siap pakai: `email|ROLE,ROLE` (format yang dibaca ErpPreviewServer). */
const PREVIEW_USERS = [
  { label: 'Super admin', value: '' },
  { label: 'Admin ERP (kepala.bagian)', value: 'kepala.bagian@test.local|ERP_ADMIN' },
  { label: 'Admin ERP (manajer)', value: 'manajer@test.local|ERP_ADMIN' },
  { label: 'Akuntan / Keuangan', value: 'akuntan@test.local|ERP_ACCOUNTANT' },
  { label: 'Staff Produksi', value: 'produksi@test.local|ERP_PRODUCTION' },
  { label: 'Viewer (hanya lihat)', value: 'viewer@test.local|ERP_VIEWER' },
] as const;

function currentPreviewUser(): string {
  const hit = document.cookie.split('; ').find((c) => c.startsWith(`${AS_COOKIE}=`));
  return hit ? decodeURIComponent(hit.slice(AS_COOKIE.length + 1)) : '';
}

function switchPreviewUser(value: string) {
  document.cookie = value
    ? `${AS_COOKIE}=${encodeURIComponent(value)}; path=/; SameSite=Lax`
    : `${AS_COOKIE}=; path=/; max-age=0; SameSite=Lax`;
  localStorage.removeItem('erp_user');
  window.location.reload();
}

function PreviewFrame() {
  return (
    <div style={{ minHeight: '100vh' }}>
      <div
        style={{
          display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: '4px 12px', padding: '6px 16px', fontSize: 13,
          background: '#fef3c7', color: '#78350f', borderBottom: '1px solid #fcd34d',
        }}
      >
        <strong>Pratinjau ERP</strong>
        <span style={{ flex: '1 1 16rem', minWidth: 0 }}>Tanpa login · database sementara (hilang saat server pratinjau dimatikan) · Ctrl+K untuk berpindah halaman</span>
        <label style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
          Sebagai
          <select
            aria-label="Pengguna pratinjau"
            value={currentPreviewUser()}
            onChange={(e) => switchPreviewUser(e.target.value)}
            style={{ padding: '2px 6px', border: '1px solid #fcd34d', borderRadius: 6, background: '#fffbeb', color: 'inherit' }}
          >
            {PREVIEW_USERS.map((u) => <option key={u.label} value={u.value}>{u.label}</option>)}
          </select>
        </label>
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
