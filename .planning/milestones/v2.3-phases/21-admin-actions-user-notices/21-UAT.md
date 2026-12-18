---
status: complete
phase: 21-admin-actions-user-notices
source: 21-01-SUMMARY.md, 21-02-SUMMARY.md, 21-03-SUMMARY.md, 21-04-SUMMARY.md, 21-05-SUMMARY.md, 21-06-SUMMARY.md
started: 2026-12-13T22:16:56Z
updated: 2026-12-14T10:03:21.472Z
---

## Current Test

[testing complete]

## Tests

### 1. Cold Start Smoke Test
expected: Kill any running app. `podman compose down -v`, `podman compose up -d`, then `./gradlew bootRun` (dev profile, MODERATION_APPEAL_EMAIL and S3_QUARANTINE_BUCKET set). Flyway applies V29, the quarantine bucket is created, app boots without errors and a basic request answers.
result: pass
note: verified by Claude on a wiped DB: V29 applied (29 migrations), quarantine bucket created, /actuator/health UP, admin warn route answers 401. First boot failed until MODERATION_APPEAL_EMAIL was set (fail-fast by design).

### 2. Quarantine retention and illegal-content policy is decided/documented (D6, plan 05)
expected: docs/CONFIGURATION.md states retention of quarantined originals as an explicit open owner decision. Confirm you acknowledge it is open (retention period, purge, child-safety reporting) and whether it must be decided before launch or deferred.
result: pass

### 3. docs/API.md wording for removed photos and Moderation notices (D5, plan 06)
expected: Read the User Photos / Cat Photos removed-photo behavior and the Moderation notices section in docs/API.md: hidden removed photos, 404 on owner delete, position gaps, caps, four notice kinds, email contents, moderation_notice push payload, best effort, no in-app appeal. Wording is clear and complete.
result: pass

### 4. [21-01/D1] Admin warn route appends one user_warnings row and one USER_WARNED audit row in one transaction, access unchanged, no sanction row
expected: Admin warn route appends one user_warnings row and one USER_WARNED audit row in one transaction, access unchanged, no sanction row
result: pass
source: automated
coverage_id: 21-01-D1

### 5. [21-01/D2] Rejection paths (validation, unknown user, auth), repeat and sanctioned-user warnings, principal-only admin id leave the expected rows
expected: Rejection paths (validation, unknown user, auth), repeat and sanctioned-user warnings, principal-only admin id leave the expected rows
result: pass
source: automated
coverage_id: 21-01-D2

### 6. [21-01/D3] V29 applies on a pristine PostgreSQL under ddl-auto=validate with FK, SET NULL and partial index semantics
expected: V29 applies on a pristine PostgreSQL under ddl-auto=validate with FK, SET NULL and partial index semantics
result: pass
source: automated
coverage_id: 21-01-D3

### 7. [21-01/D4] Audit coverage table entry and route, schema and audit action documentation drift guards
expected: Audit coverage table entry and route, schema and audit action documentation drift guards
result: pass
source: automated
coverage_id: 21-01-D4

### 8. [21-02/D1] Warn commits, then the user's account email receives exactly one fixed-subject notice with escaped reason, reference id and appeal address
expected: Warn commits, then the user's account email receives exactly one fixed-subject notice with escaped reason, reference id and appeal address
result: pass
source: automated
coverage_id: 21-02-D1

### 9. [21-02/D2] Push to every active device token with type moderation_notice, label and appeal address but no free text, delivered to suspended and banned users while match and message pushes stay suppressed
expected: Push to every active device token with type moderation_notice, label and appeal address but no free text, delivered to suspended and banned users while match and message pushes stay suppressed
result: pass
source: automated
coverage_id: 21-02-D2

### 10. [21-02/D3] Email failure, push failure or both leave the warn 200 with warning and audit rows; no cross-channel skip; notice sent only after commit; rejected requests send nothing
expected: Email failure, push failure or both leave the warn 200 with warning and audit rows; no cross-channel skip; notice sent only after commit; rejected requests send nothing
result: pass
source: automated
coverage_id: 21-02-D3

### 11. [21-02/D4] A real report against the user leaks no reporter id, reporter email, report id or report details into subject, html, text or push
expected: A real report against the user leaks no reporter id, reporter email, report id or report details into subject, html, text or push
result: pass
source: automated
coverage_id: 21-02-D4

### 12. [21-02/D5] Renderer escaping, fixed subjects against header injection, no URL, all four kinds, push composer without free text
expected: Renderer escaping, fixed subjects against header injection, no URL, all four kinds, push composer without free text
result: pass
source: automated
coverage_id: 21-02-D5

### 13. [21-02/D6] Application refuses to start when app.moderation.appeal-email is blank, malformed or absent, without echoing the value
expected: Application refuses to start when app.moderation.appeal-email is blank, malformed or absent, without echoing the value
result: pass
source: automated
coverage_id: 21-02-D6

