---
phase: 19-admin-identity-audit
plan: 02
subsystem: auth
tags: [totp, rfc6238, aes-gcm, bcrypt, kotlin, spring-security-crypto, commons-codec]

requires:
  - phase: 19-admin-identity-audit
    provides: "Plan 19-01 admin identity schema and audit writer (no code dependency; secrets stored by later plans)"
provides:
  - "TotpService: RFC 6238 HMAC-SHA1 TOTP, +-1 step matchingStep (highest step wins), Base32 secret, otpauth URI"
  - "TotpSecretCipher: AES-256-GCM encryption of the TOTP secret as Base64 text, fail-fast 32-byte key validation"
  - "AdminPasswordService: BCrypt 12, 72-byte-safe matches, dummyMatches, new-password policy (MIN_LENGTH 12, MAX_BYTES 72)"
  - "Explicit BOM-managed commons-codec dependency"
affects: [19-04, 19-09, 19-10, 19-11, 19-12]

requirements-completed: [ADM-10]

actuals:
  tokens: 4800
  tasks: 3
  commits: 6
plan_head_before: ffc6fc1c026b33bf11a4166f0a69c2c0f87e0856
plan_head_after: a3f53bd2fdcf9926e249a30a40173074ed7081cf

tech-stack:
  added: ["commons-codec (explicit declaration; already resolved transitively, BOM-managed)"]
  patterns:
    - "Spring-free security primitives; beans are registered by a later plan so no existing context can break"
    - "Fixed exception messages that never interpolate secrets, keys, codes or passwords"
    - "Integer-only TOTP truncation (Long power-of-ten table, no floating point)"

key-files:
  created:
    - src/main/kotlin/com/catspell/api/admin/auth/TotpService.kt
    - src/main/kotlin/com/catspell/api/admin/auth/TotpSecretCipher.kt
    - src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordService.kt
    - src/test/kotlin/com/catspell/api/admin/TotpServiceTest.kt
    - src/test/kotlin/com/catspell/api/admin/TotpSecretCipherTest.kt
    - src/test/kotlin/com/catspell/api/admin/AdminPasswordServiceTest.kt
  modified:
    - build.gradle.kts

key-decisions:
  - "TOTP hand-rolled on javax.crypto.Mac (no third-party OTP library); matchingStep checks now+1, now, now-1 and returns the highest match for the caller's replay guard"
  - "TOTP secret at rest uses AesBytesEncryptor GCM (AesGcmBytesEncryptor does not exist); no AAD, ciphertext swap between rows is an accepted residual"
  - "AdminPasswordService keeps a private BCryptPasswordEncoder(12) and is not a PasswordEncoder bean, to avoid breaking AuthService by-type injection"

patterns-established:
  - "TDD per task: failing test commit, then feat commit"

duration: 12 min
completed: 2026-12-10
status: complete
---

# Phase 19 Plan 02: Admin security primitives Summary

**RFC 6238 TOTP (verified against all six SHA-1 vectors), AES-256-GCM secret-at-rest cipher and BCrypt-12 admin password service as Spring-free classes with 21 unit tests.**

## Accomplishments

- `TotpService` reproduces the six RFC 6238 8-digit vectors, produces 6-digit codes with leading zeros, accepts only steps now-1..now+1, steps at exactly the 30 second boundary, rejects anything that is not six ASCII digits (including Arabic-Indic digits) before computing any HMAC, compares in constant time and builds an otpauth URI that uses `%20` and never `+`.
- `TotpSecretCipher` round-trips secrets, randomizes ciphertext per call, throws on tampering or a wrong key, and fails fast on a non-32-byte or invalid Base64 key with a fixed message that never echoes the key.
- `AdminPasswordService` hashes with BCrypt 12, returns false (never throws) for passwords over 72 bytes, burns one real BCrypt comparison in `dummyMatches`, and enforces the 12-character / 72-byte policy by code points and UTF-8 bytes.

## Task Commits

1. Task 1 (tracer): RED `a1db53a`, GREEN `b667e15` (TotpService + commons-codec)
2. Task 2: RED `d5bd906`, GREEN `71c9e9d` (TotpSecretCipher)
3. Task 3: RED `404b311`, GREEN `a3f53bd` (AdminPasswordService)

Tracer verified end-to-end (`./gradlew test --tests "*TotpServiceTest"` green, 8 tests) before expansion.

## Verification

- `TotpServiceTest` 8/8, `TotpSecretCipherTest` 7/7, `AdminPasswordServiceTest` 6/6 pass together; `./gradlew compileKotlin` succeeds.
- Acceptance greps: `commons-codec:commons-codec` 1, `isEqual` 1, `HmacSHA1` 1, `CipherAlgorithm.GCM` 1, `BCryptPasswordEncoder(12)` 1, `@Component|@Service|@Bean` 0.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Nullable BCrypt encode result**
- **Found during:** Task 3 (GREEN compile)
- **Issue:** `BCryptPasswordEncoder.encode` returns `String?` in Kotlin, so the `dummyHash` initializer did not compile.
- **Fix:** wrapped in `requireNotNull`.
- **Files modified:** src/main/kotlin/com/catspell/api/admin/auth/AdminPasswordService.kt
- **Commit:** a3f53bd

**Total deviations:** 1 auto-fixed (1 bug). **Impact:** none on behavior or scope.

## Issues Encountered

None.

## Known Stubs

None.

## Threat Flags

None. All new surface is in-process primitives; no endpoints, auth paths or schema introduced.

## Flagged assumption carried forward

A device whose clock drifts more than one 30-second step cannot log in until another admin resets TOTP (D-03; no drift compensation).

## Next Phase Readiness

Ready for plan 19-03 / 19-04, which wire these classes as beans (TotpSecretCipher from `app.admin.totp-encryption-key`).

## Self-Check: PASSED

All six created files and build.gradle.kts change exist; commits a1db53a, b667e15, d5bd906, 71c9e9d, 404b311, a3f53bd are ancestors of HEAD.
