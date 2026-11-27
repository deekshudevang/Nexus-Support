"""Pytest configuration isolating test runs away from the dev meshlink_sync.db."""

import os
import tempfile
from pathlib import Path


def pytest_configure(config):
    if not os.getenv("DATABASE_URL") and not os.getenv("PYTEST_USE_REAL_DB"):
        tmp_dir = Path(tempfile.mkdtemp(prefix="meshlink_pytest_"))
        db_file = tmp_dir / "pytest_meshlink.db"
        os.environ["DATABASE_PATH"] = str(db_file)
        os.environ["DATABASE_URL"] = f"sqlite:///{db_file}"
