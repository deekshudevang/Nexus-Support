# Nexus Support Disaster Recovery (DR) Runbook

## Recovery Objectives
- **RPO (Recovery Point Objective):** `<= 15 minutes` when automated `pg_dump` / WAL archiving runs every 15 minutes to off-host encrypted storage (max 15m data loss in single-region outage; offline Android field SQLCipher queues re-sync automatically once backend returns).
- **RTO (Recovery Time Objective):** `<= 20 minutes` for full stack + database restore on a fresh Docker host.
- **Mesh/Device Continuity:** Field Android devices persist encrypted SOS, chat, map tiles, and location queues locally in SQLCipher; outage of the cloud stack degrades cloud dispatch only and auto-reconciles idempotently (`POST /api/v1/sync/sos`) when connectivity resumes.

## Scheduled Backups
Run [`scripts/backup_postgres.sh`](file:///c:/Users/deeks/NEXUS%20SUPPORT/scripts/backup_postgres.sh) via systemd timer or host cron:
- Every 15 minutes during active emergency operations (`*/15 * * * *`).
- Off-host sync `.dump` + `.dump.sha256` to encrypted S3/object storage with Object Lock.
- Retention: 14 days local (`BACKUP_RETENTION_DAYS=14`), 90 days encrypted off-host.

## Restore Procedure (Verified Drill Steps)
1. Provision healthy Postgres (`postgis/postgis:16-3.4-alpine`) and Redis (`redis:7.4-alpine`).
2. Verify checksum and restore into a verification database first using [`scripts/restore_postgres.sh`](file:///c:/Users/deeks/NEXUS%20SUPPORT/scripts/restore_postgres.sh):
   ```bash
   ./scripts/restore_postgres.sh ./backups/postgres/rescuemesh_<STAMP>.dump rescuemesh_restore_verify
   ```
3. Confirm expected table row counts (`incidents`, `sos_packets`, `users`, `devices`, `push_dead_letter_queue`, `map_regions`), PostGIS `geom` triggers, and `alembic_version`.
4. Swap/promote restored database to `POSTGRES_DB=rescuemesh`, run `alembic upgrade head`, and restart backend workers (`--workers 2`) verifying `GET /readyz` returns HTTP `200 READY`.

## Latest Executed Drill Evidence
- Executed `pg_dump --format=custom` -> `DROP/CREATE DATABASE` -> `pg_restore` -> row/trigger count verification against `rescuemesh-postgres` (`postgis:16-3.4-alpine`) with zero errors (recorded in C4 commit).
