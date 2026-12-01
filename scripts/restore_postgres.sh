#!/usr/bin/env bash
set -euo pipefail

# Non-destructive restore verifier / disaster recovery script.
# Usage: ./scripts/restore_postgres.sh <dump_file> [target_db]
DUMP_FILE="${1:?Usage: $0 <dump_file> [target_db]}"
TARGET_DB="${2:-rescuemesh_restore_verify}"
CONTAINER_NAME="${POSTGRES_CONTAINER:-rescuemesh-postgres}"
PG_USER="${POSTGRES_USER:-rescuemesh}"
ADMIN_DB="${POSTGRES_DB:-rescuemesh}"

if [ ! -f "${DUMP_FILE}" ]; then
    echo "[restore] ERROR: Dump file not found: ${DUMP_FILE}" >&2
    exit 1
fi

if [ -f "${DUMP_FILE}.sha256" ]; then
    echo "[restore] Verifying SHA-256 checksum..."
    sha256sum -c "${DUMP_FILE}.sha256" || shasum -a 256 -c "${DUMP_FILE}.sha256"
fi

echo "[restore] Creating clean target database ${TARGET_DB}..."
docker exec "${CONTAINER_NAME}" psql -U "${PG_USER}" -d "${ADMIN_DB}" -v ON_ERROR_STOP=1 -c "DROP DATABASE IF EXISTS ${TARGET_DB} WITH (FORCE);"
docker exec "${CONTAINER_NAME}" psql -U "${PG_USER}" -d "${ADMIN_DB}" -v ON_ERROR_STOP=1 -c "CREATE DATABASE ${TARGET_DB};"
docker exec "${CONTAINER_NAME}" psql -U "${PG_USER}" -d "${TARGET_DB}" -v ON_ERROR_STOP=1 -c "CREATE EXTENSION IF NOT EXISTS postgis;"

echo "[restore] Restoring ${DUMP_FILE} into ${TARGET_DB}..."
docker exec -i "${CONTAINER_NAME}" pg_restore -U "${PG_USER}" -d "${TARGET_DB}" --no-owner --no-acl --exit-on-error < "${DUMP_FILE}"

echo "[restore] Running integrity sanity checks..."
docker exec "${CONTAINER_NAME}" psql -U "${PG_USER}" -d "${TARGET_DB}" -v ON_ERROR_STOP=1 -c \
  "SELECT COUNT(*) AS incidents FROM incidents; SELECT COUNT(*) AS dlq FROM push_dead_letter_queue;"

echo "[restore] OK: Restored ${TARGET_DB} cleanly"
