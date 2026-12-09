#!/usr/bin/env bash
# Dijalankan di VM oleh remote-deploy.sh. Pada instalasi baru: pasang skema & data awal db_auth
# (sql/01_schema.sql, sql/02_seed_data.sql), lalu ganti password admin bawaan dengan nilai acak dari Secret Manager
# (neravoxa-admin-initial-password) — password bawaan di repo tidak boleh berlaku di server publik.
# Bila tabel auth_users sudah ada, skrip ini tidak mengubah apa pun.
set -euo pipefail
cd /opt/neravoxa
source ./deploy.env
secret() { gcloud secrets versions access latest --secret "$1" --project "$PROJECT_ID"; }

PGPASSWORD="$(secret neravoxa-db-password)"
export PGPASSWORD
psql() {
  docker run --rm -i --network neravoxa_default -e PGPASSWORD postgres:16-alpine \
    psql -h cloudsql -U "$DB_USER" -d db_auth -v ON_ERROR_STOP=1 -q "$@"
}

for _ in $(seq 1 30); do psql -tAc 'select 1' >/dev/null 2>&1 && break; sleep 2; done
if [ "$(psql -tAc "select to_regclass('public.auth_users') is not null")" = "t" ]; then
  echo "db_auth sudah terpasang — dilewati."
  exit 0
fi

echo "Memasang skema & data awal db_auth…"
psql < sql/01_schema.sql
psql < sql/02_seed_data.sql
ADMIN_PW="$(secret neravoxa-admin-initial-password)"
printf '%s\n' "UPDATE auth_users SET password = crypt(:'pw', gen_salt('bf', 10)) WHERE npk = 'admin';" \
  | psql -v pw="$ADMIN_PW"
unset ADMIN_PW
echo "db_auth siap. Password admin awal tersimpan di Secret Manager: neravoxa-admin-initial-password."
