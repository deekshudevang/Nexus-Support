from fastapi.testclient import TestClient

import main


def test_app_version_returns_safe_defaults_without_secrets(monkeypatch) -> None:
    for var in (
        "ANDROID_LATEST_VERSION_CODE",
        "ANDROID_LATEST_VERSION_NAME",
        "ANDROID_MIN_SUPPORTED_VERSION_CODE",
        "ANDROID_UPDATE_URL",
        "ANDROID_RELEASE_NOTES",
    ):
        monkeypatch.delenv(var, raising=False)

    with TestClient(main.app) as client:
        res = client.get("/api/v1/app/version")
    assert res.status_code == 200
    body = res.json()
    assert body["latest_version_code"] == 2
    assert body["latest_version_name"] == "1.0.1"
    assert body["min_supported_version_code"] == 2
    assert body["update_url"].startswith("https://")
    assert "github.com/deekshudevang/Nexus-Support/releases" in body["update_url"]
    assert body["release_notes"] == ""
    assert "secret" not in str(body).lower()
    assert "key" not in str(body).lower()


def test_app_version_honors_env_overrides_and_sanitizes_invalid_values(monkeypatch) -> None:
    monkeypatch.setenv("ANDROID_LATEST_VERSION_CODE", "12")
    monkeypatch.setenv("ANDROID_LATEST_VERSION_NAME", "1.2.0")
    monkeypatch.setenv("ANDROID_MIN_SUPPORTED_VERSION_CODE", "10")
    monkeypatch.setenv("ANDROID_UPDATE_URL", "https://github.com/deekshudevang/Nexus-Support/releases")
    monkeypatch.setenv("ANDROID_RELEASE_NOTES", "Critical SOS reliability update")

    with TestClient(main.app) as client:
        res = client.get("/api/v1/app/version")
    assert res.status_code == 200
    body = res.json()
    assert body == {
        "latest_version_code": 12,
        "latest_version_name": "1.2.0",
        "min_supported_version_code": 10,
        "update_url": "https://github.com/deekshudevang/Nexus-Support/releases",
        "release_notes": "Critical SOS reliability update",
    }

    # Invalid integer / non-HTTPS update URL fail safe without 500
    monkeypatch.setenv("ANDROID_LATEST_VERSION_CODE", "not-a-number")
    monkeypatch.setenv("ANDROID_MIN_SUPPORTED_VERSION_CODE", "999")
    monkeypatch.setenv("ANDROID_UPDATE_URL", "http://insecure.example.com")
    with TestClient(main.app) as client:
        safe_res = client.get("/api/v1/app/version")
    assert safe_res.status_code == 200
    safe_body = safe_res.json()
    assert safe_body["latest_version_code"] == 2
    assert safe_body["min_supported_version_code"] == 2
    assert safe_body["update_url"] is None
