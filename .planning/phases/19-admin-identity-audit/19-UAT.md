---
status: complete
phase: 19-admin-identity-audit
source: 19-01-SUMMARY.md through 19-16-SUMMARY.md
started: 2026-12-11T00:00:00Z
updated: 2026-12-11T15:00:00Z
---

## Current Test

[testing complete]

## Tests

### 1. Cold Start Smoke Test
expected: Fresh DB + `./gradlew bootRun` boots cleanly, V26 migration applies, a basic request answers.
result: pass
note: boots only with SPRING_PROFILES_ACTIVE=dev (loads .env) and ADMIN_JWT_SECRET/ADMIN_TOTP_ENCRYPTION_KEY set; plain bootRun fails fast by design.

### 2. First-admin bootstrap
expected: With ADMIN_BOOTSTRAP_EMAIL / ADMIN_BOOTSTRAP_PASSWORD set, first start creates one admin (log line, no password echoed); a restart creates no second one.
result: pass

### 3. Login to challenge (no session yet)
expected: POST /api/admin/auth/login with the bootstrap credentials returns a challenge (PASSWORD_CHANGE_REQUIRED or TOTP_ENROLLMENT_REQUIRED), never an access token. Wrong password returns a generic 401.
result: pass

### 4. Forced password change + TOTP enrollment -> session
expected: change-password with the challenge, then POST /api/admin/auth/totp with a valid authenticator code returns access token, refresh token and an 8h session expiry. Reusing the same code again is rejected.
result: pass

### 5. Lockout
expected: 5 wrong passwords within 15 minutes lock the account; even the correct password then returns 401.
result: pass
note: /api/admin/auth/* rate limit (5/min/IP) returns 429 on the 6th call; lockout itself verified after spacing calls.

### 6. Operator actions need JWT + reason, legacy header dead
expected: POST /api/admin/invites with the Bearer token and a "reason" works; without a reason it is rejected; with only the old X-Admin-Token header it returns 401.
result: pass

### 7. Audit trail
expected: GET /api/admin/audit (Bearer) lists newest-first rows for login, TOTP, invite creation, etc., with no passwords/tokens/secrets in them; filters (action, outcome) narrow the list.
result: pass

### 8. Refresh rotation and logout
expected: POST /api/admin/auth/refresh returns a new pair; replaying the old refresh token revokes that session; POST /api/admin/auth/logout returns 204 and the access token stops working.
result: pass

### 9. Admin account management
expected: Creating a second admin, then disabling/enabling it works with a reason; disabling yourself or the last active admin returns 409.
result: pass
note: LAST_ACTIVE_ADMIN guard not exercised by hand (self-action check fires first); covered by plan 19-12 integration tests.

### 10. User API token isolation
expected: A normal user JWT gets 401/403 on /api/admin/*, and an admin token gets 401/403 on user endpoints.
result: pass

## Summary

total: 10
passed: 10
issues: 0
pending: 0
skipped: 0

## Gaps

[none yet]
