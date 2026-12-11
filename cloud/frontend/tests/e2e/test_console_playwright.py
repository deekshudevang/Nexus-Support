"""End-to-end headless Chromium verification for the Nexus Support Web Command Console.

Spawns an isolated FastAPI backend + Vite preview server serving the real production
bundle and exercises login, live WebSocket alerts, incident acknowledgement audit trail,
persistent 15m mute timer across page reload, responder ETA route display, shift-handover
logbook & SITREP, dark + sunlight themes, and desktop (1440x900) + mobile (390x844) layouts.
"""

import base64
import os
import shutil
import socket
import subprocess
import sys
import time
from pathlib import Path
from urllib.request import urlopen

import pytest
from playwright.sync_api import sync_playwright

FRONTEND_DIR = Path(__file__).resolve().parents[2]
BACKEND_DIR = FRONTEND_DIR.parent / "backend"
REPO_ROOT = FRONTEND_DIR.parents[1]

# 1x1 transparent PNG to satisfy external map tile requests cleanly when offline/isolated
_TINY_PNG = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII="
)


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _wait_http_ok(url: str, timeout_s: float = 30.0) -> None:
    deadline = time.time() + timeout_s
    last_err = None
    while time.time() < deadline:
        try:
            with urlopen(url, timeout=2.0) as resp:
                if resp.status < 500:
                    return
        except Exception as exc:  # pragma: no cover - polling helper
            last_err = exc
        time.sleep(0.35)
    raise RuntimeError(f"Service at {url} did not become ready within {timeout_s}s: {last_err}")


