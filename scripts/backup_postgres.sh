#!/usr/bin/env bash
set -euo pipefail

# Verified PostgreSQL custom-format backup with SHA-256 checksum & retention pruning.
# Supports docker compose exec -T, direct libpq TCP connections (DATABASE_URL / POSTGRES_HOST), and docker exec.
BACKUP_DIR="${BACKUP_DIR:-./backups/postgres}"
COMPOSE_FILE="${COMPOSE_FILE:-}"
PG_SERVICE="${POSTGRES_SERVICE:-db}"
CONTAINER_NAME="${POSTGRES_CONTAINER:-rescuemesh-postgres}"
PG_USER="${POSTGRES_USER:-rescuemesh}"
PG_DB="${POSTGRES_DB:-rescuemesh}"
DATABASE_URL="${DATABASE_URL:-}"
POSTGRES_HOST="${POSTGRES_HOST:-}"
POSTGRES_PORT="${POSTGRES_PORT:-5432}"
RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-14}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT_FILE="${BACKUP_DIR}/${PG_DB}_${STAMP}.dump"
TMP_FILE="${OUT_FILE}.tmp"

mkdir -p "${BACKUP_DIR}"

if [ -n "${COMPOSE_FILE}" ]; then
    echo "[backup] Dumping ${PG_DB} via docker compose (${COMPOSE_FILE} exec -T ${PG_SERVICE})..."
    docker compose -f "${COMPOSE_FILE}" exec -T "${PG_SERVICE}" pg_dump -U "${PG_USER}" -d "${PG_DB}" \
        --format=custom --no-owner --no-acl \
        --exclude-schema=tiger --exclude-schema=tiger_data --exclude-schema=topology \
        --extension=postgis > "${TMP_FILE}"
elif [ -n "${DATABASE_URL}" ]; then
    CLEAN_URL="${DATABASE_URL/postgresql+psycopg2:\/\//postgresql://}"
    echo "[backup] Dumping via DATABASE_URL..."
    pg_dump "${CLEAN_URL}" --format=custom --no-owner --no-acl \
        --exclude-schema=tiger --exclude-schema=tiger_data --exclude-schema=topology \
        --extension=postgis > "${TMP_FILE}"
elif [ -n "${POSTGRES_HOST}" ]; then
    echo "[backup] Dumping ${PG_DB} from ${POSTGRES_HOST}:${POSTGRES_PORT}..."
    pg_dump -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" -U "${PG_USER}" -d "${PG_DB}" --format=custom --no-owner --no-acl \
        --exclude-schema=tiger --exclude-schema=tiger_data --exclude-schema=topology \
        --extension=postgis > "${TMP_FILE}"
else
    echo "[backup] Dumping ${PG_DB} from container ${CONTAINER_NAME}..."
    docker exec "${CONTAINER_NAME}" pg_dump -U "${PG_USER}" -d "${PG_DB}" --format=custom --no-owner --no-acl \
        --exclude-schema=tiger --exclude-schema=tiger_data --exclude-schema=topology \
        --extension=postgis > "${TMP_FILE}"
fi

if [ ! -s "${TMP_FILE}" ]; then
    rm -f "${TMP_FILE}"
    echo "[backup] ERROR: Backup file is empty" >&2
    exit 1
fi

mv "${TMP_FILE}" "${OUT_FILE}"
(
    cd "${BACKUP_DIR}"
    BASE="$(basename "${OUT_FILE}")"
    sha256sum "${BASE}" > "${BASE}.sha256" 2>/dev/null || shasum -a 256 "${BASE}" > "${BASE}.sha256"
)

# Prune old backups past retention window
find "${BACKUP_DIR}" -maxdepth 1 -type f -name "${PG_DB}_*.dump*" -mtime +"${RETENTION_DAYS}" -delete || true

echo "[backup] OK: ${OUT_FILE} ($(wc -c < "${OUT_FILE}") bytes)"