### 14. [21-03/D1] Suspend writes one SUSPENSION row ending at clock plus N days, locks the user out, revokes refresh tokens, writes USER_SUSPENDED in the same transaction and emails the notice with label, reason, end instant and appeal address
expected: Suspend writes one SUSPENSION row ending at clock plus N days, locks the user out, revokes refresh tokens, writes USER_SUSPENDED in the same transaction and emails the notice with label, reason, end instant and appeal address
result: pass
source: automated
coverage_id: 21-03-D1

### 15. [21-03/D2] Duration bounds 1 and 365 accepted; 0, -1, 366, int max, missing, null, string and long overflow are 400 with no rows and no notice; reason and reasonCode validation; unknown user 404; 401 without admin token or with an app-user token; stacking
expected: Duration bounds 1 and 365 accepted; 0, -1, 366, int max, missing, null, string and long overflow are 400 with no rows and no notice; reason and reasonCode validation; unknown user 404; 401 without admin token or with an app-user token; stacking
result: pass
source: automated
coverage_id: 21-03-D2

### 16. [21-03/D3] Ban writes one BAN row, ends matches, denylists the email, revokes tokens, audits and notifies; repeat ban is a silent 200 applied=false; ban on a suspended user keeps both rows; two concurrent bans collapse to one row, one audit row, one notice; suspending a banned user is 409 USER_ALREADY_BANNED with no trace
expected: Ban writes one BAN row, ends matches, denylists the email, revokes tokens, audits and notifies; repeat ban is a silent 200 applied=false; ban on a suspended user keeps both rows; two concurrent bans collapse to one row, one audit row, one notice; suspending a banned user is 409 USER_ALREADY_BANNED with no trace
result: pass
source: automated
coverage_id: 21-03-D3

### 17. [21-03/D4] Lift lifts all open sanctions with the principal's id, audits once with the reason, restores the old access token, sends no email or push; second lift and lift of a clean user are silent 200 no-ops; ban-ended matches stay ended
expected: Lift lifts all open sanctions with the principal's id, audits once with the reason, restores the old access token, sends no email or push; second lift and lift of a clean user are silent 200 no-ops; ban-ended matches stay ended
result: pass
source: automated
coverage_id: 21-03-D4

### 18. [21-03/D5] Body adminId and liftedBy ignored; stored and audited admin ids come from the principal
expected: Body adminId and liftedBy ignored; stored and audited admin ids come from the principal
result: pass
source: automated
coverage_id: 21-03-D5

### 19. [21-03/D6] Audit coverage equality guard covers the three routes (lift seeded with an open suspension); route, schema and audit action docs match the code; stale docs sentences corrected
expected: Audit coverage equality guard covers the three routes (lift seeded with an open suspension); route, schema and audit action docs match the code; stale docs sentences corrected
result: pass
source: automated
coverage_id: 21-03-D6

### 20. [21-04/D1] Admin removes an ACTIVE user photo: row REMOVED with clock instant, admin id, reason code, reason and quarantine PENDING; keys and display_order unchanged; one PHOTO_REMOVED audit row; owner emailed once with label, reason, photo id and appeal address and keeps API access
expected: Admin removes an ACTIVE user photo: row REMOVED with clock instant, admin id, reason code, reason and quarantine PENDING; keys and display_order unchanged; one PHOTO_REMOVED audit row; owner emailed once with label, reason, photo id and appeal address and keeps API access
result: pass
source: automated
coverage_id: 21-04-D1

### 21. [21-04/D2] Cat photo removal with the same columns, audit target CAT_PHOTO naming the owner user, and the notice sent to the cat's owner only
expected: Cat photo removal with the same columns, audit target CAT_PHOTO naming the owner user, and the notice sent to the cat's owner only
result: pass
source: automated
coverage_id: 21-04-D2

### 22. [21-04/D3] PENDING user and cat photos are 409 PHOTO_NOT_ACTIVE; a repeat removal is a 200 applied=false with the row byte-identical, one audit row and one notice; 404 for unknown and cross-type ids; 400 for bad type, bad UUID, bad reason and reasonCode; 401 without a token and with an app-user token
expected: PENDING user and cat photos are 409 PHOTO_NOT_ACTIVE; a repeat removal is a 200 applied=false with the row byte-identical, one audit row and one notice; 404 for unknown and cross-type ids; 400 for bad type, bad UUID, bad reason and reasonCode; 401 without a token and with an app-user token
result: pass
source: automated
coverage_id: 21-04-D3

