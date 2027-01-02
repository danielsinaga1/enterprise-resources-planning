#!/usr/bin/env bash
# Build image backend, gateway & UI di Cloud Build dan dorong ke Artifact Registry (ketiganya bertag sama).
#   deploy/gcp/02-build.sh            → tag = hash commit HEAD
#   deploy/gcp/02-build.sh <tag>      → tag sendiri
# Yang di-build adalah isi folder kerja; bila ada perubahan belum di-commit, tag diberi akhiran -dirty.
set -euo pipefail
# Git Bash di Windows: SDK hasil winget belum tentu ada di PATH terminal yang sudah terbuka.
command -v gcloud >/dev/null 2>&1 || PATH="$HOME/AppData/Local/Google/Cloud SDK/google-cloud-sdk/bin:$PATH"
HERE="$(cd "$(dirname "$0")" && pwd)"
# config.env bisa tersimpan CRLF oleh editor Windows: baca tanpa \r.
source <(tr -d '\r' < "$HERE/config.env")
: "${PROJECT_ID:?isi PROJECT_ID di config.env}"
cd "$HERE/../.."   # neravoxa-services
UI_DIR=../neravoxa-ui

TAG=${1:-$(git rev-parse --short HEAD)}
if [ -z "${1:-}" ] && [ -n "$(git status --porcelain -- . "$UI_DIR")" ]; then
  TAG="${TAG}-dirty"
  echo "PERINGATAN: ada perubahan belum di-commit di neravoxa-services/neravoxa-ui; tag image: $TAG"
fi
REGISTRY="${REGION}-docker.pkg.dev/${PROJECT_ID}/${AR_REPO}"

# build <folder sumber> <konfigurasi Cloud Build>
build() {
  gcloud --project "$PROJECT_ID" builds submit "$1" --region "$REGION" \
    --config "$2" \
    --service-account "projects/${PROJECT_ID}/serviceAccounts/neravoxa-build@${PROJECT_ID}.iam.gserviceaccount.com" \
    --substitutions "_REGISTRY=${REGISTRY},_TAG=${TAG}"
}

echo "Build $REGISTRY/{neravoxa-service,neravoxa-gateway}:$TAG"
build . deploy/gcp/cloudbuild.yaml
echo "Build $REGISTRY/neravoxa-ui:$TAG"
build "$UI_DIR" deploy/gcp/cloudbuild-ui.yaml
echo "$TAG" > "$HERE/.last-tag"
echo "Selesai. Deploy dengan: deploy/gcp/03-deploy.sh $TAG"
