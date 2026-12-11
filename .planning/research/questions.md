# Open Research Questions

## Admin authentication (2026-12-10)
How to implement separate admin credentials in Spring Boot 4? Consider: a second SecurityFilterChain scoped to `/admin/**`, separate `admin_accounts` table and JWT issuer/audience, MFA, session/token lifetime, rate limiting, and an audit log of admin actions. Status: unresearched (no claims admitted).
