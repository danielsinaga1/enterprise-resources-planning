#!/bin/bash
# Startup script VM (berjalan sebagai root setiap boot): pasang Docker + Compose sekali, izinkan Docker menarik image
# dari Artifact Registry memakai service account VM, lalu nyalakan stack bila sudah pernah di-deploy.
set -euo pipefail

if ! command -v docker >/dev/null 2>&1; then
  apt-get update
  apt-get install -y ca-certificates curl gnupg
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/debian/gpg -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/debian $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update
  apt-get install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin
  # Batasi ukuran log container agar disk tidak penuh.
  cat > /etc/docker/daemon.json <<'JSON'
{ "log-driver": "json-file", "log-opts": { "max-size": "20m", "max-file": "5" } }
JSON
  systemctl restart docker
fi

AR_HOST=$(curl -fs -H 'Metadata-Flavor: Google' \
  http://metadata.google.internal/computeMetadata/v1/instance/attributes/ar-host || echo asia-southeast2-docker.pkg.dev)
gcloud auth configure-docker "$AR_HOST" --quiet

mkdir -p /opt/neravoxa
if [ -f /opt/neravoxa/.env ]; then
  cd /opt/neravoxa && docker compose up -d
fi