### 23. [21-04/D4] Banned owner still receives the notice and no sanction changes; middle-photo removal leaves positions 0 and 2; two concurrent removals give one applied, one audit row, one notice; body adminId ignored
expected: Banned owner still receives the notice and no sanction changes; middle-photo removal leaves positions 0 and 2; two concurrent removals give one applied, one audit row, one notice; body adminId ignored
result: pass
source: automated
coverage_id: 21-04-D4

### 24. [21-04/D5] Audit coverage equality guard covers the removal route; route, schema, parameter and audit action docs match the code
expected: Audit coverage equality guard covers the removal route; route, schema, parameter and audit action docs match the code
result: pass
source: automated
coverage_id: 21-04-D5

### 25. [21-05/D1] After a removal commits, the original, thumbnail and medium objects are byte-identical in the private quarantine bucket, gone from the public bucket, the row keeps its keys and is DONE; anonymous GET on quarantined keys, on the old public keys and on the quarantine listing is not 200, while a control photo's public key is 200
expected: After a removal commits, the original, thumbnail and medium objects are byte-identical in the private quarantine bucket, gone from the public bucket, the row keeps its keys and is DONE; anonymous GET on quarantined keys, on the old public keys and on the quarantine listing is not 200, while a control photo's public key is 200
result: pass
source: automated
coverage_id: 21-05-D1

### 26. [21-05/D2] A failed copy (quarantine bucket missing) leaves public objects untouched and the row PENDING with the removal request unaffected; the sweeper finishes it later; repeated sweeps and re-runs on DONE rows do nothing
expected: A failed copy (quarantine bucket missing) leaves public objects untouched and the row PENDING with the removal request unaffected; the sweeper finishes it later; repeated sweeps and re-runs on DONE rows do nothing
result: pass
source: automated
coverage_id: 21-05-D2

### 27. [21-05/D3] Sweeper completes partial states, handles null medium key and keys missing everywhere, honours the 120 s grace and its exact boundary, orders by removal instant then id, batches 50 per type, and survives two concurrent callers
expected: Sweeper completes partial states, handles null medium key and keys missing everywhere, honours the 120 s grace and its exact boundary, orders by removal instant then id, batches 50 per type, and survives two concurrent callers
result: pass
source: automated
coverage_id: 21-05-D3

### 28. [21-05/D4] Startup refuses a blank or public-equal quarantine bucket without echoing values; the bucket is created with one plain request and no policy or ACL; no delete is issued before every copy returned
expected: Startup refuses a blank or public-equal quarantine bucket without echoing values; the bucket is created with one plain request and no policy or ACL; no delete is issued before every copy returned
result: pass
source: automated
coverage_id: 21-05-D4

### 29. [21-05/D5] Deleting a cat quarantines its REMOVED/PENDING photos first, never blocks on quarantine failure, and leaves ACTIVE-only cats exactly as before
expected: Deleting a cat quarantines its REMOVED/PENDING photos first, never blocks on quarantine failure, and leaves ACTIVE-only cats exactly as before
result: pass
source: automated
coverage_id: 21-05-D5

### 30. [21-06/D1] A removed user or cat photo cannot be deleted by its owner (404, row byte-identical apart from quarantine_state), confirm is refused, reorder naming it is 400, exact active ids are 200 and leave the removed position untouched
expected: A removed user or cat photo cannot be deleted by its owner (404, row byte-identical apart from quarantine_state), confirm is refused, reorder naming it is 400, exact active ids are 200 and leave the removed position untouched
result: pass
source: automated
coverage_id: 21-06-D1

### 31. [21-06/D2] Photo caps count ACTIVE and PENDING only: 6 (user) and 10 (cat) refuse the next upload URL with 400, one removal frees exactly one slot, PENDING counts, six or ten REMOVED rows accept a new upload
expected: Photo caps count ACTIVE and PENDING only: 6 (user) and 10 (cat) refuse the next upload URL with 400, one removal frees exactly one slot, PENDING counts, six or ten REMOVED rows accept a new upload
result: pass
source: automated
coverage_id: 21-06-D2

### 32. [21-06/D3] After a removal none of the three keys appears in the feed, owner profile, user profile, own photo lists, matches, conversations or blocks (each with a positive control); the next ACTIVE photo is primary and no display_order is renumbered
expected: After a removal none of the three keys appears in the feed, owner profile, user profile, own photo lists, matches, conversations or blocks (each with a positive control); the next ACTIVE photo is primary and no display_order is renumbered
result: pass
source: automated
coverage_id: 21-06-D3

### 33. [21-06/D4] A user whose only photo is removed leaves the feed and shows no photos; a cat whose only photo is removed is never a CAT card
expected: A user whose only photo is removed leaves the feed and shows no photos; a cat whose only photo is removed is never a CAT card
result: pass
source: automated
coverage_id: 21-06-D4

## Summary

total: 33
passed: 33
issues: 0
pending: 0
skipped: 0

## Gaps

[none yet]
