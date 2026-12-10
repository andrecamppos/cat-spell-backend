# Feature Research

**Domain:** Dating-app backend, admin moderation (milestone v2.3)
**Researched:** 2026-12-10
**Confidence:** MEDIUM. Codebase dependencies are HIGH (read directly). Industry behavior is MEDIUM: dating apps publish policy but not internals, so moderation-queue and sanction mechanics come from public help-center pages plus common practice. DSA applicability to this operator is LOW (jurisdiction unknown).

Scope: only NEW capability. Block, unmatch, report-a-user, photo upload, JWT auth, push/email seams and the shared-secret invite/waitlist endpoints already exist and are not re-researched.

## Feature Landscape

### Table Stakes (Admin and Operator Must Have These)

Missing any of these means the milestone goal ("moderate reported users and photos through separate admin accounts") is not met, or the app is exposed at store review or legal review.

| Feature | Why Expected | Complexity | Notes |
|---------|--------------|------------|-------|
| **A1. Separate admin accounts + login** | Milestone goal. Privileged identity must not share the user table, token audience or login path | MEDIUM | Own `admin_accounts` table, bcrypt, no public signup (bootstrap first admin from config or one-off command), disable flag, separate JWT issuer/audience so an app token can never open `/api/admin/**`. Reuse Bucket4j admin throttle. See Dependencies for the filter change |
| **A2. Migrate invite/waitlist admin endpoints off `X-Admin-Token`** | PROJECT.md says admin accounts replace the shared token. Two operator auth schemes is a security smell | MEDIUM | `AdminTokenFilter` and the `/api/admin` bypass in `JwtAuthenticationFilter` must be reworked. Existing tests that send the header need updating. Invite issue and waitlist convert become audited actions |
| **A3. Append-only admin audit log** | Every sanction must answer who, what, when, why. Also the evidence base for appeals and DSA-style statements of reasons | MEDIUM | `admin_audit_log(id, admin_id, action, target_type, target_id, reason, metadata jsonb, ip, created_at)`. Written in the SAME transaction as the action, so no action without a row. No update/delete code path. Log admin login success and failure |
| **A4. Audit log read endpoint** | A log nobody can query is not an audit trail | LOW | Filter by target user, admin, action, date range. Paginated. Doubles as the per-user "moderation history" panel |
| **R1. Report triage statuses** | Reports are currently write-only email. A queue needs state | LOW-MEDIUM | `OPEN -> IN_REVIEW -> RESOLVED`. Resolution enum: `NO_VIOLATION`, `WARNED`, `PHOTO_REMOVED`, `SUSPENDED`, `BANNED`. Plus `resolved_by`, `resolved_at`, free-text note. V21 backfill: all existing reports become `OPEN` |
| **R2. Report queue list** | Core triage UI data | MEDIUM | Oldest-first (FIFO) by default. Filter by status and category. Group or count by `reported_id`, because Phase 14 deliberately has no dedupe, so one bad actor yields many rows |
| **R3. Report detail view** | Admin cannot decide from `category + details` alone | MEDIUM | Reporter identity (visible to admins only), reported user's profile, all photos including removed, reports-against count, prior sanctions, block counts. Needs presigned GET URLs independent of moderation state |
| **R4. Claim a report (assign to self)** | Two admins must not double-handle or issue conflicting sanctions | LOW | `IN_REVIEW` plus `assigned_to`. Optimistic lock or conditional UPDATE, same atomic-claim style as the invite code |
| **R5. Resolve a report by linking the action taken** | Closes the loop and makes the audit trail navigable | LOW | Resolution references the sanction or photo removal it produced. Resolving one report offers to bulk-resolve other open reports on the same user |
| **P1. Photo review queue (post-moderation)** | Decided design. Photos stay visible, reviewed afterward | MEDIUM | A new `moderation_status` (`UNREVIEWED`, `APPROVED`, `REMOVED`) kept SEPARATE from the existing upload `status` (`PENDING`/`ACTIVE`). Queue = ACTIVE and UNREVIEWED, oldest first. Covers BOTH `user_photos` and `cat_photos` (two tables today) |
| **P2. Approve / remove photo with required reason** | The two review outcomes | MEDIUM | Approve is a cheap single-tap and bulk. Remove is soft (row and S3 object retained as evidence, hidden everywhere). Must hide every rendition (thumbnail, V25 medium) |
| **P3. Removed photo hidden on every read path** | Removal that still shows in the feed or presigned URLs is a no-op | MEDIUM-HIGH | Same lesson as v2.2 block: one predicate on all read paths (feed card, profile detail, cat detail, own-photo list for the owner as "removed"). Do not count removed photos toward the per-user upload cap, so the owner can replace |
| **S1. Suspend user (timed or indefinite, reason required)** | Decided action. Graduated response below a ban | MEDIUM | `ends_at` nullable. Server-validated presets or a bounded day count. Expiry by lazy comparison (`ends_at > now`), no scheduler needed. Indefinite = "hold pending review", lifted by an admin |
| **S2. Ban user (permanent, reason required)** | Decided action | MEDIUM | Soft state only. NEVER hard-delete: `reports.reported_id` is `ON DELETE CASCADE`, so deleting the user destroys the evidence and breaks the audit trail |
| **S3. Lift suspension / reinstate ban** | Moderators make mistakes; appeal reversals need a mechanism | LOW | Sets `lifted_at`, `lifted_by`, `lift_reason`. Audited. Model sanctions as an append-only `user_sanctions` history, not a boolean on `users` |
| **S4. Enforcement: sign-in and in-flight sessions** | A ban that leaves existing tokens working is not a ban | MEDIUM-HIGH | The access JWT is stateless and `JwtAuthenticationFilter` makes no DB call today. Need either a short-cached per-request status check (Caffeine, a few seconds) or very short access TTL. Also revoke refresh tokens (`revokeAllUserTokens` exists), block login and refresh with a structured `403 ACCOUNT_SUSPENDED` / `ACCOUNT_BANNED` carrying `until` and reason code, and close open STOMP sessions and reject new CONNECT |
| **S5. Enforcement: visibility to other users** | Suspended or banned users must vanish from discovery, detail, matches and chat | HIGH | Extend the single block predicate (`BlockService.isBlockedEitherWay` and the feed SQL) into an "unavailable" predicate. Counterparties see pretend-not-exist 404s, consistent with block. Matches and conversations are RETAINED but dormant, so they return after a suspension ends. Push and offline redelivery suppressed (the v2.2 G-18-1 reconnect gap is the cautionary precedent) |
| **S6. Ban-evasion guard at signup** | The point of a ban is that the person cannot trivially re-register | LOW-MEDIUM | Keep a normalized-email denylist (reuse the waitlist normalizer: trim, lowercase, strip `+suffix`). Check in register next to the age and invite gates. Keep the banned account row as the tombstone. Device or IP bans are out of scope |
| **S7. Stop notifications to sanctioned users** | Banned users still get pushes otherwise | LOW | Delete the user's device tokens on ban. Suppress push on suspension |
| **N1. Notify affected user with reason** | Decided. Also store-policy and DSA Article 17 style expectation: clear, specific reason | MEDIUM | Email via `EmailSender` is mandatory because a suspended or banned user cannot see in-app content. Push via `PushProvider` for photo removal and warnings. Async `AFTER_COMMIT`, a send failure never rolls back the sanction. Record delivery outcome on the action row |
| **N2. Reason is structured and mandatory** | Statement of reasons: type of restriction, ground, facts | LOW | Fixed `reason_code` enum aligned to community guidelines (extend the report categories) plus an optional admin note shown to the user. Server rejects any action without a reason. Never include reporter identity or reporter text |
| **N3. Notification states what happens and how to contest** | DSA Article 17 requires the restriction type, grounds and available redress. Tinder, Hinge and Bumble all point users to an appeal route | LOW | Minimum viable: the notification and the 403 body include `until` and a configured appeal contact (support email or URL). A built-in appeal workflow is a differentiator |
| **N4. Warn without restricting** | Tinder separates warning, content removal, suspension and ban. Lowest-cost rung of the ladder | LOW | A pure "notify with reason" action. It is already implied by "notify user with reason", so no new infrastructure beyond N1 |
| **U1. Admin user lookup** | Triage and appeals begin from "find this user" | LOW-MEDIUM | By id and by email. Returns profile, photos (all states), cats, sanction history, report counts |

