#!/usr/bin/env bash
set -euo pipefail

# Verified PostgreSQL custom-format backup with SHA-256 checksum & retention pruning.
BACKUP_DIR="${BACKUP_DIR:-./backups/postgres}"
CONTAINER_NAME="${POSTGRES_CONTAINER:-rescuemesh-postgres}"
PG_USER="${POSTGRES_USER:-rescuemesh}"
PG_DB="${POSTGRES_DB:-rescuemesh}"
RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-14}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT_FILE="${BACKUP_DIR}/${PG_DB}_${STAMP}.dump"
TMP_FILE="${OUT_FILE}.tmp"

mkdir -p "${BACKUP_DIR}"
echo "[backup] Dumping ${PG_DB} from ${CONTAINER_NAME}..."
docker exec "${CONTAINER_NAME}" pg_dump -U "${PG_USER}" -d "${PG_DB}" --format=custom --no-owner --no-acl > "${TMP_FILE}"

if [ ! -s "${TMP_FILE}" ]; then
    rm -f "${TMP_FILE}"
    echo "[backup] ERROR: Backup file is empty" >&2
    exit 1
fi

mv "${TMP_FILE}" "${OUT_FILE}"
sha256sum "${OUT_FILE}" > "${OUT_FILE}.sha256" 2>/dev/null || shasum -a 256 "${OUT_FILE}" > "${OUT_FILE}.sha256"

# Prune old backups past retention window
find "${BACKUP_DIR}" -maxdepth 1 -type f -name "${PG_DB}_*.dump*" -mtime +"${RETENTION_DAYS}" -delete || true

echo "[backup] OK: ${OUT_FILE} ($(wc -c < "${OUT_FILE}") bytes)"
