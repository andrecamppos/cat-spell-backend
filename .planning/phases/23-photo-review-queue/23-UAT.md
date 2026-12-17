---
status: complete
phase: 23-photo-review-queue
source: [23-01-SUMMARY.md, 23-02-SUMMARY.md, 23-03-SUMMARY.md, 23-04-SUMMARY.md, 23-05-SUMMARY.md]
started: 2026-12-17T13:28:50.377Z
updated: 2026-12-17T13:45:59.304Z
---

## Current Test

[testing complete]

## Tests

### 1. Cold Start Smoke Test
expected: Kill any running server. Run `podman compose down -v`, then `podman compose up -d` and `./gradlew bootRun`. Flyway applies V1..V31 from empty with no errors, the app boots, and GET http://localhost:8080/actuator/health returns UP.
result: pass

### 2. Operator docs describe admin-only metrics endpoint
expected: Operator docs (CONFIGURATION, ARCHITECTURE, API) describe the admin-only metrics endpoint accurately (exposure health,metrics; /actuator/metrics only via admin JWT; photo.review.queue.depth gauge).
result: pass

### 3. An admin access token reads a registered meter through GET /actuator/metrics/{name} (statistic VALUE, value 7.0) and lists meter names
expected: An admin access token reads a registered meter through GET /actuator/metrics/{name} (statistic VALUE, value 7.0) and lists meter names
result: pass
source: automated
coverage_id: 23-01-D1

### 4. Anonymous, app-user JWT, garbage bearer and revoked-session admin callers get 401 on both metrics paths
expected: Anonymous, app-user JWT, garbage bearer and revoked-session admin callers get 401 on both metrics paths
result: pass
source: automated
coverage_id: 23-01-D2

### 5. Public contract unchanged: health anonymous 200 UP, info anonymous 401, /actuator/env not served with an admin token
expected: Public contract unchanged: health anonymous 200 UP, info anonymous 401, /actuator/env not served with an admin token
result: pass
source: automated
coverage_id: 23-01-D3

### 6. A real upload and confirm leaves a user photo ACTIVE and PENDING_REVIEW with null reviewer columns, still listed for its owner
expected: A real upload and confirm leaves a user photo ACTIVE and PENDING_REVIEW with null reviewer columns, still listed for its owner
result: pass
source: automated
coverage_id: 23-02-D1

### 7. A confirmed cat photo is ACTIVE and PENDING_REVIEW; presigned-only user and cat uploads stay PENDING with APPROVED
expected: A confirmed cat photo is ACTIVE and PENDING_REVIEW; presigned-only user and cat uploads stay PENDING with APPROVED
result: pass
source: automated
coverage_id: 23-02-D2

### 8. Another user's feed and the owner's cat photo list still show photos that are PENDING_REVIEW
expected: Another user's feed and the owner's cat photo list still show photos that are PENDING_REVIEW
result: pass
source: automated
coverage_id: 23-02-D3

### 9. V30 to V31 upgrade leaves every legacy row of both tables APPROVED with no reviewer, counts and REMOVED statuses unchanged, queue empty
expected: V30 to V31 upgrade leaves every legacy row of both tables APPROVED with no reviewer, counts and REMOVED statuses unchanged, queue empty
result: pass
source: automated
coverage_id: 23-02-D4

### 10. CHECK constraints, partial queue indexes, admin foreign keys and the column default exist on the real Flyway schema; entities validate against V31
expected: CHECK constraints, partial queue indexes, admin foreign keys and the column default exist on the real Flyway schema; entities validate against V31
result: pass
source: automated
coverage_id: 23-02-D5

### 11. An admin lists freshly uploaded user and cat photos together in one response, the reported cat photo ahead of the unreported user photo, with owner, cat and storage keys and no reporter data
expected: An admin lists freshly uploaded user and cat photos together in one response, the reported cat photo ahead of the unreported user photo, with owner, cat and storage keys and no reporter data
result: pass
source: automated
coverage_id: 23-03-D1

### 12. Order is open-report count descending, then created_at, photo_type, photo_id; RESOLVED reports are ignored, IN_REVIEW counts, counts are per photo type; paging through ties visits every row exactly once
expected: Order is open-report count descending, then created_at, photo_type, photo_id; RESOLVED reports are ignored, IN_REVIEW counts, counts are per photo type; paging through ties visits every row exactly once
result: pass
source: automated
coverage_id: 23-03-D2

### 13. photoType filter, bounded limit, strict cursor and photoType validation with fixed non-echoing 400 messages; hostile input leaves the tables intact
expected: photoType filter, bounded limit, strict cursor and photoType validation with fixed non-echoing 400 messages; hostile input leaves the tables intact
result: pass
source: automated
coverage_id: 23-03-D3

### 14. PENDING, REMOVED and APPROVED photos never appear; an empty queue and a page past the last row are 200 with empty items; no reporter field or id in any row; 401 without an admin token and with an app-user token
expected: PENDING, REMOVED and APPROVED photos never appear; an empty queue and a page past the last row are 200 with empty items; no reporter field or id in any row; 401 without an admin token and with an app-user token
result: pass
source: automated
coverage_id: 23-03-D4

### 15. Removing a queued photo through the Phase 21 route drops it from the queue and leaves its reports OPEN
expected: Removing a queued photo through the Phase 21 route drops it from the queue and leaves its reports OPEN
result: pass
source: automated
coverage_id: 23-03-D5