@pytest.fixture(scope="module")
def live_console_stack(tmp_path_factory):
    ext_fe_base = os.getenv("E2E_BASE_URL", "").strip().rstrip("/")
    ext_api_base = os.getenv("E2E_API_URL", "").strip().rstrip("/")
    if ext_fe_base and ext_api_base:
        _wait_http_ok(f"{ext_api_base}/healthz", timeout_s=45.0)
        _wait_http_ok(ext_fe_base, timeout_s=45.0)
        yield {"api_base": ext_api_base, "fe_base": ext_fe_base, "be_log": None}
        return

    tmp_dir = tmp_path_factory.mktemp("e2e_stack")
    db_path = tmp_dir / "e2e_nexus.db"
    api_port = _free_port()
    fe_port = _free_port()
    api_base = f"http://127.0.0.1:{api_port}"
    ws_base = f"ws://127.0.0.1:{api_port}"
    fe_base = f"http://127.0.0.1:{fe_port}"

    env_be = os.environ.copy()
    env_be.update(
        {
            "ENVIRONMENT": "development",
            "DATABASE_URL": f"sqlite:///{db_path}",
            "DATABASE_PATH": str(db_path),
            "OPERATOR_TOKENS": "e2e-operator-token-2026",
            "GATEWAY_API_KEYS": "e2e-gateway-key-2026",
            "JWT_SECRET": "e2e-jwt-secret-must-be-at-least-32-chars",
            "CORS_ORIGINS": f"{fe_base},http://localhost:{fe_port}",
            "REDIS_URL": "",
            "PYTHONPATH": str(BACKEND_DIR),
        }
    )

    # Seed realistic SOS incident + active responder before starting uvicorn
    seed_code = (
        "import time\n"
        "import app.models\n"
        "from app.core.database import Base, engine, SessionLocal\n"
        "from app.models.incident import IncidentModel\n"
        "from app.models.sos import SosPacketModel\n"
        "from app.models.responder import ResponderModel\n"
        "Base.metadata.create_all(bind=engine)\n"
        "now = int(time.time())\n"
        "with SessionLocal() as db:\n"
        "    db.add(SosPacketModel(uuid='e2e-sos-1', senderId='field-beacon-7', senderName='Alpine Node 7', "
        "emergencyType='MEDICAL', severity=9, latitude=37.7749, longitude=-122.4194, gpsFixAvailable=True, "
        "message='Injured hiker near ridge marker 4', timestamp=now, status='ACTIVE', hopCount=1, "
        "originChannel='MESH_RELAY', gatewayDeviceId='gw-e2e-1'))\n"
        "    db.add(IncidentModel(id='e2e-sos-1', title='MEDICAL Alert from Alpine Node 7', "
        "description='Injured hiker near ridge marker 4', category='MEDICAL', priority=1, severity=4, "
        "status='REPORTED', organization_id='org-default', source='MESH_GATEWAY', origin_channel='MESH_RELAY', "
        "gateway_device_id='gw-e2e-1', reporter_name='Alpine Node 7', latitude=37.7749, longitude=-122.4194, "
        "created_at=now, updated_at=now))\n"
        "    db.add(ResponderModel(id='resp-e2e-1', callsign='SAR-UNIT-1', responder_type='SAR', "
        "skills=['MEDICAL'], organization_id='org-default', availability='AVAILABLE', "
        "last_latitude=37.7910, last_longitude=-122.4050, created_at=now))\n"
        "    db.commit()\n"
    )
    seed_res = subprocess.run(
        [sys.executable, "-c", seed_code],
        cwd=str(BACKEND_DIR),
        env=env_be,
        capture_output=True,
        text=True,
    )
    assert seed_res.returncode == 0, f"Seed failed: stdout={seed_res.stdout}\nstderr={seed_res.stderr}"

    npm_cmd = shutil.which("npm.cmd") or shutil.which("npm") or "npm"
    env_fe = os.environ.copy()
    env_fe["VITE_API_URL"] = api_base
    env_fe["VITE_WS_URL"] = ws_base
    # Build production bundle targeting this ephemeral E2E backend
    subprocess.run(
        [npm_cmd, "run", "build"],
        cwd=str(FRONTEND_DIR),
        env=env_fe,
        check=True,
        capture_output=True,
        text=True,
    )

    be_log_path = tmp_dir / "uvicorn.log"
    fe_log_path = tmp_dir / "vite.log"
    be_log_f = open(be_log_path, "w+", encoding="utf-8")
    fe_log_f = open(fe_log_path, "w+", encoding="utf-8")

    be_proc = subprocess.Popen(
        [sys.executable, "-m", "uvicorn", "main:app", "--host", "127.0.0.1", "--port", str(api_port)],
        cwd=str(BACKEND_DIR),
        env=env_be,
        stdout=be_log_f,
        stderr=subprocess.STDOUT,
    )
    node_cmd = shutil.which("node") or "node"
    vite_bin = str(FRONTEND_DIR / "node_modules" / "vite" / "bin" / "vite.js")
    fe_proc = subprocess.Popen(
        [
            node_cmd,
            vite_bin,
            "preview",
            "--host",
            "127.0.0.1",
            "--port",
            str(fe_port),
            "--strictPort",
            "--bypass-lock",
        ],
        cwd=str(FRONTEND_DIR),
        env=env_fe,
        stdout=fe_log_f,
        stderr=subprocess.STDOUT,
    )

    try:
        _wait_http_ok(f"{api_base}/healthz", timeout_s=30.0)
        _wait_http_ok(fe_base, timeout_s=30.0)
        yield {"api_base": api_base, "fe_base": fe_base, "be_log": be_log_path}
    finally:
        for proc in (fe_proc, be_proc):
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    proc.kill()
        be_log_f.close()
        fe_log_f.close()


def _install_tile_stub(page) -> None:
    def _handle_tiles(route):
        route.fulfill(status=200, content_type="image/png", body=_TINY_PNG)

    page.route("https://*.tile.openstreetmap.org/**", _handle_tiles)
    page.route("https://*.tile.opentopomap.org/**", _handle_tiles)
    page.route("https://server.arcgisonline.com/**", _handle_tiles)


def _assert_no_horizontal_overflow(page, label: str) -> None:
    dims = page.evaluate(
        "() => ({ scrollWidth: document.documentElement.scrollWidth, innerWidth: window.innerWidth })"
    )
    assert dims["scrollWidth"] <= dims["innerWidth"], (
        f"Horizontal overflow at {label}: scrollWidth={dims['scrollWidth']} > innerWidth={dims['innerWidth']}"
    )


