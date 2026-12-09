#!/usr/bin/env bash
# Kirim konfigurasi ke VM dan jalankan versi image tertentu.
#   deploy/gcp/03-deploy.sh           → tag dari build terakhir (deploy/gcp/.last-tag)
#   deploy/gcp/03-deploy.sh <tag>     → tag tertentu (juga untuk rollback ke versi sebelumnya)
set -euo pipefail
# Git Bash di Windows: SDK hasil winget belum tentu ada di PATH terminal yang sudah terbuka.
command -v gcloud >/dev/null 2>&1 || PATH="$HOME/AppData/Local/Google/Cloud SDK/google-cloud-sdk/bin:$PATH"
HERE="$(cd "$(dirname "$0")" && pwd)"
# config.env bisa tersimpan CRLF oleh editor Windows: baca tanpa \r.
source <(tr -d '\r' < "$HERE/config.env")
: "${PROJECT_ID:?isi PROJECT_ID di config.env}"
g() { gcloud --project "$PROJECT_ID" --quiet "$@"; }
# gcloud di Windows mencetak CRLF: buang \r dari setiap nilai yang ditangkap.
gv() { g "$@" | tr -d '\r'; }

TAG=${1:-$(tr -d '\r' < "$HERE/.last-tag" 2>/dev/null || true)}
: "${TAG:?beri tag image, mis. deploy/gcp/03-deploy.sh 96508c3}"
IP=$(gv compute addresses describe neravoxa-ip --region "$REGION" --format 'value(address)')
SITE_ADDRESS=${SITE_ADDRESS:-${IP//./-}.sslip.io}
UI_ORIGIN=${UI_ORIGIN:-https://$SITE_ADDRESS}
CLOUDSQL_INSTANCE=$(gv sql instances describe "$SQL_INSTANCE" --format 'value(connectionName)')

STAGE=$(mktemp -d)
trap 'rm -rf "$STAGE"' EXIT
mkdir -p "$STAGE/neravoxa/sql"
cp "$HERE/docker-compose.yml" "$HERE/Caddyfile" "$HERE/remote-deploy.sh" "$HERE/init-auth-db.sh" "$STAGE/neravoxa/"
# Skrip SQL di working tree Windows bisa CRLF; kirim sebagai LF.
for f in "$HERE/../../sql/auth_service/"*.sql; do tr -d '\r' < "$f" > "$STAGE/neravoxa/sql/$(basename "$f")"; done
cat > "$STAGE/neravoxa/deploy.env" <<EOF
PROJECT_ID=$PROJECT_ID
REGISTRY=${REGION}-docker.pkg.dev/${PROJECT_ID}/${AR_REPO}
TAG=$TAG
CLOUDSQL_INSTANCE=$CLOUDSQL_INSTANCE
SITE_ADDRESS=$SITE_ADDRESS
UI_ORIGIN=$UI_ORIGIN
DB_USER=$SQL_DB_USER
EOF
tar -C "$STAGE" -czf "$STAGE/neravoxa-deploy.tgz" neravoxa

echo "Mengirim konfigurasi ke $VM_NAME (tag $TAG, situs https://$SITE_ADDRESS)"
SSH=(--zone "$ZONE" --tunnel-through-iap --strict-host-key-checking=no)
# Path lokal dikirim dalam format Windows bila dijalankan dari Git Bash; path tujuan relatif ke home pengguna.
LOCAL_TGZ="$STAGE/neravoxa-deploy.tgz"
command -v cygpath >/dev/null 2>&1 && LOCAL_TGZ=$(cygpath -w "$LOCAL_TGZ")
MSYS_NO_PATHCONV=1 g compute scp "${SSH[@]}" "$LOCAL_TGZ" "${VM_NAME}:neravoxa-deploy.tgz"
MSYS_NO_PATHCONV=1 g compute ssh "$VM_NAME" "${SSH[@]}" --command \
  "sudo mkdir -p /opt/neravoxa && sudo tar -xzf ~/neravoxa-deploy.tgz -C /opt && rm -f ~/neravoxa-deploy.tgz && sudo bash /opt/neravoxa/remote-deploy.sh"