### Differentiators (Competitive Advantage, Not Required For v2.3 Goal)

| Feature | Value Proposition | Complexity | Notes |
|---------|-------------------|------------|-------|
| **D1. In-product appeal workflow** | Tinder has an Appeal Center, Hinge an in-app process. Gives users redress and gives operators a defensible record | MEDIUM-HIGH | `appeals(sanction_id, status OPEN/UPHELD/OVERTURNED, user_note, decided_by)`. Hard part: a banned user cannot log in. Reuse the hashed single-use emailed-token pattern (v2.1) as an appeal link. Overturn calls S3 (lift). One appeal per sanction |
| **D2. Reporter feedback ("we reviewed your report")** | Closes the loop and encourages good-faith reporting | LOW-MEDIUM | Generic push or email on resolve. Never disclose the outcome details or the sanction. Needs a reporter-facing, privacy-safe template |
| **D3. Photo-level reports** | Phase 14 is user-level only. A "report this photo" action jumps the item into the review queue | MEDIUM | Optional `photo_id` on a report, or a separate `photo_reports`. Reported-photo items sort above `UNREVIEWED` items. Natural second step after P1 |
| **D4. Conversation evidence on harassment reports** | Harassment is mostly in chat. Without messages the admin is blind | MEDIUM | Admin may open ONLY the conversation between reporter and reported, tied to a report, with the access itself audit-logged (A3). Privacy-sensitive, so make it explicit and scoped. Likely the first request after launch |
| **D5. Admin MFA (TOTP)** | Admin accounts are the highest-value target | MEDIUM-HIGH | Strongly recommended before public launch but separable from the first admin release. Pair with short admin token TTL |
| **D6. Role split (moderator vs super-admin)** | Limit who can ban, who can manage admins | MEDIUM | A single enum on `admin_accounts`, not an RBAC engine. Defer until there is more than one operator |
| **D7. Read-access audit for sensitive views** | Proves admins only viewed data when justified | LOW-MEDIUM | Log "viewed user detail" and "viewed conversation". Natural extension of A3 |
| **D8. Prior-action context and soft escalation hint** | Shows "2 prior warnings, 1 suspension" so admins escalate consistently without auto-banning | LOW | Falls out of the `user_sanctions` history for free. Display only, no automation |
| **D9. Photo screening seam (`PhotoScreener`)** | Mirrors the `EmailSender` and `PushProvider` seams. A no-op default now, so a vendor classifier (such as Rekognition) can later pre-sort the queue | LOW (seam only) | Sorts the queue by risk score, never auto-removes in v2.3 |
| **D10. New-report operator alert** | Keep the Phase 14 email as a ping that points at the queue | LOW | Already exists. Keep it, add a link or count. Do not remove it |

