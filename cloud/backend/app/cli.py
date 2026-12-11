#!/usr/bin/env python3
"""
Nexus Support Command Line Management Interface.
Provides operations for administrative bootstrapping and operational tasks.
Usage:
    python -m app.cli create-admin --username <admin> --password <password> --role <super_admin>
"""
from typing import Optional
import argparse
import getpass
import logging
import os
import sys
import time
from app.core.database import SessionLocal
from app.core.security import hash_password
from app.models.user import UserModel

logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)s] %(message)s")
logger = logging.getLogger("rescuemesh.cli")

_ROLE_ALIASES = {
    "super_admin": "admin",
    "incident_commander": "commander",
    "observer": "viewer",
}


def create_admin(username: str, password: str, email: Optional[str] = None, role: str = "admin"):
    role = _ROLE_ALIASES.get(role, role)
    if not username or len(username) < 3:
        logger.error("Username must be at least 3 characters.")
        sys.exit(1)
    if not password or len(password) < 8:
        logger.error("Password must be at least 8 characters.")
        sys.exit(1)

    session = SessionLocal()
    try:
        existing = session.query(UserModel).filter_by(username=username).first()
        if existing:
            logger.warning("User '%s' already exists. Updating credentials and elevating to '%s'.", username, role)
            existing.password_hash = hash_password(password)
            existing.role = role
            existing.is_active = True
            existing.token_version += 1
            if email:
                existing.email = email
            session.commit()
            logger.info("Successfully updated administrator account '%s'.", username)
            return

        hashed = hash_password(password)
        new_user = UserModel(
            username=username,
            email=email,
            password_hash=hashed,
            role=role,
            status="active",
            is_active=True,
            created_at=int(time.time()),
            token_version=1
        )
        session.add(new_user)
        session.commit()
        logger.info("Successfully created new administrator account '%s' with role '%s'.", username, role)
    except Exception as e:
        session.rollback()
        logger.error("Failed to create admin user: %s", str(e))
        sys.exit(1)
    finally:
        session.close()

def main():
    parser = argparse.ArgumentParser(description="Nexus Support Admin CLI")
    subparsers = parser.add_subparsers(dest="command", required=True)

    create_admin_parser = subparsers.add_parser("create-admin", help="Create or update an administrative user account")
    create_admin_parser.add_argument("--username", required=False, help="Administrator username")
    create_admin_parser.add_argument("--password", required=False, help="Administrator password (if omitted, prompts securely)")
    create_admin_parser.add_argument("--email", required=False, help="Optional administrator email")
    create_admin_parser.add_argument(
        "--role",
        default="admin",
        choices=["admin", "commander", "dispatcher", "responder", "viewer", "super_admin", "incident_commander", "observer"],
    )

    maps_parser = subparsers.add_parser("maps", help="Offline map region cache and extract maintenance")
    maps_sub = maps_parser.add_subparsers(dest="maps_command", required=True)

    prewarm_parser = maps_sub.add_parser("prewarm", help="Pre-generate and cache a 20 km map cell")
    prewarm_parser.add_argument("--city", choices=["bengaluru", "mumbai", "delhi", "chennai", "hyderabad", "kolkata", "pune", "all"], required=False)
    prewarm_parser.add_argument("--lat", type=float, required=False)
    prewarm_parser.add_argument("--lon", type=float, required=False)
    prewarm_parser.add_argument("--radius", type=int, default=20)
    prewarm_parser.add_argument("--build-now", action="store_true", help="Synchronously execute queued builds instead of enqueue-only")

    refresh_parser = maps_sub.add_parser("refresh-extract", help="Download or refresh Geofabrik India PBF extract (monthly)")
    refresh_parser.add_argument("--force", action="store_true")

    maps_sub.add_parser("evict", help="Run LRU cache eviction to enforce MAPS_CACHE_MAX_BYTES")
    maps_sub.add_parser("work-once", help="Process next queued map build job")

    args = parser.parse_args()

    if args.command == "create-admin":
        username = args.username or input("Enter admin username: ").strip()
        password = args.password
        if not password:
            password = os.getenv("ADMIN_INITIAL_PASSWORD")
        if not password:
            password = getpass.getpass("Enter admin password: ")
        create_admin(username, password, args.email, args.role)
    elif args.command == "maps":
        from app.services import map_region_service
        if args.maps_command == "refresh-extract":
            res = map_region_service.refresh_india_extract(force=args.force)
            logger.info("Extract refresh result: %s", res)
        elif args.maps_command == "evict":
            with SessionLocal() as db:
                evicted = map_region_service.evict_lru_cache_if_needed(db)
                logger.info("LRU eviction removed %d region(s): %s", len(evicted), evicted)
        elif args.maps_command == "work-once":
            with SessionLocal() as db:
                done = map_region_service.process_next_map_job(db)
                logger.info("Processed map job: %s", done)
        elif args.maps_command == "prewarm":
            targets = []
            if args.city == "all":
                targets.extend(map_region_service.INDIA_PRESET_CITIES.items())
            elif args.city:
                targets.append((args.city, map_region_service.INDIA_PRESET_CITIES[args.city]))
            elif args.lat is not None and args.lon is not None:
                targets.append(("custom", (args.lat, args.lon)))
            else:
                logger.error("Provide --city or both --lat and --lon")
                sys.exit(1)

            with SessionLocal() as db:
                for label, (lat, lon) in targets:
                    cell = map_region_service.snap_to_cell(lat, lon)
                    region, created = map_region_service.enqueue_or_get_region(db, cell, args.radius, f"cli-prewarm-{label}")
                    logger.info("Prewarm [%s] region=%s status=%s created=%s", label, region.id, region.status, created)
                    if args.build_now and region.status == "queued":
                        map_region_service.process_next_map_job(db)

if __name__ == "__main__":
    main()
