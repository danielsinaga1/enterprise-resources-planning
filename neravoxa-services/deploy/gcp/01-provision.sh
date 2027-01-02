#!/usr/bin/env bash
# Menyiapkan infrastruktur GCP Neravoxa (sekali; aman dijalankan ulang — sumber daya yang sudah ada dilewati).
#   API · Artifact Registry · rahasia (Secret Manager) · service account · Cloud SQL (db_auth, db_erp)
#   · IP statis + firewall · VM Debian 12 + Docker · jadwal snapshot harian disk VM.
# Rahasia dibuat acak langsung ke Secret Manager dan tidak pernah dicetak.
set -euo pipefail
# Git Bash di Windows: SDK hasil winget belum tentu ada di PATH terminal yang sudah terbuka.
command -v gcloud >/dev/null 2>&1 || PATH="$HOME/AppData/Local/Google/Cloud SDK/google-cloud-sdk/bin:$PATH"
cd "$(dirname "$0")"
# config.env bisa tersimpan CRLF oleh editor Windows: baca tanpa \r.
source <(tr -d '\r' < ./config.env)
: "${PROJECT_ID:?isi PROJECT_ID di config.env}" "${REGION:?}" "${ZONE:?}" "${VM_NAME:?}" "${SQL_INSTANCE:?}" "${AR_REPO:?}"
g() { gcloud --project "$PROJECT_ID" --quiet "$@"; }
# gcloud di Windows mencetak CRLF: buang \r dari setiap nilai yang ditangkap (IP, nama, rahasia).
gv() { g "$@" | tr -d '\r'; }
retry() { local n=0; until "$@"; do n=$((n + 1)); [ "$n" -ge 6 ] && return 1; sleep 10; done; }

VM_SA="neravoxa-vm@${PROJECT_ID}.iam.gserviceaccount.com"
BUILD_SA="neravoxa-build@${PROJECT_ID}.iam.gserviceaccount.com"
SECRETS=(neravoxa-db-password neravoxa-jwt-secret neravoxa-admin-initial-password)

echo "== 1/8 Mengaktifkan API"
g services enable compute.googleapis.com sqladmin.googleapis.com artifactregistry.googleapis.com \
  cloudbuild.googleapis.com secretmanager.googleapis.com iap.googleapis.com logging.googleapis.com

echo "== 2/8 Artifact Registry ($REGION/$AR_REPO)"
g artifacts repositories describe "$AR_REPO" --location "$REGION" >/dev/null 2>&1 \
  || g artifacts repositories create "$AR_REPO" --location "$REGION" --repository-format docker --description "Image Neravoxa"

echo "== 3/8 Rahasia di Secret Manager"
make_secret() {
  if g secrets describe "$1" >/dev/null 2>&1; then echo "   sudah ada: $1"; return; fi
  printf '%s' "$2" | g secrets create "$1" --replication-policy automatic --data-file=- >/dev/null
  echo "   dibuat: $1"
}
make_secret neravoxa-db-password "$(openssl rand -hex 24)"
make_secret neravoxa-jwt-secret "$(openssl rand -hex 32)"
make_secret neravoxa-admin-initial-password "$(openssl rand -base64 18 | tr '+/' 'Xy')"

echo "== 4/8 Service account"
g iam service-accounts describe "$VM_SA" >/dev/null 2>&1 || g iam service-accounts create neravoxa-vm --display-name "Neravoxa VM"
g iam service-accounts describe "$BUILD_SA" >/dev/null 2>&1 || g iam service-accounts create neravoxa-build --display-name "Neravoxa Cloud Build"
for role in roles/cloudsql.client roles/artifactregistry.reader roles/logging.logWriter roles/monitoring.metricWriter; do
  retry g projects add-iam-policy-binding "$PROJECT_ID" --member "serviceAccount:$VM_SA" --role "$role" --condition None >/dev/null
done
for role in roles/artifactregistry.writer roles/logging.logWriter roles/storage.objectViewer; do
  retry g projects add-iam-policy-binding "$PROJECT_ID" --member "serviceAccount:$BUILD_SA" --role "$role" --condition None >/dev/null
