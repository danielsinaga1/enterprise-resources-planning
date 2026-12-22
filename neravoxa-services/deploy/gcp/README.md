# Deploy Neravoxa ke Google Cloud

Backend Spring Boot (`neravoxa-service`, berisi modul ERP), gateway, dan aplikasi web (`neravoxa-ui`) berjalan
di **satu VM Compute Engine** dengan Docker Compose. Database memakai **Cloud SQL PostgreSQL** (`db_auth` dan
`db_erp`).

```
internet ──443──▶ Caddy (HTTPS otomatis)
                    ├─ /api/*, /uploads/* ──▶ gateway :8080 ──▶ backend :8000 ──▶ Cloud SQL Auth Proxy ──▶ Cloud SQL
                    │                             │                  │
                    │                             └────── Redis ─────┘   berkas: volume Docker di disk VM
                    └─ selebihnya ──────────▶ ui (nginx, SPA React)
```

| Komponen | Tempat | Catatan |
|---|---|---|
| backend, gateway, ui | VM `neravoxa-vm` (Debian 12, Docker) | image dari Artifact Registry, ketiganya bertag sama (hash commit) |
| PostgreSQL | Cloud SQL `neravoxa-pg` (PG 16) | backup harian 01.00 WIB + PITR 7 hari, deletion protection |
| Redis | container di VM | refresh token & blacklist JWT, rate limiter gateway |
| Berkas (`uploads/`, lampiran ERP) | volume Docker di disk VM | snapshot disk harian 02.00 WIB, disimpan 14 hari |
| Rahasia | Secret Manager | `neravoxa-db-password`, `neravoxa-jwt-secret`, `neravoxa-admin-initial-password` |

Pengaturan khusus di server ini:

- Login memakai password lokal (`LDAP_ENABLED=false`), karena AD kantor tidak terjangkau dari GCP.
- `ERP_AUTO_INIT=true`: skrip `sql/erp_service/NN_*.sql` yang idempoten dijalankan setiap boot. Jadi
  migrasi skema ERP ikut terpasang di setiap rilis.
- Tracing OpenTelemetry dimatikan, karena belum ada collector.
- Log tidak dikirim ke Loki (`LOKI_ENABLED=false`). Baca log dengan `docker compose logs` (lihat Operasi harian).
- UI dan API berada di alamat yang sama. UI di-build dengan `VITE_API_URL` kosong, jadi memanggil `/api/...`
  di host yang sama, tanpa CORS. Image UI tidak terikat ke domain tertentu.
- UI juga di-deploy ke Vercel (project `neravoxa`, https://neravoxa.vercel.app). `neravoxa-ui/vercel.json`
  meneruskan `/api` dan `/uploads` ke server ini. Header `Origin` ikut diteruskan, jadi alamat Vercel harus
  diisi di `UI_ORIGIN`. Bila alamat server berubah, ubah juga `vercel.json`.

## Prasyarat

1. Google Cloud SDK (`gcloud`) terpasang, lalu login sendiri dengan `gcloud auth login`.
2. Project GCP dengan billing aktif. Akun Anda butuh peran Owner, atau setara untuk Compute, Cloud SQL, IAM,
   Secret Manager, Cloud Build, dan Artifact Registry.
3. Salin `config.env.example` menjadi `config.env`, lalu isi `PROJECT_ID`. Isi `SITE_ADDRESS` bila sudah ada
   domain. Bila kosong, dipakai `<ip>.sslip.io`. `UI_ORIGIN` hanya perlu diisi bila UI dilayani dari alamat lain.

Semua perintah dijalankan dari folder `neravoxa-services` (Git Bash di Windows).

## Pemasangan pertama

```bash
deploy/gcp/01-provision.sh   # infrastruktur (± 15 menit; aman diulang)
deploy/gcp/02-build.sh       # build image backend, gateway & UI di Cloud Build (± 15 menit)
deploy/gcp/03-deploy.sh      # kirim ke VM, pasang db_auth, jalankan stack
```

Pada deploy pertama, `init-auth-db.sh` memasang skema `db_auth`. Password admin bawaan dari repo langsung
diganti dengan nilai acak. Ambil nilainya sendiri, lalu login dengan NPK `admin` dan segera ganti passwordnya
di halaman Profil:

```bash
gcloud secrets versions access latest --secret neravoxa-admin-initial-password --project <PROJECT_ID>
```

Bila domain sudah ada, arahkan DNS A record ke IP statis yang dicetak `01-provision.sh` sebelum menjalankan
`03-deploy.sh`. Caddy mengambil sertifikat Let's Encrypt saat pertama kali menyala.

## Rilis berikutnya dan rollback

```bash
deploy/gcp/02-build.sh && deploy/gcp/03-deploy.sh   # versi = commit HEAD
deploy/gcp/03-deploy.sh <tag-lama>                  # rollback image
```

Rollback image tidak membatalkan perubahan skema database. Skrip ERP hanya menambah (idempoten), jadi versi
lama tetap bisa berjalan di skema yang lebih baru. Untuk memulihkan data, gunakan PITR Cloud SQL.

UI di Vercel dirilis terpisah, dari folder `neravoxa-ui`: `vercel deploy --prod`. Bila API berubah, rilis keduanya.

Tag dari sebelum UI ikut di-deploy (mis. `ea47b74`) tidak punya image `neravoxa-ui`, jadi tidak bisa dipakai
untuk rollback.

## Operasi harian

```bash
gcloud compute ssh neravoxa-vm --zone asia-southeast2-a --tunnel-through-iap
sudo docker compose -f /opt/neravoxa/docker-compose.yml ps
sudo docker compose -f /opt/neravoxa/docker-compose.yml logs -f --tail 200 backend
```

Endpoint `/actuator/*` gateway tidak dibuka ke internet oleh Caddy.

Firewall hanya membuka 80/443 (`neravoxa-allow-web`) dan SSH dari rentang IAP (`neravoxa-allow-iap-ssh`).
Project baru membawa aturan bawaan `default-allow-ssh` dan `default-allow-rdp` yang terbuka ke seluruh internet.
Di project `neravoxa-prod-4eaf3a` keduanya sudah dihapus. Bila memasang di project lain, hapus juga:

```bash
gcloud compute firewall-rules delete default-allow-ssh default-allow-rdp --project <PROJECT_ID>
```