### Anti-Features (Commonly Requested, Often Problematic)

| Feature | Why Requested | Why Problematic | Alternative |
|---------|---------------|-----------------|-------------|
| Auto-suspend or ban after N reports | "Scales moderation" | Revenge and brigade reporting is a documented problem on Tinder and Hinge. Phase 14 has no dedupe, so counts are trivially inflated | Surface the count in the queue (R2) and let a human decide |
| Pre-approval gate for new photos | Seems safer | Explicitly rejected in the design. Hurts onboarding and needs a pending state in discovery | Post-moderation queue (P1) |
| Shadowban (user thinks they are active) | Avoids confrontation with bad actors | Deceptive, hard to test, conflicts with statement-of-reasons transparency, and generates confused support load | Explicit suspension with a clear reason (S1, N1) |
| Hard-delete banned users | "Clean" and GDPR-minded | Cascades delete the reports and evidence, and breaks audit foreign keys and the evasion tombstone | Soft ban, retain minimal data under a documented retention window |
| Auto-removal by AI classifier | Cheaper than humans | False positives with no appeal path, an extra vendor and cost, and cat photos are not the main risk | Seam only (D9), human-in-the-loop |
| Admin impersonation ("log in as user") | Easy debugging | Large privacy and abuse surface, hard to audit | Read-only user detail view (U1) with audited reads (D7) |
| Admin web UI in this repo | Operators want a panel | Backend-only repo by constraint | Ship a clean, documented admin REST API (OpenAPI) for a separate panel |
| Device-fingerprint or IP bans | Strong ban-evasion story | No device-identity data collected, proxies and CGNAT cause collateral bans, and privacy cost | Email denylist (S6) now. Revisit with real evasion data |
| Two-admin approval for every ban (four-eyes) | Looks rigorous | Overkill for a one-or-few operator team, and slows safety response | Audit log plus lift capability (A3, S3) |
| Real-time moderation dashboard over WebSocket | Feels modern | Polling the queue is enough at this volume | Paginated queue endpoints |
| Show the reported user who reported them | "Transparency" | Safety risk of retaliation. Violates the v2.2 decision that reporter identity is never exposed | Reasons only, never reporter details (N2) |

