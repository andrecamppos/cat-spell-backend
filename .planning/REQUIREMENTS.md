# Requirements: Cat Spell Backend — Milestone v2.3 Admin Moderation

**Defined:** 2026-12-10
**Core Value:** Cat-preferred discovery — cat cards for cat owners, human cards for cat lovers without cats.

## v2.3 Requirements

### Admin Identity (ADM)

- [x] **ADM-01**: Admins authenticate with credentials separate from app users: own table, own JWT key, issuer and audience. An app JWT is rejected on admin routes and an admin JWT on user routes.
- [x] **ADM-08**: First admin is bootstrapped idempotently from environment variables. Admin login is rate-limited and locks out after repeated failures.
- [x] **ADM-09**: Admin session is a 15-minute access token plus a rotating hashed refresh token with an 8-hour absolute cap. Disabling an admin takes effect on their next request.
- [x] **ADM-10**: Admin login requires TOTP as a second step. Codes are replay-protected and the secret is encrypted at rest.
- [x] **ADM-11**: The legacy `X-Admin-Token` is retired. The invite and waitlist admin endpoints move to admin JWT auth at the same URLs.
- [x] **ADM-12**: Every admin mutation and every admin login (success or failure) writes an append-only audit row in the same transaction. A mandatory reason is required on actions.
- [x] **ADM-13**: Admin can list and filter the audit log.

### Sanctions (SANC)

- [x] **SANC-01**: Admin can suspend a user for a finite period, ban a user permanently, and lift either. Sanctions are stored append-only in `user_sanctions` and never hard-deleted.
- [x] **SANC-02**: A sanctioned user cannot log in or refresh; they get `403 ACCOUNT_SUSPENDED` or `ACCOUNT_BANNED` with end date and reason code. All their refresh tokens are revoked at sanction time.
- [x] **SANC-03**: A sanctioned user's existing access token and live STOMP session stop working promptly, via a cached per-request gate and SEND/SUBSCRIBE gating.
- [x] **SANC-04**: A sanctioned user disappears from discovery, profile detail, swipes, chat, match lists and reconnect redelivery, with pretend-not-exist 404s through one `InteractionPolicy`. Match and message pushes to them are skipped.
- [x] **SANC-05**: Banning a user ends their active matches. Suspension keeps matches dormant and restores them when it ends.
- [x] **SANC-06**: A banned email cannot re-register.
- [x] **SANC-07**: Admin can warn a user (notice plus audit entry, no access change).

### Reports Triage (RPT)

- [x] **ADM-03**: Admin can list reports grouped by reported user and filter by status (`OPEN`, `IN_REVIEW`, `RESOLVED`). Legacy reports become `OPEN`.
- [x] **RPT-02**: Admin can claim a report atomically so two admins cannot take the same item. Resolving a report records the action taken.
- [x] **RPT-03**: Admin can dismiss or bulk-resolve reports. The reporter's identity is shown to admins only as an audited reveal.
- [x] **ADM-07**: A user can report a specific photo (user or cat), feeding the same queue.

### Photo Moderation (PHOTO)

- [x] **ADM-02**: Admin can list the photo review queue across user and cat photos. Photos stay visible immediately, reported photos come first, and queue depth is exposed as a metric.
- [x] **PHOTO-02**: Admin can approve a photo. Legacy photos are seeded as approved so deploy does not flood the queue.
- [x] **ADM-04**: Admin can remove a photo. It is hidden everywhere, including all renditions. The three S3 objects are copied to a private quarantine and the public keys deleted after commit, with retries.
- [x] **PHOTO-04**: A removed photo does not count toward the upload cap.

### Notices (NOTE)

- [x] **ADM-06**: The affected user gets an email, plus push where tokens exist, for photo removal, warning, suspension or ban. It states the reason and how to contest it, and never reveals the reporter.
- [x] **NOTE-02**: Notices send asynchronously after commit. A send failure never rolls back the sanction.

## Future Requirements

- Appeals workflow (promote if EU users are served)
- Reporter feedback, read-audit, conversation evidence on reports
- Role split (moderator/admin), photo screener seam
- Retention job and report anonymization (FK `SET NULL`)
- Active backlog: compatibility scoring, member referral invites, typing/read receipts, notification toggles, direct APNs, DOB self-service, production proxy check

## Out of Scope

| Feature | Reason |
|---------|--------|
| Auto-ban after N reports | Revenge-reporting abuse |
| Pre-approval photo gate | Decision: photos visible immediately, reviewed afterward |
| Shadowban | Opaque to users, conflicts with mandatory reason notices |
| Hard-delete of banned users | Destroys report evidence (`reports` FK cascade) |
| AI auto-removal | Needs human review in v2.3 |
| Admin impersonation, device/IP bans, four-eyes approval | Not needed at this scale |
| Admin UI in this repo | Backend API only |

## Traceability

| Requirement | Phase | Status |
|-------------|-------|--------|
| ADM-01 | Phase 19 | Complete |
| ADM-08 | Phase 19 | Complete |
| ADM-09 | Phase 19 | Complete |
| ADM-10 | Phase 19 | Complete |
| ADM-11 | Phase 19 | Complete |
| ADM-12 | Phase 19 | Complete |
| ADM-13 | Phase 19 | Complete |
| SANC-02 | Phase 20 | Complete |
| SANC-03 | Phase 20 | Complete |
| SANC-04 | Phase 20 | Complete |
| SANC-05 | Phase 20 | Complete |
| SANC-06 | Phase 20 | Complete |
| SANC-01 | Phase 21 | Complete |
| SANC-07 | Phase 21 | Complete |
| ADM-04 | Phase 21 | Complete |
| PHOTO-04 | Phase 21 | Complete |
| ADM-06 | Phase 21 | Complete |
| NOTE-02 | Phase 21 | Complete |
| ADM-03 | Phase 22 | Complete |
| RPT-02 | Phase 22 | Complete |
| RPT-03 | Phase 22 | Complete |
| ADM-07 | Phase 22 | Complete |
| ADM-02 | Phase 23 | Complete |
| PHOTO-02 | Phase 23 | Complete |

**Coverage:** 24/24 v2.3 requirements mapped, 0 unmapped, 0 duplicated.

---
*Requirements defined: 2026-12-10*
*Traceability updated: 2026-12-10 after roadmap creation (Phases 19-23)*