done
for s in "${SECRETS[@]}"; do
  retry g secrets add-iam-policy-binding "$s" --member "serviceAccount:$VM_SA" --role roles/secretmanager.secretAccessor >/dev/null
done

echo "== 5/8 Cloud SQL $SQL_INSTANCE (pembuatan pertama ± 10–15 menit)"
if ! g sql instances describe "$SQL_INSTANCE" >/dev/null 2>&1; then
  g sql instances create "$SQL_INSTANCE" --database-version POSTGRES_16 --edition enterprise --tier "$SQL_TIER" \
    --region "$REGION" --availability-type zonal --storage-type SSD --storage-size 10 --storage-auto-increase \
    --backup-start-time 18:00 --enable-point-in-time-recovery --retained-backups-count 7 --deletion-protection
fi
for db in db_auth db_erp; do
  g sql databases describe "$db" --instance "$SQL_INSTANCE" >/dev/null 2>&1 || g sql databases create "$db" --instance "$SQL_INSTANCE"
done
if ! gv sql users list --instance "$SQL_INSTANCE" --format 'value(name)' | grep -qx "$SQL_DB_USER"; then
  g sql users create "$SQL_DB_USER" --instance "$SQL_INSTANCE" \
    --password "$(gv secrets versions access latest --secret neravoxa-db-password)" >/dev/null
  echo "   pengguna database dibuat: $SQL_DB_USER"
fi

echo "== 6/8 IP statis & firewall"
g compute addresses describe neravoxa-ip --region "$REGION" >/dev/null 2>&1 || g compute addresses create neravoxa-ip --region "$REGION"
IP=$(gv compute addresses describe neravoxa-ip --region "$REGION" --format 'value(address)')
g compute firewall-rules describe neravoxa-allow-web >/dev/null 2>&1 \
  || g compute firewall-rules create neravoxa-allow-web --network default --direction INGRESS \
       --allow tcp:80,tcp:443 --target-tags neravoxa-web --source-ranges 0.0.0.0/0
# SSH hanya lewat IAP (gcloud compute ssh --tunnel-through-iap).
g compute firewall-rules describe neravoxa-allow-iap-ssh >/dev/null 2>&1 \
  || g compute firewall-rules create neravoxa-allow-iap-ssh --network default --direction INGRESS \
       --allow tcp:22 --target-tags neravoxa-web --source-ranges 35.235.240.0/20

echo "== 7/8 VM $VM_NAME ($VM_MACHINE_TYPE)"
if ! g compute instances describe "$VM_NAME" --zone "$ZONE" >/dev/null 2>&1; then
  g compute instances create "$VM_NAME" --zone "$ZONE" --machine-type "$VM_MACHINE_TYPE" \
    --image-family debian-12 --image-project debian-cloud --boot-disk-size "${VM_DISK_GB}GB" --boot-disk-type pd-balanced \
    --address "$IP" --tags neravoxa-web --service-account "$VM_SA" --scopes cloud-platform \
    --shielded-secure-boot --shielded-vtpm --shielded-integrity-monitoring \
    --metadata "ar-host=${REGION}-docker.pkg.dev" --metadata-from-file startup-script=vm-startup.sh
fi

echo "== 8/8 Snapshot harian disk VM (02.00 WIB, simpan 14 hari)"
g compute resource-policies describe neravoxa-daily --region "$REGION" >/dev/null 2>&1 \
  || g compute resource-policies create snapshot-schedule neravoxa-daily --region "$REGION" \
       --daily-schedule --start-time 19:00 --max-retention-days 14 --on-source-disk-delete keep-auto-snapshots
g compute disks add-resource-policies "$VM_NAME" --zone "$ZONE" --resource-policies neravoxa-daily >/dev/null 2>&1 || true

echo
echo "Selesai. IP statis VM: $IP"
echo "Belum punya domain? Pakai SITE_ADDRESS=${IP//./-}.sslip.io di config.env (HTTPS otomatis)."