## Feature Dependencies

```
A1 Admin accounts + login
    +--requires--> A3 Audit log (every admin action writes a row)
    +--enables---> A2 Migrate invite/waitlist endpoints off X-Admin-Token
    +--enables---> R*, P*, S*, U1 (all admin endpoints need an admin principal)

R1 Report statuses --requires--> R2 queue --requires--> R3 detail --requires--> U1 user lookup
R4 Claim --enhances--> R1
R5 Resolve-with-action --requires--> (S1 | S2 | P2 | N4)

P1 Photo queue --requires--> moderation_status columns on user_photos + cat_photos
P2 Remove --requires--> P3 hide-on-all-read-paths
P2 Remove --requires--> N1 notification

S1/S2 Sanction --requires--> user_sanctions table
S1/S2 --requires--> S4 enforcement (JWT filter status check, refresh revoke, STOMP close)
S1/S2 --requires--> S5 visibility (extend block predicate across feed/detail/match/chat)
S2 Ban --requires--> S6 evasion denylist + S7 device-token cleanup
S1/S2/S3 --requires--> N1 + N2 notification with mandatory reason
S3 Lift --requires--> sanction history (append-only)

D1 Appeals --requires--> S1/S2 + N3 + emailed single-use token (v2.1 pattern)
D3 Photo reports --enhances--> P1
D4 Conversation evidence --requires--> R3 + D7 read audit
D5 MFA --enhances--> A1
D8 Prior-action context --requires--> user_sanctions history
```

### Dependency Notes

- **S4 is the highest-risk dependency on existing code.** `JwtAuthenticationFilter` validates the signature only and builds an authentication with no authorities and no DB read, so a banned user keeps working until the access token expires. The fix is either a cached status lookup in the filter or a very short access TTL. This touches every authenticated request and must be load-checked.
- **S5 reuses the v2.2 pattern.** One predicate on every read and send path worked for blocks. Extend it to "unavailable" instead of adding per-endpoint checks. Feed SQL, profile detail, cat detail, swipe or match lookup, chat open and send, conversation list, and reconnect redelivery are all enforcement points.
- **P1 and P3 span two photo tables.** `user_photos` and `cat_photos` each have their own service (`PhotoService`, `CatPhotoService`). The review queue needs a union or a shared abstraction. Only `status = 'ACTIVE'` photos are served today, so `REMOVED` should be modeled as a distinct moderation field rather than overloading `status`, which drives upload lifecycle and the pending-expiry sweep.
- **A2 touches the JWT filter bypass.** `shouldNotFilter` skips `/api/admin/**` entirely and `AdminTokenFilter` guards it. Admin JWT auth must replace this without letting a stale Bearer header 401 the operator, and without letting a regular user token authenticate as admin (separate issuer/audience).
- **N1 reuses existing seams.** `EmailSender` (the no-op logging default, so tests need a capturing fake), `PushProvider`, and the async `AFTER_COMMIT` listener pattern. Delivery failure must not roll back the sanction (matches the Phase 14 report-email precedent).
- **S2 conflicts with hard delete.** FK cascades on `reports` and `blocks` are incompatible with a ban that must preserve evidence.
- **R1 backfill.** Existing report rows default to `OPEN`. The migration must not mark historical reports as resolved.

## Expected Behavior Reference (What The Industry Does)

**Report triage.** Statuses are open, in review, resolved (with outcome), often also "dismissed or no violation". Queues are FIFO, filterable by category, with multiple reports grouped under the reported entity. Admin sees the report body, the target's profile and history, and picks an action. Reporter identity is visible to staff only. MEDIUM confidence (general practice, not published by dating apps).

**Photo review.** Post-moderation: content is live, a queue of recently added or reported items is reviewed, outcomes are approve or remove with a reason, and removal triggers a notice to the owner. Tinder documents "content removal" as an action that ships with a warning. MEDIUM.

