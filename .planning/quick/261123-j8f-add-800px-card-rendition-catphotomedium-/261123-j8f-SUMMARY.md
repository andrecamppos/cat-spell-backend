---
phase: quick-261123-j8f
plan: 01
subsystem: discovery / photos
tags: [photos, thumbnails, discovery-feed, s3, backfill, flyway]
status: complete
requirements: [J8F-01, J8F-02, J8F-03, J8F-04, J8F-05, J8F-06, J8F-07]
commits: 3
plan_head_before: eaeff4292330108147037de12af37bde454d5178
plan_head_after: 33ace4875ce2ce74bae44609bf6ffcc724ea9ac0
actuals:
  tokens: 45000
  tasks: 3
  commits: 3
key-files:
  created:
    - src/main/resources/db/migration/V25__add_medium_s3_key_to_photos.sql
    - src/main/kotlin/com/catspell/api/profile/service/PhotoRenditions.kt
    - src/main/kotlin/com/catspell/api/profile/model/PhotoRenditionTarget.kt
    - src/main/kotlin/com/catspell/api/profile/service/PhotoRenditionBackfillService.kt
    - src/main/kotlin/com/catspell/api/profile/service/PhotoMediumBackfillRunner.kt
    - src/test/kotlin/com/catspell/api/profile/PhotoRenditionsTest.kt
  modified:
    - src/main/kotlin/com/catspell/api/profile/model/UserPhoto.kt
    - src/main/kotlin/com/catspell/api/cat/model/CatPhoto.kt
    - src/main/kotlin/com/catspell/api/profile/model/UserPhotoRepository.kt
    - src/main/kotlin/com/catspell/api/cat/model/CatPhotoRepository.kt
    - src/main/kotlin/com/catspell/api/profile/service/PhotoService.kt
    - src/main/kotlin/com/catspell/api/cat/service/CatPhotoService.kt
    - src/main/kotlin/com/catspell/api/cat/service/CatProfileService.kt
    - src/main/kotlin/com/catspell/api/discovery/model/FeedProjection.kt
    - src/main/kotlin/com/catspell/api/discovery/model/SwipeRepository.kt
    - src/main/kotlin/com/catspell/api/discovery/model/DiscoveryDtos.kt
    - src/main/kotlin/com/catspell/api/discovery/service/DiscoveryService.kt
    - src/main/resources/application.yml
    - docs/openapi.yaml
    - docs/API.md
    - docs/CONFIGURATION.md
    - src/test/kotlin/com/catspell/api/discovery/DiscoveryIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/profile/PhotoIntegrationTest.kt
    - src/test/kotlin/com/catspell/api/cat/CatCascadeDeleteIntegrationTest.kt
decisions:
  - "Final feed field names: catPhotoMedium and userPhotoMedium (nullable S3 keys); thumbnails unchanged"
  - "Key format medium/{userId}/{photoId}.jpg and medium/cats/{catId}/{photoId}.jpg, mirroring the existing thumbnails/ layout"
  - "Backfill is a property-gated startup job, not an /api/admin endpoint (admin is rate-limited to 5/min)"
completed: 2026-11-23
---

# Phase quick-261123-j8f Plan 01: 800px card rendition (catPhotoMedium / userPhotoMedium) Summary

Discovery feed cards now carry nullable `catPhotoMedium` / `userPhotoMedium` S3 keys pointing at an aspect-preserved 800px JPEG generated at upload confirm, with an idempotent startup backfill for existing photos.

## Final field names

`GET /api/discovery/feed` card items gain two nullable string fields, placed after the thumbnails:

- `catPhotoMedium` - primary cat photo's card rendition (always null on HUMAN cards)
- `userPhotoMedium` - primary user photo's card rendition

`catPhotoThumbnail` / `userPhotoThumbnail` and every other field are unchanged. The original photo `s3Key` is never returned in the feed (asserted in an integration test).

## Rendition spec

- Aspect ratio preserved (no square crop); long edge capped at 800px (`Thumbnails.size(800, 800)`); images with a long edge of 800px or less are NOT upscaled (`scale(1.0)`, re-encoded as JPEG).
- JPEG, quality 0.8 (`outputQuality(0.8)`). PNG (including alpha) inputs produce a valid JPEG.
- Size in KB is not enforced or asserted; the ~100-200KB figure is only typical for phone photos.
- Stored in the existing public-read bucket at `medium/{userId}/{photoId}.jpg` (user photos) and `medium/cats/{catId}/{photoId}.jpg` (cat photos), mirroring `thumbnails/...` rather than the `users/...` wording in the request, because the existing layout uses `photos/`, `cats/`, `thumbnails/`.
- Generated in `PhotoService.confirmUpload` and `CatPhotoService.confirmUpload` right after the thumbnail; key persisted in new nullable column `medium_s3_key` on `user_photos` and `cat_photos` (Flyway `V25`).
- Medium objects are deleted with the photo in `PhotoService.deletePhoto`, `CatPhotoService.deletePhoto` and `CatProfileService.deleteCatProfile` (legacy rows with a NULL key delete cleanly).
- `PhotoResponse` / `ConfirmUploadResponse` and other payloads are intentionally unchanged (out of scope).

