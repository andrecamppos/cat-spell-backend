---
status: complete
---
# Summary

FcmPushProvider: APNs config now has empty Aps; buildMessage inside try with generic Exception -> PushResult(ERROR); AndroidConfig.notification sets channel (messages/matches) and tag (conversationId/matchId). 4 new unit tests pass; full suite fails only on Testcontainers (no Docker env).