### 16. The route is registered in the docs guard, documented in openapi (listPhotoReviewQueue, admin bearer) and described in the operator configuration doc
expected: The route is registered in the docs guard, documented in openapi (listPhotoReviewQueue, admin bearer) and described in the operator configuration doc
result: pass
source: automated
coverage_id: 23-03-D6

### 17. An admin approves a freshly uploaded user photo: it leaves the queue, the row carries reviewer and clock time, one PHOTO_APPROVED audit row is written, status stays ACTIVE and the owner is not notified
expected: An admin approves a freshly uploaded user photo: it leaves the queue, the row carries reviewer and clock time, one PHOTO_APPROVED audit row is written, status stays ACTIVE and the owner is not notified
result: pass
source: automated
coverage_id: 23-04-D1

### 18. The reason is optional (no body, empty object, null, blank, whitespace all store null), is trimmed, 1000 characters is stored whole and 1001 is a 400 that changes nothing
expected: The reason is optional (no body, empty object, null, blank, whitespace all store null), is trimmed, 1000 characters is stored whole and 1001 is a 400 that changes nothing
result: pass
source: automated
coverage_id: 23-04-D2

### 19. Approve is idempotent: a repeat or a legacy APPROVED row is a 200 with applied false, no audit row and the first reviewed_at and reviewed_by_admin_id kept
expected: Approve is idempotent: a repeat or a legacy APPROVED row is a 200 with applied false, no audit row and the first reviewed_at and reviewed_by_admin_id kept
result: pass
source: automated
coverage_id: 23-04-D3

### 20. REMOVED is 409 PHOTO_REMOVED, a not-active photo 409 PHOTO_NOT_ACTIVE, unknown or other-type ids 404, a bad type 400 without echo, no/app-user/garbage token 401; none changes the photo or writes an audit row
expected: REMOVED is 409 PHOTO_REMOVED, a not-active photo 409 PHOTO_NOT_ACTIVE, unknown or other-type ids 404, a bad type 400 without echo, no/app-user/garbage token 401; none changes the photo or writes an audit row
result: pass
source: automated
coverage_id: 23-04-D4

### 21. Cat photos are approved with CAT_PHOTO audit target and the cat owner named; approval sends no email or push and queues no quarantine
expected: Cat photos are approved with CAT_PHOTO audit target and the cat owner named; approval sends no email or push and queues no quarantine
result: pass
source: automated
coverage_id: 23-04-D5

### 22. Approving never changes a report row (OPEN and IN_REVIEW stay byte-identical), also after a following removal; the queue shrinks in order and ends empty
expected: Approving never changes a report row (OPEN and IN_REVIEW stay byte-identical), also after a following removal; the queue shrinks in order and ends empty
result: pass
source: automated
coverage_id: 23-04-D6

### 23. Two simultaneous approvals give one applied true, one applied false and one audit row; approve versus remove never returns 5xx and ends REMOVED
expected: Two simultaneous approvals give one applied true, one applied false and one audit row; approve versus remove never returns 5xx and ends REMOVED
result: pass
source: automated
coverage_id: 23-04-D7

### 24. Drift guards stay honest: route and schemas in ADMIN_ROUTES, openapi approvePhoto and PHOTO_APPROVED enum value, CONFIGURATION row, and the optional-reason exemption is stale-checked and proven to still audit with and without a reason
expected: Drift guards stay honest: route and schemas in ADMIN_ROUTES, openapi approvePhoto and PHOTO_APPROVED enum value, CONFIGURATION row, and the optional-reason exemption is stale-checked and proven to still audit with and without a reason
result: pass
source: automated
coverage_id: 23-04-D8

### 25. An admin reads the cached depth of a reported cat photo through GET /actuator/metrics/photo.review.queue.depth after one refresh
expected: An admin reads the cached depth of a reported cat photo through GET /actuator/metrics/photo.review.queue.depth after one refresh
result: pass
source: automated
coverage_id: 23-05-D1

### 26. Every type and reported combination matches the queue, an empty combination reads 0, the four values sum to the queue size, and a drained queue reads 0 on all four series with the meters still registered
expected: Every type and reported combination matches the queue, an empty combination reads 0, the four values sum to the queue size, and a drained queue reads 0 on all four series with the meters still registered
result: pass
source: automated
coverage_id: 23-05-D2

### 27. Values are cached: a photo that enters the queue after a refresh is not visible until the next refresh, and the query runs once per refresh and never when a gauge is read
expected: Values are cached: a photo that enters the queue after a refresh is not visible until the next refresh, and the query runs once per refresh and never when a gauge is read
result: pass
source: automated
coverage_id: 23-05-D3

### 28. Exactly four meters exist with only the type and reported tags; a failing refresh keeps the previous values and refresh never throws
expected: Exactly four meters exist with only the type and reported tags; a failing refresh keeps the previous values and refresh never throws
result: pass
source: automated
coverage_id: 23-05-D4

### 29. The metric is readable by an admin only (anonymous and end-user tokens are refused) and the build declares no metrics exporter besides the actuator starter
expected: The metric is readable by an admin only (anonymous and end-user tokens are refused) and the build declares no metrics exporter besides the actuator starter
result: pass
source: automated
coverage_id: 23-05-D5

### 30. Both new keys have environment-variable rows and a Queue depth metric section, including the several-instances rule, in docs/CONFIGURATION.md
expected: Both new keys have environment-variable rows and a Queue depth metric section, including the several-instances rule, in docs/CONFIGURATION.md
result: pass
source: automated
coverage_id: 23-05-D6

## Summary

total: 30
passed: 30
issues: 0
pending: 0
skipped: 0

## Gaps

[none yet]
