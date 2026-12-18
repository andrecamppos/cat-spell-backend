# Phase 20: Sanction Enforcement - Context

**Gathered:** 2026-12-11
**Status:** Ready for planning

<domain>
## Phase Boundary

A suspended or banned user is locked out everywhere on the user side (login, refresh, existing access tokens, STOMP, discovery, profile, swipes, chat, match lists, redelivery, pushes, registration of a banned email) before any admin endpoint can create a sanction. Sanctions are seeded via the repository/service in tests; no admin endpoint is added here (Phase 21).

</domain>

<decisions>
## Implementation Decisions

### Sanctioned user's own access
- **D-01:** With a still-valid access token, every user route returns `403 ACCOUNT_SUSPENDED` / `ACCOUNT_BANNED` (end date + reason code in body) except logout, which stays open. No read-only `/me`, no account deletion while sanctioned.

### Promptness
- **D-02:** Gate cache entry is explicitly evicted after commit when a sanction is applied, so the next request fails; a short TTL (~60s) is the backstop for other instances.
- **D-03:** STOMP: SEND/SUBSCRIBE gating is the guaranteed floor; additionally attempt a best-effort forced session close after commit. Researcher confirms feasibility (spring-framework#23039).

### Matches
- **D-04:** Ban marks the user's active matches ENDED permanently; lifting a ban restores access only, never matches. — **Reversibility:** costly — ended matches are not tracked for restore.
- **D-05:** Suspension keeps matches dormant: they vanish from the other party's match list and chat returns pretend-not-exist 404 (same as blocks), no hint of suspension; they reappear intact when the suspension ends.

### Banned email
- **D-06:** Register of a banned email returns `403 ACCOUNT_BANNED`. Emails are normalized (lowercase, trim, strip plus-tags) before matching; the denylist persists after account deletion.

### Carried from v2.3 research (locked)
- **D-07:** Sanctions live only in `user_sanctions` (append-only, lazy expiry; suspension `ends_at` NOT NULL, indefinite = ban); migrations start at V27 (V26 used by Phase 19).
- **D-08:** Caffeine-cached `AccountAccessGate` plus a single `InteractionPolicy` extending the v2.2 block predicate across the Kotlin call sites and both native feed SQL branches.
- **D-09:** Refresh checks the sanction before the revoked-token branch; refresh tokens are revoked when a sanction is applied, so a sanctioned refresh never looks like token theft.
- **D-10:** Device tokens are kept on sanction; match/message pushes to the sanctioned user are skipped instead.

### Claude's Discretion
Reason-code vocabulary, 403 body field names, cache sizing, denylist table design, and the matrix-test layout.

</decisions>

<canonical_refs>
## Canonical References

- `.planning/ROADMAP.md` §Phase 20 — goal and success criteria
- `.planning/REQUIREMENTS.md` — SANC-02..SANC-06
- `.planning/research/SUMMARY.md` — enforcement design, 14 enforcement surfaces, pitfalls
- `.planning/STATE.md` — Phase 20 research flags (STOMP close, gate invalidation, feed query plan)

</canonical_refs>

<code_context>
## Existing Code Insights

### Reusable Assets
- `moderation/service/BlockService.kt`, `moderation/model/BlockRepository.kt`: existing block predicate to extend into `InteractionPolicy`.

### Established Patterns
- Block call sites in `chat/service/ChatService.kt`, `discovery/service/DiscoveryService.kt`, `match/service/MatchService.kt`, `ConversationRepository`, `MessageRepository`, `SwipeRepository`.
- `common/exception/GlobalExceptionHandler.kt` for 403/404 mapping.

### Integration Points
- User JWT filter, login/refresh/register services, STOMP channel interceptor, push senders.

</code_context>

<specifics>
## Specific Ideas

No specific requirements — open to standard approaches.

</specifics>

<deferred>
## Deferred Ideas

None — discussion stayed within phase scope

</deferred>

---

*Phase: 20-Sanction Enforcement*
*Context gathered: 2026-12-11*
