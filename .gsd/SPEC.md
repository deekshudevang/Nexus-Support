# SPEC.md — Nexus Support v1.0 Beta Specification

Status: FINALIZED
Baseline Commit: c367b65
Scope: Transition Nexus Support (Android mesh SOS app, FastAPI/PostGIS backend, React command console) from academic prototype to launch-ready v1.0 beta across Phases 0–10.

## Non-Negotiable Constraints
- Facts-win: read code and run tests before trusting docs or claims.
- Never claim completion without executed verification evidence labeled L0–L5.
- Simulations are labeled `SIMULATED` and never count as L4 (device/radio) or L5 (field trial).
- Never fabricate GPS, RSSI, battery, ACK, or hardware test results. Never delete tests or schemas to pass.
- No custom crypto, no silent downgrade, no destructive DB migrations, bounded retries only.
- Preserve existing working behavior and backward compatibility for wire formats and DB schemas.
- One command per shell invocation; atomic commits (`type(scope): description`) verified via `git log -1 --oneline`.
- Phase gating: stop after each phase (`Plan -> Approve -> Execute -> Verify -> Commit -> Summary + STATE/CHANGELOG`) and await explicit approval before starting the next phase.
