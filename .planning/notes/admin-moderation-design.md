---
title: Admin Moderation Design
date: 2026-12-10
context: Captured during /gsd-explore session on admin endpoints. Builds on v2.2 (block, unmatch, report-a-user); realizes deferred MOD2-01 / MOD2-03.
---

# Admin Moderation Design

## Decisions
- **Scope:** moderating user photos and user reports.
- **Hybrid moderation:** (a) reactive reports queue, (b) post-moderation photo review queue. New photos are **visible immediately** and reviewed afterward (no pre-approval gate).
- **Admin identity:** separate admin accounts/credentials, not a role flag on app users.
- **Actions (v1):** remove photo, suspend user, ban user, and notify the affected user (with reason).

## Existing foundation
- Phase 14 already ships report-a-user (category + details, async operator email, optional also-block). Reports are user-level only; there is no photo-level report yet.
- Block/unmatch use soft state (reports keep evidence).

## Open
- Admin auth mechanism: see `.planning/research/questions.md`.
- Suspend duration/appeal path and ban semantics (token revocation, match/chat visibility) not yet decided.
- Report triage status + audit trail (MOD2-01) is implied by admin actions.