## Backfill procedure (existing photos)

Photos confirmed before this change have `medium_s3_key = NULL`, so the feed returns `null` for the new fields on them until backfilled.

1. Set `PHOTO_MEDIUM_BACKFILL_ENABLED=true` (`app.photos.medium-backfill.enabled`, default `false`) for ONE deploy, on a single instance.
2. After `ApplicationReadyEvent`, a daemon thread named `photo-medium-backfill` runs `PhotoRenditionBackfillService.backfillAll()`: keyset pagination (batches of 50, ordered by id) over ACTIVE user and cat photos with a NULL medium key; per photo it reads the original from S3, generates the rendition with the same `PhotoRenditions` code as upload, writes the object, then runs a guarded `UPDATE ... WHERE medium_s3_key IS NULL`.
3. Watch the logs for `photo-medium-backfill` progress lines and the final `Medium rendition backfill finished: user_photos processed=N failed=M, cat_photos processed=N failed=M`. Per-photo failures (for example a missing original) are logged at WARN with photo id and exception type, counted, left with a NULL key, and do not stop the pass.
4. Set the variable back to `false`. The pass is idempotent and safe to re-run: it only processes rows still missing a key (a second run processes 0). PENDING photos are never touched. A photo deleted mid-run has its just-written object removed.

There is no HTTP endpoint for the backfill (the `/api/admin` namespace is rate-limited to 5/min, which does not fit a bulk job). Documented in `docs/CONFIGURATION.md`.

## Docs

`docs/openapi.yaml` `FeedItem` documents `catPhotoMedium` and `userPhotoMedium` after `userPhotoThumbnail`; `docs/API.md` feed examples and confirm-upload text updated; `docs/CONFIGURATION.md` has the `PHOTO_MEDIUM_BACKFILL_ENABLED` row and a "Photo medium rendition backfill" section.

## Commits

- `867c8c3` Task 1 (tracer): V25 migration, `PhotoRenditions`, user-photo upload generation, feed query/projection/DTO for both fields, entity fields for both tables
- `5fb3062` Task 2: cat-photo upload generation, medium cleanup on all three delete paths, tests
- `33ace48` Task 3: backfill service, property-gated runner, `application.yml`, docs, tests

## Tests and verification

All run green: `PhotoRenditionsTest` (6 unit cases: landscape/portrait cap, no upscale, PNG alpha, undecodable input, key builders) plus the targeted suites `com.catspell.api.discovery.*`, `com.catspell.api.profile.*`, `com.catspell.api.cat.*`, `MatchIntegrationTest`, `BlockEndpointIntegrationTest` (BUILD SUCCESSFUL). New integration tests cover the HUMAN card, the CAT card (including null when keys are missing), user-photo delete and cat-profile cascade medium cleanup, backfill fill/idempotence/PENDING-untouched, per-photo failure isolation, and runner-bean absence by default. RED was observed before implementing (compile failure for Task 1; 2 failing tests for Task 2). The Task 3 red was a compile failure on the missing backfill classes.

**Testcontainers / Podman caveat (environment, not code):** on this Windows ARM machine Testcontainers 2.0.5 could not locate a Docker environment (even with `DOCKER_HOST=npipe:////./pipe/podman-machine-default`), so `./gradlew test` as shipped fails at container start for every integration test, independent of this change. To run the suites I started throwaway Podman containers (`imresamu/postgis:16-3.4-alpine` on 15432, `chainguard/minio` on 19002) and TEMPORARILY pointed `BaseIntegrationTest` at them. That edit was reverted and is not committed; the containers were removed. The tests therefore ran against real Postgres/PostGIS and MinIO, just not via Testcontainers. The `app.photos.medium-backfill.enabled=true` startup path (the runner thread itself) is not exercised by an automated test; the service it calls is.

## Deviations from Plan

**1. [Rule 3 - Blocking] `CatPhoto.mediumS3Key` entity field added in Task 1 instead of Task 2.** The test profile builds the schema from entities (`ddl-auto: create-drop`, Flyway disabled), and Task 1's feed query already selects `cat_photos.medium_s3_key`, so the entity field had to exist for Task 1's tests to pass. The cat upload/delete code stayed in Task 2.

**2. [Rule 3 - Blocking] Local test infrastructure workaround** (see caveat above); no repository change.

**3. Minor:** user-photo medium deletion in `PhotoService.deletePhoto` landed in the Task 1 commit (same file as the confirm change) rather than Task 2.

Otherwise the plan was executed as written. Quick tasks were run on `main` by explicit user approval.

## Known Stubs

None.

## Threat Flags

None. No new endpoints or trust boundaries; the backfill has no HTTP surface. T-j8f-01 (no original key in feed) and T-j8f-02 (medium deleted on all delete paths) are covered by tests.

## Self-Check: PASSED

Created files exist (migration, `PhotoRenditions.kt`, `PhotoRenditionTarget.kt`, backfill service, runner, `PhotoRenditionsTest.kt`); commits `867c8c3`, `5fb3062`, `33ace48` are ancestors of HEAD; working tree clean after the last commit.
