# Neravoxa — UI

Frontend platform **Neravoxa** (React 19 + TypeScript + Vite, PrimeReact untuk shell platform,
Tailwind untuk modul ERP).

## Isi

- **Shell platform**: login (JWT, LDAP/AD opsional di backend), layout & sidebar (menu dari backend sesuai
  role), profil, pengaturan — Manajemen User, Role & Permission, Hak Akses, Pengaturan Umum (`src/pages`).
- **Modul ERP** (`src/erp`, rute `/dashboard/erp/*`, dimuat lazy): akuntansi, penjualan, pembelian,
  persediaan & produksi, kas & bank, aset & pemeliharaan (EAM), pengajuan pembayaran, laporan, persetujuan,
  notifikasi. Halaman publik tanpa login (formulir pertanyaan, scan QR aset) di `/erp/*`.
  Lisensi bagian ini: [`src/erp/NOTICE.md`](src/erp/NOTICE.md).

`/dashboard` langsung membuka Dashboard ERP.

## Menjalankan

```bash
npm install
npm run dev        # http://localhost:5180 — proxy /api & /uploads ke backend :8090 (DEV_BACKEND_URL, lihat vite.config.js)
npm run build      # output dist/ (CSS ERP dibangun otomatis lewat `npm run erp:css`)
```

`VITE_API_URL` kosong = pakai proxy Vite (dev) atau reverse proxy nginx (prod, lihat `nginx.conf`).

### Pratinjau ERP tanpa database & login (pengembangan lokal)

Untuk mencoba halaman ERP di browser tanpa PostgreSQL, kata sandi, maupun login platform:

```bash
# terminal 1 — backend pratinjau: PostgreSQL embedded + super-admin otomatis, hanya 127.0.0.1:8091
cd ../neravoxa-services && ./gradlew :erp:previewServer
# terminal 2 — UI pratinjau
npm run erp:preview   # http://127.0.0.1:5181/dashboard/erp
```

Data pratinjau sementara (hilang saat backend pratinjau dimatikan) dan hanya berisi skema + seed; isi
master data lewat UI atau API. Entri pratinjau (`src/erp/preview/main.tsx`) memuat gaya global yang sama
dengan aplikasi sungguhan, tetapi tanpa sidebar/topbar platform — pindah halaman lewat Ctrl+K. Tidak
ikut ke `npm run build`.

Pemilih **Sebagai** di bilah pratinjau mengganti pengguna/role (super admin, Admin ERP, Akuntan, Staff
Produksi, Viewer) untuk mencoba alur multi-pengguna — mis. pengaju vs penyetuju SPP — dan tampilan
per-role. Pengguna baru tercatat di ERP saat pertama kali dipilih, jadi pilih dulu sekali sebelum
menjadikannya pemegang jabatan.

## Pemeriksaan

```bash
npx tsc --noEmit -p tsconfig.json       # shell platform
npx tsc --noEmit -p tsconfig.erp.json   # modul ERP (strict)
```
