"""Playwright verification + screenshot evidence capture for UI Upgrade & Typed Payloads (Phase 7)."""

import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[3]
EVIDENCE_DIR = Path(__file__).resolve().parent
BACKEND_DIR = ROOT / "cloud" / "backend"
FRONTEND_DIR = ROOT / "cloud" / "frontend"

API_PORT = 8012
WEB_PORT = 5175
API_BASE = f"http://127.0.0.1:{API_PORT}"
WEB_BASE = f"http://127.0.0.1:{WEB_PORT}"
OP_KEY = "meshlink_op_dev_secret"
GW_KEY = "meshlink_gw_dev_secret"


def wait_http(url, timeout_sec=30):
    deadline = time.time() + timeout_sec
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(url, timeout=2) as resp:
                if resp.status < 500:
                    return
        except Exception:
            time.sleep(0.3)
    raise RuntimeError(f"Service did not become ready at {url}")


def api_call(path, method="GET", body=None, headers=None):
    hdrs = {"Authorization": f"Bearer {OP_KEY}", "Content-Type": "application/json"}
    if headers:
        hdrs.update(headers)
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(f"{API_BASE}{path}", data=data, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def run():
    tmp_dir = Path(tempfile.mkdtemp(prefix="meshlink_ui_e2e_"))
    db_file = tmp_dir / "e2e_ui.db"

    backend_env = os.environ.copy()
    backend_env.update({
        "ENVIRONMENT": "development",
        "DATABASE_URL": f"sqlite:///{db_file.as_posix()}",
        "DATABASE_PATH": str(db_file),
        "CORS_ORIGINS": f"{WEB_BASE},http://localhost:{WEB_PORT},http://127.0.0.1:{WEB_PORT}",
        "GATEWAY_API_KEYS": GW_KEY,
        "OPERATOR_TOKENS": OP_KEY,
    })

    frontend_env = os.environ.copy()
    frontend_env.update({
        "VITE_API_URL": API_BASE,
        "VITE_WS_URL": f"ws://127.0.0.1:{API_PORT}",
    })

    backend_log = (tmp_dir / "backend.log").open("w", encoding="utf-8")
    frontend_log = (tmp_dir / "frontend.log").open("w", encoding="utf-8")
    backend_proc = subprocess.Popen(
        [sys.executable, "-m", "uvicorn", "main:app", "--host", "127.0.0.1", "--port", str(API_PORT)],
        cwd=str(BACKEND_DIR),
        env=backend_env,
        stdout=backend_log,
        stderr=subprocess.STDOUT,
    )
    npm_cmd = "npm.cmd" if os.name == "nt" else "npm"
    frontend_proc = subprocess.Popen(
        [npm_cmd, "run", "dev", "--", "--host", "127.0.0.1", "--port", str(WEB_PORT)],
        cwd=str(FRONTEND_DIR),
        env=frontend_env,
        stdout=frontend_log,
        stderr=subprocess.STDOUT,
    )

    console_errors = []
    page_errors = []
    results = {}

    try:
        wait_http(f"{API_BASE}/health", timeout_sec=30)
        wait_http(WEB_BASE, timeout_sec=30)

        ts_tag = int(time.time()) % 100000
        resp = api_call("/api/v1/responders", method="POST", body={
            "callsign": f"MED-{ts_tag}",
            "responder_type": "MEDIC",
            "skills": ["MEDIC", "TRIAGE"],
        })

        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True)
            context = browser.new_context(viewport={"width": 1440, "height": 900})
            page = context.new_page()
            page.on("console", lambda msg: console_errors.append(msg.text) if msg.type == "error" else None)
            page.on("pageerror", lambda err: page_errors.append(str(err)))

            page.goto(WEB_BASE, wait_until="networkidle")
            page.get_by_test_id("token-input").fill(OP_KEY)
            page.get_by_test_id("auth-submit").click()
            try:
                page.wait_for_function(
                    "() => document.querySelector('[data-testid=\"ws-status-badge\"]')?.innerText.includes('WSS LIVE')",
                    timeout=15000,
                )
            except Exception as exc:
                page.screenshot(path=str(EVIDENCE_DIR / "debug_login_timeout.png"))
                raise RuntimeError(
                    f"Login/WS timeout: {exc}\nconsole_errors={console_errors}\npage_errors={page_errors}\n"
                    f"body={page.locator('body').inner_text()[:500]}"
                )

            # Inject SOS whose message itself contains JSON (regression check: UI must format it cleanly!)
            sos_uuid = f"ui-json-{int(time.time())}"
            embedded_json_msg = json.dumps({
                "type": "SOS",
                "emergencyType": "MEDICAL",
                "severity": 9,
                "message": "Embedded JSON patient evacuation needed",
            })
            t0 = time.time()
            api_call(
                "/api/v1/sync/sos",
                method="POST",
                headers={"Authorization": f"Bearer {GW_KEY}", "X-Gateway-Key": GW_KEY, "X-Device-Id": "gw-ui-01"},
                body=[{
                    "uuid": sos_uuid,
                    "senderId": "mesh-node-ui",
                    "senderName": "Medic Alpha",
                    "emergencyType": "MEDICAL",
                    "message": embedded_json_msg,
                    "status": "ACTIVE",
                    "gpsFixAvailable": True,
                    "timestamp": int(time.time()),
                    "severity": 9,
                    "hopCount": 1,
                    "relayDeviceId": "relay-node-9",
                    "latitude": 28.6139,
                    "longitude": 77.2090,
                }],
            )
            page.get_by_text("Embedded JSON patient evacuation needed").wait_for(state="visible", timeout=5000)
            results["live_sos_latency_sec"] = round(time.time() - t0, 3)

            # Assert zero raw JSON braces leaked inside incident card text
            card_text = page.get_by_test_id(f"incident-card-{sos_uuid}").inner_text()
            if '"emergencyType"' in card_text or "{" in card_text:
                raise RuntimeError(f"Raw JSON leaked into incident card: {card_text}")

            # Expand Real-Time Stream Audit Timeline to verify shared payloadFormatter output
            page.get_by_test_id("timeline-toggle-btn").click()
            page.wait_for_timeout(400)
            page.screenshot(path=str(EVIDENCE_DIR / "01_desktop_dark_formatted_timeline.png"))

            # Dispatch modal check + Sunlight high-contrast theme
            page.get_by_test_id("theme-toggle").click()
            page.wait_for_timeout(300)
            page.screenshot(path=str(EVIDENCE_DIR / "02_desktop_sunlight_high_contrast.png"))

            # Responsive mobile 390x844 check
            page.get_by_test_id("theme-toggle").click()
            page.set_viewport_size({"width": 390, "height": 844})
            page.wait_for_timeout(300)
            overflow_mobile = page.evaluate("() => document.documentElement.scrollWidth > document.documentElement.clientWidth")
            results["mobile_390_overflow"] = overflow_mobile
            page.screenshot(path=str(EVIDENCE_DIR / "03_mobile_390x844_dark.png"))

            # Simulated 200% font scaling accessibility check
            page.evaluate("() => { document.documentElement.style.fontSize = '200%'; }")
            page.wait_for_timeout(300)
            page.screenshot(path=str(EVIDENCE_DIR / "04_mobile_390x844_font_200pct.png"))

            browser.close()

        results["console_errors"] = console_errors
        results["page_errors"] = page_errors
        results["responder_id"] = resp["id"]
        (EVIDENCE_DIR / "e2e_ui_results.json").write_text(json.dumps(results, indent=2), encoding="utf-8")
        print(json.dumps(results, indent=2))
        if console_errors or page_errors:
            raise RuntimeError(f"Console/Page errors detected: {console_errors} / {page_errors}")
    finally:
        backend_proc.terminate()
        frontend_proc.terminate()
        backend_log.close()
        frontend_log.close()


if __name__ == "__main__":
    run()
