#!/usr/bin/env bash
# Dijalankan di VM (root) oleh 03-deploy.sh: tulis .env dari Secret Manager, pasang skema db_auth bila belum ada,
# tarik image versi baru, lalu jalankan ulang stack dan tunggu backend sehat.
set -euo pipefail
cd /opt/neravoxa
source ./deploy.env
secret() { gcloud secrets versions access latest --secret "$1" --project "$PROJECT_ID"; }

# Deploy pertama bisa berjalan sebelum startup script VM (vm-startup.sh) selesai memasang Docker (± 2–5 menit).
for _ in $(seq 1 60); do
  command -v docker >/dev/null 2>&1 && docker compose version >/dev/null 2>&1 && docker info >/dev/null 2>&1 && break
  echo "Menunggu Docker dipasang oleh startup script VM…"
  sleep 10
done
docker compose version >/dev/null 2>&1 || { echo "Docker belum terpasang. Cek log: sudo journalctl -u google-startup-scripts"; exit 1; }
# Izinkan Docker (root) menarik image dari Artifact Registry memakai service account VM (idempoten).
gcloud auth configure-docker "${REGISTRY%%/*}" --quiet >/dev/null 2>&1

umask 077
{
  echo "REGISTRY=$REGISTRY"
  echo "TAG=$TAG"
  echo "CLOUDSQL_INSTANCE=$CLOUDSQL_INSTANCE"
  echo "SITE_ADDRESS=$SITE_ADDRESS"
  echo "UI_ORIGIN=$UI_ORIGIN"
  echo "CORS_ORIGINS=$CORS_ORIGINS"
  echo "DB_USERNAME=$DB_USER"
  echo "DB_PASSWORD=$(secret neravoxa-db-password)"
  echo "JWT_SECRET=$(secret neravoxa-jwt-secret)"
} > .env
umask 022

docker compose pull
# Validasi Caddyfile baru di container sementara sebelum apa pun dibuat ulang: konfigurasi rusak berhenti di sini
# dan caddy yang sedang jalan tidak tersentuh.
docker compose run --rm --no-deps -T caddy caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
docker compose up -d cloudsql redis
bash ./init-auth-db.sh
docker compose up -d --remove-orphans
# Caddyfile di-bind-mount sebagai berkas: ekstrak tar membuat inode baru, sedangkan container caddy yang sedang
# jalan tetap melihat isi lama (compose tidak membuat ulang container hanya karena isi berkas berubah).
# Buat ulang caddy bila Caddyfile berbeda dari deploy sebelumnya; sertifikat tetap di volume caddy-data.
CADDY_SUM=$(sha256sum Caddyfile | cut -d' ' -f1)
if [ "$CADDY_SUM" != "$(cat .caddyfile.sha256 2>/dev/null || true)" ]; then
  echo "Caddyfile berubah: container caddy dibuat ulang"
  docker compose up -d --no-deps --force-recreate caddy
  echo "$CADDY_SUM" > .caddyfile.sha256
fi
docker image prune -f >/dev/null

echo "Menunggu backend sehat (maks. 5 menit)…"
for _ in $(seq 1 60); do
  if docker run --rm --network neravoxa_default curlimages/curl:8.11.1 -fs http://backend:8000/actuator/health 2>/dev/null | grep -q '"UP"'; then
    echo "Backend UP — versi $TAG berjalan di https://$SITE_ADDRESS"
    docker compose ps
    exit 0
  fi
  sleep 5
done
echo "Backend belum sehat setelah 5 menit. Log terakhir:"
docker compose logs --tail 80 backend
exit 1
