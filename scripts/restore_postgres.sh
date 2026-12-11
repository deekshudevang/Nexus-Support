#!/usr/bin/env bash
set -euo pipefail

# Non-destructive restore verifier / disaster recovery script.
# Supports docker compose exec -T, direct libpq TCP connections (DATABASE_URL / POSTGRES_HOST), and docker exec.
# Usage: ./scripts/restore_postgres.sh <dump_file> [target_db]
DUMP_FILE="${1:?Usage: $0 <dump_file> [target_db]}"
TARGET_DB="${2:-rescuemesh_restore_verify}"
COMPOSE_FILE="${COMPOSE_FILE:-}"
PG_SERVICE="${POSTGRES_SERVICE:-db}"
CONTAINER_NAME="${POSTGRES_CONTAINER:-rescuemesh-postgres}"
PG_USER="${POSTGRES_USER:-rescuemesh}"
ADMIN_DB="${POSTGRES_DB:-rescuemesh}"
DATABASE_URL="${DATABASE_URL:-}"
POSTGRES_HOST="${POSTGRES_HOST:-}"
POSTGRES_PORT="${POSTGRES_PORT:-5432}"

if [ ! -f "${DUMP_FILE}" ]; then
    echo "[restore] ERROR: Dump file not found: ${DUMP_FILE}" >&2
    exit 1
fi

if [ -f "${DUMP_FILE}.sha256" ]; then
    echo "[restore] Verifying SHA-256 checksum..."
    (
        cd "$(dirname "${DUMP_FILE}")"
        BASE="$(basename "${DUMP_FILE}")"
        sha256sum -c "${BASE}.sha256" || shasum -a 256 -c "${BASE}.sha256"
    )
fi

if [ -n "${COMPOSE_FILE}" ]; then
    echo "[restore] Creating clean target database ${TARGET_DB} via docker compose (${COMPOSE_FILE} exec -T ${PG_SERVICE})..."
    docker compose -f "${COMPOSE_FILE}" exec -T "${PG_SERVICE}" psql -U "${PG_USER}" -d "${ADMIN_DB}" -v ON_ERROR_STOP=1 -c "DROP DATABASE IF EXISTS ${TARGET_DB} WITH (FORCE);"
    docker compose -f "${COMPOSE_FILE}" exec -T "${PG_SERVICE}" psql -U "${PG_USER}" -d "${ADMIN_DB}" -v ON_ERROR_STOP=1 -c "CREATE DATABASE ${TARGET_DB};"
    docker compose -f "${COMPOSE_FILE}" exec -T "${PG_SERVICE}" psql -U "${PG_USER}" -d "${TARGET_DB}" -v ON_ERROR_STOP=1 -c "CREATE EXTENSION IF NOT EXISTS postgis;"
    echo "[restore] Piping ${DUMP_FILE} into ${TARGET_DB}..."
    docker compose -f "${COMPOSE_FILE}" exec -T "${PG_SERVICE}" pg_restore -U "${PG_USER}" -d "${TARGET_DB}" --no-owner --no-acl --exit-on-error < "${DUMP_FILE}"
    echo "[restore] Running integrity sanity checks..."
    docker compose -f "${COMPOSE_FILE}" exec -T "${PG_SERVICE}" psql -U "${PG_USER}" -d "${TARGET_DB}" -v ON_ERROR_STOP=1 -c \
      "SELECT COUNT(*) AS incidents FROM incidents; SELECT COUNT(*) AS dlq FROM push_dead_letter_queue;"