def test_desktop_and_mobile_console_workflows_dark_and_sunlight(live_console_stack):
    fe_base = live_console_stack["fe_base"]
    screenshots_dir = Path(
        os.getenv("E2E_SCREENSHOT_DIR", str(FRONTEND_DIR / "tests" / "e2e" / "screenshots"))
    )
    screenshots_dir.mkdir(parents=True, exist_ok=True)
    page_errors = []
    console_errors = []

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        try:
            # ── 1. Desktop (1440x900) ─────────────────────────────────────────
            desktop = browser.new_context(viewport={"width": 1440, "height": 900})
            page = desktop.new_page()
            _install_tile_stub(page)
            page.on("pageerror", lambda err: page_errors.append(str(err)))
            page.on(
                "console",
                lambda msg: console_errors.append(msg.text) if msg.type == "error" else None,
            )

            page.goto(fe_base, wait_until="domcontentloaded")
            page.get_by_test_id("token-input").fill("e2e-operator-token-2026")
            page.get_by_test_id("auth-submit").click()

            # WebSocket live connection & seeded queue
            page.get_by_test_id("ws-status-badge").filter(has_text="WSS LIVE").wait_for(timeout=15000)
            console_errors.clear()  # Ignore intentional pre-login /api/v1/auth/me 401 check
            card = page.get_by_test_id("incident-card-e2e-sos-1")
            card.wait_for(timeout=10000)
            _assert_no_horizontal_overflow(page, "desktop-ops-dark")

            # Click ACK -> verify persistent acknowledgement audit badge
            page.get_by_test_id("ack-btn-e2e-sos-1").click()
            page.get_by_test_id("ack-badge-e2e-sos-1").wait_for(timeout=10000)

            # Select incident -> verify Responder ETA & Leaflet map rendered
            card.locator("button").first.click()
            page.get_by_test_id("map-selected-flyout").wait_for(timeout=10000)
            page.get_by_test_id("map-eta-badge").filter(has_text="ETA SAR-UNIT-1").wait_for(timeout=10000)
            assert page.locator(".leaflet-container").bounding_box()["height"] > 200
            page.screenshot(path=str(screenshots_dir / "01_desktop_ops_dark.png"), full_page=False)

            # Mute timer persistence across real reload (cookie session + CSRF + localStorage)
            mute_btn = page.get_by_test_id("mute-timer-button")
            mute_btn.click()
            mute_btn.filter(has_text="MUTED 15m").wait_for(timeout=5000)
            reload_reqs = []
            reload_responses = []
            reload_failed = []
            page.on("request", lambda r: reload_reqs.append((r.method, r.url)))
            page.on("response", lambda r: reload_responses.append((r.status, r.url)))
            page.on("requestfailed", lambda r: reload_failed.append((r.url, r.failure)))
            page.reload(wait_until="domcontentloaded")
            try:
                page.get_by_test_id("mute-timer-button").filter(has_text="MUTED 15m").wait_for(timeout=15000)
            except Exception:
                be_log_path = live_console_stack.get("be_log")
                be_tail = (
                    Path(be_log_path).read_text(encoding="utf-8", errors="ignore")[-2000:]
                    if be_log_path and Path(be_log_path).exists()
                    else "external-compose"
                )
                diag = page.evaluate(
                    "() => ({ lsMute: localStorage.getItem('meshlink_alert_mute_until'), "
                    "hasLogin: !!document.querySelector('[data-testid=token-input]'), "
                    "muteText: document.querySelector('[data-testid=mute-timer-button]')?.textContent, "
                    "cookies: document.cookie })"
                )
                raise AssertionError(
                    f"Reload session/mute check failed: diag={diag}, api_res={[r for r in reload_responses if '/api/' in r[1]]}, "
                    f"failed={reload_failed}, all_cookies={desktop.cookies()}, console={console_errors}, be_tail={be_tail}"
                )
            page.get_by_test_id("mute-timer-button").click()
            page.get_by_test_id("mute-timer-button").filter(has_text="15M MUTE").wait_for(timeout=5000)

            # PWA Service Worker / Offline Stale-Data verification
            page.evaluate(
                "() => ('serviceWorker' in navigator ? navigator.serviceWorker.ready.catch(() => null) : null)"
            )
            page.get_by_test_id("incident-card-e2e-sos-1").wait_for(timeout=10000)
            desktop.set_offline(True)
            page.get_by_test_id("stale-data-banner").wait_for(timeout=10000)
            page.get_by_test_id("stale-retry-btn").wait_for(timeout=5000)
            page.screenshot(path=str(screenshots_dir / "02_desktop_offline_stale.png"), full_page=False)
            desktop.set_offline(False)
            page.get_by_test_id("stale-data-banner").wait_for(state="detached", timeout=15000)
            page.get_by_test_id("ws-status-badge").filter(has_text="WSS LIVE").wait_for(timeout=15000)
            console_errors.clear()

            # Shift Handover Logbook + Printable SITREP
            page.get_by_test_id("nav-tab-handover").click()
            page.get_by_test_id("shift-handover-panel").wait_for(timeout=10000)
            page.get_by_test_id("handover-summary-input").fill("Alpha relief briefed; SAR-UNIT-1 tracking hiker.")
            page.get_by_test_id("submit-handover-btn").click()
            page.get_by_text("Shift handover briefing archived cleanly.").wait_for(timeout=10000)
            page.get_by_test_id("sitrep-preview").filter(has_text="TACTICAL SITREP BRIEFING").wait_for()

            # Switch Dark -> Sunlight theme and verify CSS variable / attribute change
            page.get_by_test_id("theme-toggle").click()
            assert page.evaluate("() => document.documentElement.getAttribute('data-theme')") == "sunlight"
            _assert_no_horizontal_overflow(page, "desktop-handover-sunlight")
            page.screenshot(path=str(screenshots_dir / "03_desktop_handover_sunlight.png"), full_page=False)

            # Return to OPS in sunlight theme
            page.get_by_test_id("nav-tab-ops").click()
            page.get_by_test_id("incident-card-e2e-sos-1").wait_for(timeout=10000)
            _assert_no_horizontal_overflow(page, "desktop-ops-sunlight")
            desktop.close()

            # ── 2. Mobile (390x844) in Dark & Sunlight ────────────────────────
            mobile = browser.new_context(viewport={"width": 390, "height": 844})
            mpage = mobile.new_page()
            _install_tile_stub(mpage)
            mpage.on("pageerror", lambda err: page_errors.append(str(err)))

            mpage.goto(fe_base, wait_until="domcontentloaded")
            mpage.get_by_test_id("token-input").fill("e2e-operator-token-2026")
            mpage.get_by_test_id("auth-submit").click()
            mpage.get_by_test_id("incident-card-e2e-sos-1").wait_for(timeout=15000)
            mpage.screenshot(path=str(screenshots_dir / "04_mobile_queue_dark.png"), full_page=False)
            mpage.on(
                "console",
                lambda msg: console_errors.append(msg.text) if msg.type == "error" else None,
            )

            for tab_id in ("queue", "map", "dispatch", "handover", "health", "audit"):
                mpage.get_by_test_id(f"mobile-tab-{tab_id}").click()
                _assert_no_horizontal_overflow(mpage, f"mobile-{tab_id}-dark")

            mpage.get_by_test_id("theme-toggle").click()
            assert mpage.evaluate("() => document.documentElement.getAttribute('data-theme')") == "sunlight"
            for tab_id in ("queue", "map", "handover"):
                mpage.get_by_test_id(f"mobile-tab-{tab_id}").click()
                _assert_no_horizontal_overflow(mpage, f"mobile-{tab_id}-sunlight")
                if tab_id == "map":
                    mpage.screenshot(path=str(screenshots_dir / "05_mobile_map_sunlight.png"), full_page=False)

            mobile.close()
        finally:
            browser.close()

    assert not page_errors, f"Uncaught page errors: {page_errors}"
    assert not console_errors, f"Console errors: {console_errors}"