**Suspend vs ban.** Both end access immediately. Suspension is temporary: Tinder states a suspended account is reinstated automatically unless more violations occur. A ban is permanent, and Bumble says banned users cannot return except through a special appeal to safety support. Hinge offers in-app appeals for terms-based bans. Tinder's Appeal Center can reverse a ban, or reverse a warning so it does not count toward a future ban. Common practice is a graduated ladder (warning, content removal, suspension, ban). MEDIUM, from help-center pages.

**Sanction visibility.** A restricted user is hidden from other users' discovery and chats. The user sees a blocking screen with reason and, for suspensions, the end date. Practice is to retain match and chat data rather than delete it, which also lets a reinstated user resume. MEDIUM (common practice, not documented in detail by vendors).

**User notification.** Email is the reliable channel, since the user is locked out of the app. Content is the restriction type, the ground, the facts, and how to appeal. This lines up with DSA Article 17 statement-of-reasons content, per the European Commission FAQ. Tinder, Hinge and Bumble all route users to an appeal. DSA applicability to this operator is unconfirmed: from memory, Article 17 reaches all hosting providers, while the internal complaint-handling duty (Article 20) is lifted for micro and small enterprises. This was not verified in this research. LOW to MEDIUM.

**Audit trail.** Standard for privileged tooling: append-only, actor, action, target, reason, timestamp, written atomically with the action. MEDIUM-HIGH (standard security practice).

**Store review.** Apple guideline 1.2 requires reporting, blocking and "timely responses" to concerns plus published contact info. A working triage queue is what makes "timely" provable, since no numeric deadline is defined. Google Play also expects in-app blocking for 1:1 UGC. MEDIUM-HIGH.

## MVP Definition

### Launch With (v2.3)

- [ ] A1 + A3 + A4 Admin accounts, login, audit log and viewer: foundation, everything depends on it
- [ ] A2 Move invite/waitlist admin endpoints onto admin auth: stated milestone goal, retires the shared secret
- [ ] R1-R5 + U1 Report queue, detail, claim, resolve-with-action, user lookup
- [ ] P1-P3 Post-moderation photo queue, approve or remove, hidden everywhere
- [ ] S1-S7 Suspend, ban, lift, enforcement on tokens, visibility, signup and push
- [ ] N1-N4 Mandatory structured reason, email plus push notification, appeal contact info, warn action

### Add After Validation (v2.3.x)

- [ ] D2 Reporter feedback: once reports flow
- [ ] D3 Photo-level reports: once photo review shows what users flag
- [ ] D7 + D8 Read-access audit and prior-action context: cheap once the history exists
- [ ] D5 Admin MFA: before opening to more than one or two operators

### Future Consideration (v2.4+)

- [ ] D1 Appeal workflow: promote earlier if the app serves EU users or a store flags redress
- [ ] D4 Conversation evidence on reports: needs a privacy review
- [ ] D6 Role split
- [ ] D9 Photo screening seam and a vendor classifier

## Feature Prioritization Matrix

| Feature | User Value | Implementation Cost | Priority |
|---------|------------|---------------------|----------|
| A1 Admin accounts and login | HIGH | MEDIUM | P1 |
| A3 Audit log | HIGH | MEDIUM | P1 |
| A2 Migrate token endpoints | MEDIUM | MEDIUM | P1 |
| R1-R5 Report triage | HIGH | MEDIUM | P1 |
| P1-P3 Photo review and hide | HIGH | MEDIUM-HIGH | P1 |
| S1-S3 Suspend, ban, lift | HIGH | MEDIUM | P1 |
| S4 Token and session enforcement | HIGH | MEDIUM-HIGH | P1 |
| S5 Visibility enforcement | HIGH | HIGH | P1 |
| S6 + S7 Evasion guard, device cleanup | MEDIUM | LOW-MEDIUM | P1 |
| N1-N4 Notifications with reason | HIGH | MEDIUM | P1 |
| U1 User lookup | HIGH | LOW-MEDIUM | P1 |
| D2 Reporter feedback | MEDIUM | LOW-MEDIUM | P2 |
| D3 Photo-level reports | MEDIUM | MEDIUM | P2 |
| D5 Admin MFA | HIGH | MEDIUM-HIGH | P2 |
| D7, D8 Read audit, history context | MEDIUM | LOW | P2 |
| D1 Appeal workflow | MEDIUM-HIGH | MEDIUM-HIGH | P2 (P1 if EU) |
| D4 Conversation evidence | MEDIUM | MEDIUM | P3 |
| D6 Role split, D9 screener | LOW | MEDIUM / LOW | P3 |