elif [ -n "${DATABASE_URL}" ]; then
    CLEAN_ADMIN_URL="${DATABASE_URL/postgresql+psycopg2:\/\//postgresql://}"
    CLEAN_TARGET_URL="${CLEAN_ADMIN_URL%/*}/${TARGET_DB}"
    echo "[restore] Creating clean target database ${TARGET_DB} via DATABASE_URL..."
    psql "${CLEAN_ADMIN_URL}" -v ON_ERROR_STOP=1 -c "DROP DATABASE IF EXISTS ${TARGET_DB} WITH (FORCE);"
    psql "${CLEAN_ADMIN_URL}" -v ON_ERROR_STOP=1 -c "CREATE DATABASE ${TARGET_DB};"
    psql "${CLEAN_TARGET_URL}" -v ON_ERROR_STOP=1 -c "CREATE EXTENSION IF NOT EXISTS postgis;"
    echo "[restore] Restoring ${DUMP_FILE} into ${TARGET_DB}..."
    pg_restore -d "${CLEAN_TARGET_URL}" --no-owner --no-acl --exit-on-error "${DUMP_FILE}"
    echo "[restore] Running integrity sanity checks..."
    psql "${CLEAN_TARGET_URL}" -v ON_ERROR_STOP=1 -c \
      "SELECT COUNT(*) AS incidents FROM incidents; SELECT COUNT(*) AS dlq FROM push_dead_letter_queue;"
elif [ -n "${POSTGRES_HOST}" ]; then
    echo "[restore] Creating clean target database ${TARGET_DB} on ${POSTGRES_HOST}:${POSTGRES_PORT}..."
    psql -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" -U "${PG_USER}" -d "${ADMIN_DB}" -v ON_ERROR_STOP=1 -c "DROP DATABASE IF EXISTS ${TARGET_DB} WITH (FORCE);"
    psql -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" -U "${PG_USER}" -d "${ADMIN_DB}" -v ON_ERROR_STOP=1 -c "CREATE DATABASE ${TARGET_DB};"
    psql -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" -U "${PG_USER}" -d "${TARGET_DB}" -v ON_ERROR_STOP=1 -c "CREATE EXTENSION IF NOT EXISTS postgis;"
    echo "[restore] Restoring ${DUMP_FILE} into ${TARGET_DB}..."
    pg_restore -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" -U "${PG_USER}" -d "${TARGET_DB}" --no-owner --no-acl --exit-on-error "${DUMP_FILE}"
    echo "[restore] Running integrity sanity checks..."
    psql -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" -U "${PG_USER}" -d "${TARGET_DB}" -v ON_ERROR_STOP=1 -c \
      "SELECT COUNT(*) AS incidents FROM incidents; SELECT COUNT(*) AS dlq FROM push_dead_letter_queue;"
else
    echo "[restore] Creating clean target database ${TARGET_DB} in container ${CONTAINER_NAME}..."
    docker exec "${CONTAINER_NAME}" psql -U "${PG_USER}" -d "${ADMIN_DB}" -v ON_ERROR_STOP=1 -c "DROP DATABASE IF EXISTS ${TARGET_DB} WITH (FORCE);"
    docker exec "${CONTAINER_NAME}" psql -U "${PG_USER}" -d "${ADMIN_DB}" -v ON_ERROR_STOP=1 -c "CREATE DATABASE ${TARGET_DB};"
    docker exec "${CONTAINER_NAME}" psql -U "${PG_USER}" -d "${TARGET_DB}" -v ON_ERROR_STOP=1 -c "CREATE EXTENSION IF NOT EXISTS postgis;"
    echo "[restore] Restoring ${DUMP_FILE} into ${TARGET_DB}..."
    docker exec -i "${CONTAINER_NAME}" pg_restore -U "${PG_USER}" -d "${TARGET_DB}" --no-owner --no-acl --exit-on-error < "${DUMP_FILE}"
    echo "[restore] Running integrity sanity checks..."
    docker exec "${CONTAINER_NAME}" psql -U "${PG_USER}" -d "${TARGET_DB}" -v ON_ERROR_STOP=1 -c \
      "SELECT COUNT(*) AS incidents FROM incidents; SELECT COUNT(*) AS dlq FROM push_dead_letter_queue;"
fi

echo "[restore] OK: Restored ${TARGET_DB} cleanly"
