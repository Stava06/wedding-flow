# ADR-004 — Authentication: Keycloak (OIDC) and a BFF session in the monolith

| | |
|---|---|
| Status | **Accepted** (2026-12-16, Phase 1 gate approved by the owner) |
| Related | D-08, D-09, D-16, IAM-1…7, US-01; [HLD §7](../architecture/HLD.md#7-authentication-d-09-d-16); [ADR-002](ADR-002-technology-stack.md) (Keycloak 26.8.3, Spring Security 7.2, Spring Session 4.2) |

## Context
Phase 0 decided: Keycloak as the IdP, relying only on standard OIDC (D-08); a BFF session cookie inside the monolith for the web app, with Bearer JWT reserved for mobile (D-09); email/password with verification plus Google, both through Keycloak (D-16). This ADR turns those into a concrete design and records its trade-offs.

## Problem
How the browser authenticates, where sessions live, how CSRF is handled, how users are provisioned, and how the future Bearer path coexists, within the hosting budget.

## Alternatives
| Topic | Options | Choice |
|---|---|---|
| Browser token handling | (a) **BFF: confidential client in the monolith, HttpOnly session cookie**; (b) SPA public client with tokens in JS memory; (c) a separate BFF gateway (e.g. Spring Cloud Gateway) | **(a)**. (b) exposes tokens to XSS and needs silent-renew workarounds; (c) is another JVM on a small host for no gain, because the monolith is the only resource server |
| Session store | (a) **Spring Session JDBC**; (b) in-memory; (c) Redis | **(a)**. See HLD §7.2 |
| CSRF | (a) **Synchronizer token (Spring Security, cookie-to-header for the SPA) + SameSite=Lax**; (b) SameSite only; (c) custom-header check only | **(a)**. SameSite alone doesn't protect against same-site attackers (sibling subdomains) or older browsers |
| IdP | Keycloak (D-08) vs a hosted IdP (Auth0, Cognito, Entra External ID) | Keycloak stays (binding). The cost is about 1.25 GB RAM on the demo host (ADR-006). Because only standard OIDC is used, swapping it is a configuration change plus a user migration |
| Who stores passwords | Keycloak | IAM-1: WeddingFlow stores none |

## Decision
1. **Keycloak realm `weddingflow`.** Confidential client `weddingflow-bff`: authorization code with PKCE S256, redirect URI exactly `https://app.<domain>/login/oauth2/code/keycloak`, no implicit or direct-grant flows. Identity providers: Google. Realm settings: verify email on, brute-force detection on, a password policy (Phase 4), and the first-broker-login flow configured so that a Google login is **never auto-linked to an existing account by email without re-authentication**.
2. **The monolith is the OIDC client (`oauth2Login`).** On success it creates a server session and rotates the session id. The session holds the authenticated principal. The monolith validates the ID token (issuer, audience, nonce, signature) and **does not persist the refresh token**, because the app doesn't call downstream APIs with the user's token (verify in Phase 3 against Spring Security's authorized-client defaults).
3. **Session:** Spring Session JDBC in the app DB. Cookie `__Host-SESSION; HttpOnly; Secure; SameSite=Lax; Path=/`. Idle timeout 24 h and absolute lifetime 7 days (D-24). XHR calls without a session get **401 Problem Details**, never a 302 to the IdP; the SPA starts login with a top-level navigation.
4. **CSRF:** on for all cookie-authenticated, state-changing requests. The `/api/v1/public/**` chain is `STATELESS` and never loads the `SecurityContext` from the session, even though the browser still sends `__Host-SESSION` there. Guests authenticate with `Authorization: Invitation <token>` (HLD §9.2). Readable `XSRF-TOKEN` cookie → `X-XSRF-TOKEN` header, with masked tokens. *(Amended by D-45 / Phase 4, 2026-12-16: the cookie is `__Host-XSRF-TOKEN` (Secure, `Path=/`, no `Domain`), so a sibling subdomain can't plant a token; the header stays `X-XSRF-TOKEN`; configured via `csrf(c -> c.spa())` with a customised cookie repository, verified by spike S10 (LLD §12), with the explicit `CookieCsrfTokenRepository` + handler as fallback; API.md §A10.)* *(Amended by D-62 / slice 7.1, 2026-12-16: tokens are not masked. The `X-XSRF-TOKEN` header and the `_csrf` form field of the top-level logout form are both compared plain, in constant time (`CsrfFilter` uses `MessageDigest.isEqual`), with the `__Host-XSRF-TOKEN` cookie value: `spa()`'s cookie repository with the plain `CsrfTokenRequestAttributeHandler`. Masking (XOR with a per-response random value) defends against BREACH, which needs the token reflected in a compressed response body; this token travels only in `Set-Cookie` and never appears in a body. A masked form value would mean copying Spring's private encoding (base64url of random ‖ random XOR token) into the SPA. Spike S10 passes with this configuration; LLD §9.1, API.md §A10.)* Off only for `/api/v1/public/**`, which is cookie-less and token-authenticated. No CORS (same origin, HLD §7.4).
5. **Provisioning (IAM-3):** on each authenticated request, an `identity` component ensures the user exists, using an `ON CONFLICT DO NOTHING` upsert on `(issuer, subject)` and creating the personal workspace in the same transaction. A per-session "provisioned" flag avoids repeating the upsert. The email address and its verified flag are copied from the ID token as profile data, never as the key.
6. **Logout (IAM-7):** `POST /logout` with CSRF → invalidate the session → RP-initiated logout at Keycloak with `id_token_hint` and `post_logout_redirect_uri`. **Account-disable gap:** with no stored refresh token and no back-channel logout, disabling a user in Keycloak doesn't end their app session until it expires (up to 7 days). Removing a membership takes effect at once, because access is re-checked on every request. **Decided (D-24):** OIDC back-channel logout is a **must-have**. Phase 3 checks that Spring Security's OIDC session registry works with JDBC sessions; if it doesn't, the fallback is a shorter absolute lifetime, which goes back to the owner.
7. **Future mobile (Phase 11):** a second `SecurityFilterChain`, matched only when an `Authorization: Bearer` header is present: `oauth2ResourceServer().jwt()` with audience `weddingflow-api`, stateless, CSRF off, cookies ignored. It is issued to a separate public client, `weddingflow-mobile` (PKCE, system browser). Both chains resolve to the same `CurrentUser(iss, sub)`. Not registered in the MVP.
8. **Account deletion (PRV-4, a should-have):** the app uses a Keycloak service-account client with only the `manage-users` permission it needs to delete the user. The secret is in an environment secret.

## Rationale
- The BFF keeps all tokens off the browser, which is the current recommended pattern for browser-based apps with a backend. It also makes logout and session revocation server-side and immediate.
- Putting the BFF in the monolith avoids an extra hop and an extra process. The cost is that the API is cookie-authenticated, so CSRF must be done properly; it is.
- JDBC sessions need no new infrastructure, survive deploys and are good enough for demo load.

## Consequences
- **Same origin is mandatory** for the SPA and the API. Split hosting (SPA on a CDN domain, API elsewhere) is ruled out unless the CDN proxies `/api` on the same origin. ADR-006 respects this.
- Every authenticated request costs a session read and a session-attribute deserialization from Postgres (sub-millisecond at demo load). Spring Session writes back only when attributes change.
- Keycloak needs SMTP too (verification, password reset), so it shares the email provider and its sending domain.
- Keycloak's login pages need EN/HE themes and RTL (Phase 5). Keycloak ships message bundles; a custom theme is optional.

## Risks
- **Account takeover via IdP linking** if first-broker-login is misconfigured. Mitigation: Phase 4 checklist item and an E2E test.
- **Login endpoint abuse:** each `/oauth2/authorization/**` hit writes a pre-auth session row. These endpoints are rate-limited per IP (HLD §9.2), and expired rows are cleaned up.
- **Session fixation or stolen session cookie.** Mitigation: rotation at login, `__Host-` prefix, `Secure`, short-ish idle timeout, server-side revocation.
- **Keycloak availability:** if Keycloak is down, new logins fail but existing sessions keep working (the session is local). That's acceptable.
- **Spring Security defaults** may persist the authorized client (including the refresh token) in the session. This must be checked in Phase 3, or tokens end up in `spring_session_attributes`.

## Status
Accepted — Phase 1 architecture gate approved by the owner on 2026-12-16 (with decisions D-20…D-25).
