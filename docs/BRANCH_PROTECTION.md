# GitHub Branch Protection & Required Checks Policy

Configure GitHub repository **Settings -> Branches -> Branch protection rules** for `main`, `master`, and release branches:

## Required Status Checks (must pass before merge)
All checks correspond directly to job names in [ci.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/.github/workflows/ci.yml):
1. `Structural Doc-Sync`
2. `Android Unit & Migration Tests`
3. `Android Build & Lint`
4. `Cloud Backend Pytest` (runs with `postgis/postgis:16-3.4-alpine` and `redis:7.4-alpine`)
5. `Cloud Frontend Tests & Build`
6. `Aggregate Cross-Stack Test Reports`
7. `Dependency Vulnerability Scan`
8. `Repository Secret & Credential Scan`
9. `Container Build & Compose Gate`

## Merge & Security Rules
- Require pull request before merging (`Required approvals >= 1`, dismiss stale approvals on new commits).
- Require status checks to pass AND require branches to be up to date before merging.
- Require conversation resolution before merging.
- Restrict force pushes and disallow branch deletions.
- Require signed commits for release tags (`v*.*.*`).
- Required repository secrets for [release.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/.github/workflows/release.yml):
  - `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`
  - Repository variables `PROD_VITE_API_URL`, `PROD_VITE_WS_URL`
