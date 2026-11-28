"""End-to-end Playwright verification + screenshot evidence capture for Part 2 & 3."""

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

API_PORT = 8011
WEB_PORT = 5174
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
    tmp_dir = Path(tempfile.mkdtemp(prefix="meshlink_e2e_"))
    db_file = tmp_dir / "e2e_admin.db"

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

        # Seed team, responder & device
        ts_tag = int(time.time()) % 100000
        teams = api_call("/api/v1/teams")
        team_id = teams[0]["id"] if teams else api_call(
            "/api/v1/teams", method="POST", body={"name": "Alpha Rescue", "callsign": f"TEAM-{ts_tag}"}
        )["id"]
        resp = api_call("/api/v1/responders", method="POST", body={
            "callsign": f"SAR-{ts_tag}",
            "responder_type": "SAR",
            "skills": ["MEDIC", "RESCUE"],
        })
        api_call(f"/api/v1/teams/{team_id}/members", method="POST", body={"responder_id": resp["id"], "role_in_team": "LEAD"})

        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True)
            context = browser.new_context(viewport={"width": 1440, "height": 900})
            page = context.new_page()
            net_log = []
            page.on("console", lambda msg: console_errors.append(msg.text) if msg.type == "error" else None)
            page.on("pageerror", lambda err: page_errors.append(str(err)))
            page.on("requestfailed", lambda req: net_log.append(f"FAIL {req.method} {req.url}: {req.failure}"))
            page.on("response", lambda res: net_log.append(f"{res.status} {res.request.method} {res.url}") if "/api/" in res.url else None)

            page.goto(WEB_BASE, wait_until="networkidle")
            page.get_by_test_id("token-input").fill("invalid_key_999")
            page.get_by_test_id("auth-submit").click()
            page.get_by_test_id("auth-error").wait_for(state="visible", timeout=5000)
            console_errors.clear()  # Ignore expected 401 from negative auth probe above

            page.get_by_test_id("token-input").fill(OP_KEY)
            page.get_by_test_id("auth-submit").click()
            page.wait_for_function(
                "() => document.querySelector('[data-testid=\"ws-status-badge\"]')?.innerText.includes('WSS LIVE')",
                timeout=10000,
            )

            # Trigger real-time SOS via gateway API and assert <3s live delivery
            sos_uuid = f"e2e-admin-{int(time.time())}"
            unique_msg = f"Bridge collapse victim ({sos_uuid})"
            t0 = time.time()
            api_call(
                "/api/v1/sync/sos",
                method="POST",
                headers={"Authorization": f"Bearer {GW_KEY}", "X-Gateway-Key": GW_KEY, "X-Device-Id": "gw-north-01"},
                body=[{
                    "uuid": sos_uuid,
                    "senderId": "mesh-node-7",
                    "senderName": "Hiker Alpha",
                    "emergencyType": "TRAPPED",
                    "message": unique_msg,
                    "status": "ACKNOWLEDGED",
                    "gpsFixAvailable": True,
                    "timestamp": int(time.time()),
                    "severity": 9,
                    "hopCount": 2,
                    "relayDeviceId": "relay-node-3",
                    "latitude": 37.7749,
                    "longitude": -122.4194,
                }],
            )
            page.get_by_text(unique_msg).wait_for(state="visible", timeout=3000)
            results["live_sos_latency_sec"] = round(time.time() - t0, 3)
            results["unread_badge"] = page.get_by_test_id("unread-sos-badge").inner_text()
            page.screenshot(path=str(EVIDENCE_DIR / "01_desktop_dark_live_sos.png"))

            # Dispatch responder
            page.locator("button:has-text('DISPATCH')").first.click()
            page.get_by_test_id("responder-select").select_option(resp["id"])
            page.get_by_test_id("confirm-dispatch-btn").click()
            try:
                page.get_by_text("Tactical assignment successfully committed").wait_for(state="visible", timeout=5000)
            except Exception:
                page.screenshot(path=str(EVIDENCE_DIR / "debug_dispatch_failure.png"))
                dialog_text = page.locator("[role='dialog']").inner_text() if page.locator("[role='dialog']").count() else "NO_DIALOG"
                raise RuntimeError(
                    f"Dispatch failed. Console={console_errors} PageErr={page_errors}\nNet log:\n"
                    + "\n".join(net_log[-15:])
                    + f"\nBackend tail:\n{(tmp_dir / 'backend.log').read_text(encoding='utf-8')[-800:]}"
                    + f"\nDialog text:\n{dialog_text}"
                )
            page.wait_for_timeout(1200)

            # Toggle Sunlight mode and inspect 6-step status chain
            page.get_by_test_id("theme-toggle").click()
            page.get_by_test_id(f"chain-btn-{sos_uuid}").click()
            page.get_by_test_id(f"status-chain-{sos_uuid}").wait_for(state="visible", timeout=5000)
            page.screenshot(path=str(EVIDENCE_DIR / "02_desktop_sunlight_chain.png"))

            # Health, Admin & Audit Views
            page.get_by_test_id("nav-tab-health").click()
            page.get_by_test_id("admin-panel-health").wait_for(state="visible", timeout=5000)
            page.screenshot(path=str(EVIDENCE_DIR / "03_desktop_health_panel.png"))

            page.get_by_test_id("nav-tab-admin").click()
            page.get_by_test_id("admin-panel-admin").wait_for(state="visible", timeout=5000)
            page.screenshot(path=str(EVIDENCE_DIR / "04_desktop_admin_rbac.png"))

            page.get_by_test_id("nav-tab-audit").click()
            page.get_by_test_id("admin-panel-audit").wait_for(state="visible", timeout=5000)
            page.screenshot(path=str(EVIDENCE_DIR / "05_desktop_audit_log.png"))

            # Return to dark OPS + check tablet 768x1024 and mobile 390x844
            page.get_by_test_id("theme-toggle").click()
            page.get_by_test_id("nav-tab-ops").click()
            page.set_viewport_size({"width": 768, "height": 1024})
            page.wait_for_timeout(300)
            page.screenshot(path=str(EVIDENCE_DIR / "06_tablet_768.png"))

            page.set_viewport_size({"width": 390, "height": 844})
            page.wait_for_timeout(300)
            page.screenshot(path=str(EVIDENCE_DIR / "07_mobile_queue_390x844.png"))
            mobile_queue_audit = page.evaluate("""() => ({
                overflowX: document.documentElement.scrollWidth > document.documentElement.clientWidth,
                smallButtons: Array.from(document.querySelectorAll('button'))
                  .map(b => ({ t: b.innerText.trim().slice(0, 20), h: Math.round(b.getBoundingClientRect().height), w: Math.round(b.getBoundingClientRect().width) }))
                  .filter(b => b.w > 0 && b.h > 0 && b.h < 44)
            })""")
            results["mobile_queue_audit"] = mobile_queue_audit

            page.get_by_test_id("mobile-tab-map").click()
            page.wait_for_timeout(400)
            page.screenshot(path=str(EVIDENCE_DIR / "08_mobile_map_390x844.png"))

            browser.close()

        results["console_errors"] = console_errors
        results["page_errors"] = page_errors
        (EVIDENCE_DIR / "e2e_results.json").write_text(json.dumps(results, indent=2), encoding="utf-8")
        print(json.dumps(results, indent=2))
        if console_errors or page_errors or results["mobile_queue_audit"]["overflowX"] or results["mobile_queue_audit"]["smallButtons"]:
            sys.exit(1)
    finally:
        backend_proc.terminate()
        frontend_proc.terminate()
        for p in (backend_proc, frontend_proc):
            try:
                p.wait(timeout=5)
            except Exception:
                p.kill()


if __name__ == "__main__":
    run()
