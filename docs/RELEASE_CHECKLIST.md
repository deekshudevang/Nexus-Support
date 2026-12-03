# Production Release & Sign-Off Checklist (`m3-15-to-m3-24-production`)

## 1. Environment & Secrets (Fail-Closed)
- [ ] Copy `.env.production.example` to `.env.production` and replace **all** placeholder credentials (`GATEWAY_API_KEYS`, `OPERATOR_TOKENS`, `JWT_SECRET`, `POSTGRES_PASSWORD`).
- [ ] Set `ENVIRONMENT=production` and set `CORS_ORIGINS` strictly to `https://` command console origin(s) (no localhost, no wildcard `*`).
- [ ] Configure frontend build-time endpoints explicitly:
  - `VITE_API_URL=https://api.<your-domain>`
  - `VITE_WS_URL=wss://api.<your-domain>`
- [ ] Verify secret scan passes (`git ls-files` clean of PEM keys and hardcoded tokens).

## 2. TLS / HTTPS Termination & Infrastructure
- [ ] Configure `cloud/Caddyfile` with your real public domain (`<your-domain>`) so Caddy serves automatic Let's Encrypt HTTPS/WSS (`443`) and proxies to `backend:8000` / `frontend`.
- [ ] Keep PostgreSQL (`5432`) and Redis (`6379`) strictly on internal Docker network (`docker-compose.prod.yml`).
- [ ] Run Alembic database migrations on PostgreSQL before traffic:
  ```bash
  alembic upgrade head   # target head: g2c4d6e8f0a2
  ```
- [ ] Verify `/health` returns `200 ok` and `/health/ready` returns `200 READY`.

## 3. Android Release Keystore & Signing
- [ ] Generate or load your dedicated release `.jks` keystore outside git (`NEVER` commit `.jks` or key passwords).
- [ ] Provide signing credentials via environment variables (configured in `app/build.gradle.kts`):
  - `MESHLINK_KEYSTORE_PATH=/secure/path/meshlink-release.jks`
  - `MESHLINK_KEYSTORE_PASSWORD=<strong-password>`
  - `MESHLINK_KEY_ALIAS=<alias>`
  - `MESHLINK_KEY_PASSWORD=<strong-password>`
- [ ] Provide production backend URL at compile time (`MESHLINK_PROD_URL=https://api.<your-domain>/`) so build does not use `unconfigured.meshlink.invalid`.
- [ ] Build & verify release APK/AAB:
  ```bash
  ./gradlew assembleRelease bundleRelease lintVitalRelease
  ```

## 4. Mandatory On-Hardware / Physical Gate Before Field Rollout
- [ ] Execute 2-phone offline Nearby Connections SOS + Authenticated ACK checklist: `docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md`.
- [ ] Execute multi-hop (3+ devices) & LoRa hardware tests separately (not verifiable with 2 devices or host emulator).