**Priority key:** P1 must have for the milestone. P2 should have, add when possible. P3 future.

## Competitor Feature Analysis

| Feature | Tinder | Hinge | Bumble | Our Approach |
|---------|--------|-------|--------|--------------|
| Enforcement ladder | Warning, content removal, suspension, ban | Ban, some warnings | Ban | Warn, photo removal, timed suspension, ban |
| Suspension | Temporary, auto-reinstated absent further violations | Not clearly documented | Not clearly documented | `ends_at` with lazy expiry, reinstatement on expiry |
| Appeals | In-app Appeal Center, can reverse a ban or a warning | In-app process (public statements conflict) | Contact safety support | Appeal contact in the notice (MVP), emailed-token workflow later (D1) |
| Banned users return | Via appeal only | Via appeal only | Special appeal only | Email denylist plus tombstone, lift for overturns |
| Evasion handling | Account, IP, device identifiers reported | Not documented | Not documented | Email only, skip device or IP |
| Reasons shown to user | Warning and removal notices | Limited, with user complaints of unexplained bans | Limited | Mandatory structured reason on every action |

Unexplained bans are the standard user complaint (Hinge petition, press reports). Mandatory reason plus appeal contact is the cheap way to avoid being the next example. Press and petition sources are advocacy or secondary, so treat as LOW for facts and MEDIUM for the pattern.

## Sources

- Tinder, [Appealing a violation: ban, suspension, warning, content removal](https://www.help.tinder.com/hc/en-us/articles/22257807219853-Appealing-a-violation-ban-warning-content-removal) (MEDIUM, official help center)
- Tinder, [Appeals](https://policies.tinder.com/community/trust-and-safety/appeals) and [Remediation](https://policies.tinder.com/community/trust-and-safety/remediation) (MEDIUM)
- Hinge, [How can I appeal my ban](https://help.hinge.co/hc/en-us/articles/360061998734-How-can-I-appeal-my-ban) (MEDIUM, official)
- Bumble, [Disputes: content removal and blocks](https://bumble.com/help/bumble-disputes-content-removal-blocks) (MEDIUM, thin)
- Stylist, [How revenge reporting is punishing women on dating apps](https://stylist.co.uk/relationships/dating-love/dating-app-ban/481309) (LOW, secondary, supports the auto-ban anti-feature)
- Jezebel, [Dating apps ban users with no explanation](https://jezebel.com/dating-apps-tinder-hinge-ban-users-no-explanation-1848438858) (LOW, 2021)
- European Commission, [DSA Transparency Database FAQ](https://digital-strategy.ec.europa.eu/en/faqs/dsa-transparency-database-questions-and-answers) (MEDIUM-HIGH, Article 17 statement of reasons)
- PwC, [DSA Article 21 redress](https://www.pwc.com/us/en/industries/tmt/library/trust-and-safety-outlook/revolutionizing-redress-article-21.html) (MEDIUM)
- Apple, [App Review Guidelines, 1.2 User-Generated Content](https://developer.apple.com/app-store/review/guidelines/) (HIGH for the requirement, "timely" is undefined)
- Google Play, [User Generated Content policy](https://support.google.com/googleplay/android-developer/answer/9876937) (MEDIUM)
- Codebase (HIGH): `.planning/PROJECT.md`, `.planning/notes/admin-moderation-design.md`, `V21__create_reports_table.sql`, `V5__create_user_photos.sql`, `JwtAuthenticationFilter.kt`, `BlockService.kt`, `PhotoService.kt`, `AuthService.kt` (`revokeAllUserTokens`)

## Open Questions For Roadmap

- **Jurisdiction.** If EU users are served, promote D1 (appeals) and treat N2 and N3 as legally required. Needs an owner decision.
- **Is a photo required for discovery?** If removing a user's only photo should also drop them from the feed, S5 needs a rule for that.
- **S4 strategy.** Cached per-request status check versus short access TTL. Needs a measured decision in phase research. What is the current `jwt.access-token-expiry`? It was not visible in the checked-in config.
- **CSAM or illegal-content duty.** Removal is soft so evidence is retained, but any mandatory reporting obligation to authorities is out of this research and should be raised with the owner.
- **Retention window** for removed photos in S3 and for banned-account tombstones.
