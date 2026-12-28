# WeddingFlow — Threat Model, Authorization Matrix and Privacy (MVP)

| | |
|---|---|
| Status | **ACCEPTED** (Phase 4, combined Phase 3+4 gate approved 2026-12-16; with [API.md](../api/API.md) and [PROBLEM_TYPES](../api/PROBLEM_TYPES.md)) |
| Last updated | 2026-12-22 (mitigation status after the PR #114 audit, §4 "Mitigation status"; the D-106 personal-link row renumbered from a duplicate TM-I16 to TM-I18); 2026-12-22 (add from contacts, D-119: TM-I17, §5, §8.2); 2026-12-21 (AI seating suggestion, D-101…D-104: A11, TB5, TM-T11, TM-I16, TM-D6, §5, §8; the local Ollama provider, D-113: TM-I16, §8) |
| Scope | The MVP of [PRD §7](../product/PRD.md#7-mvp-scope) on the hosted-demo topology ([ADR-006](../adr/ADR-006-hosted-demo-topology.md)). Phase 11 mobile Bearer path is out of scope (not registered, HLD §7.5) |
| Method | STRIDE per trust boundary; every mitigation traces to a decision (D-xx), an ADR/design section, and a test. Test ids: `T1…T14` = [TENANCY §7](../database/TENANCY_AND_SECURITY.md#7-tests-that-prove-isolation); `CONC §n` = the tests of that [CONCURRENCY](../database/CONCURRENCY.md) section; `S1…S12` = [LLD §12](../architecture/LLD.md#12-phase-6-spike-items) spikes; `AT-nn` = API security tests defined in §7 below |

---

## 1. Assets

| # | Asset | Where | Impact if lost | Key controls |
|---|---|---|---|---|
| A1 | Guest PII (names, contacts, notes, dietary notes; may be health- or religion-adjacent, PRV-1) | `guest.*`, `invitation.rsvp_response`, `rsvp_submission.changes`, import previews, email rows (DBD §6) | GDPR breach, trust | Tenant isolation layers 1–5 (TEN §1), retention, erasure |
| A2 | Invitation tokens (household credential, D-07) | Fragment of the link; `token_hash` + AES-GCM ciphertext (D-14) | Reading/changing one household's RSVP | 256-bit, hashed lookup, never logged (D-22) |
| A3 | Co-owner invite tokens | `member_invite` (same encoding) | OWNER access to a wedding | Single use, 7 days, verified-email match (D-26) |
| A4 | Session cookie `__Host-SESSION` / session rows | Browser; `platform.spring_session*` | Account takeover for the session lifetime | HttpOnly/Secure/SameSite, rotation, 24 h/7 d, back-channel logout (D-24) |
| A5 | Token encryption keys `WF_TOKEN_KEYS` | Env secret on the VM | Every stored link becomes readable (with a DB copy) | Outside DB and repo (D-14), AAD binding |
| A6 | Keycloak client secret, admin service-account secret, DB passwords, provider API key | Env secrets | Impersonation of the BFF, user deletion, data access | Least privilege, no secrets in repo (CLAUDE.md) |
| A7 | Account credentials | Keycloak only (IAM-1) | Account takeover | Realm hardening (§6) |
| A8 | Audit log | `audit.audit_entry` (append-only, ids only) | Repudiation | INSERT-only grant (T12), 24 months (D-30) |
| A9 | Backups | Encrypted `pg_dump` off-site (ADR-006) | All of the above | Encryption, 8-week retention disclosed (D-31) |
| A10 | Availability of the RSVP page near a deadline | App, DB | Guests can't answer | Rate limits, timeouts |
| A11 | Claude API key `ANTHROPIC_API_KEY` (D-101) | Env secret on the VM only; never in the repo, `.env.example` (placeholder comment only), logs or `toString` | Paid usage billed to the operator; no data access (the API holds no WeddingFlow data) | Env only; the feature is off without it; W6 and the global concurrency cap bound the cost (TM-D6) |

## 2. Actors
Couple members by role (`OWNER`, `EDITOR`, `VIEWER`); signed-in non-members (any other user); guests holding a link (possibly forwarded); anonymous internet clients and bots (incl. mail-link scanners); a malicious member (insider within one wedding); the platform operator (P5: SSH, Keycloak admin, SQL; audited by OS/Keycloak logs, no app UI); third parties: Google (IdP broker), the email provider, object storage.

## 3. Trust boundaries

```mermaid
flowchart LR
    subgraph inet["Untrusted: Internet"]
        cb["Couple browser<br/>(SPA, session cookie)"]
        gb["Guest browser<br/>(SPA, token in fragment)"]
        att["Attacker / bots"]
    end
    subgraph vm["VM, Docker Compose network (trusted)"]
        caddy["Caddy<br/>TLS, static SPA, headers,<br/>request size, strips traceparent"]
        subgraph app["App (monolith)"]
            pub["Public chain<br/>/api/v1/public/**<br/>STATELESS, Authorization: Invitation"]
            bff["BFF chain<br/>/api/v1/**, /oauth2, /logout<br/>session + CSRF"]
            core["Modules<br/>WeddingAccess, services"]
        end
        kc["Keycloak<br/>auth.&lt;domain&gt;"]
        pg[("PostgreSQL<br/>wf_app role, RLS (7.6)")]
    end
    google["Google (OIDC)"]
    mail["Email provider"]
    ai["Anthropic Claude API<br/>(AI seating suggestion)"]
    store["Object storage (backups)"]
    ops["Operator (SSH)"]

    cb -- "TB1: HTTPS" --> caddy
    gb -- "TB1: HTTPS" --> caddy
    att -- "TB1" --> caddy
    cb -- "TB1: top-level redirects" --> kc
    caddy -- "TB2: proxy, X-Forwarded-For set by Caddy" --> pub
    caddy -- "TB2" --> bff
    pub --> core
    bff --> core
    core -- "TB3: JDBC as wf_app" --> pg
    bff -- "TB4: back channel (token, JWKS, admin API, logout tokens)" --> kc
    kc -- "TB5: brokered login" --> google
    core -- "TB5: HTTPS API (rendered at send time)" --> mail
    core -- "TB5: HTTPS API (aliases only, D-102)" --> ai
    pg -. "TB5: encrypted dump" .-> store
    ops -- "TB6: SSH key, firewall" --> vm
```

| Boundary | Crossing | Main controls |
|---|---|---|
| TB1 Internet → edge | All browser traffic | TLS (ACME), HSTS, CSP and headers (API.md §A12), `request_body max_size`; only 80/443 exposed (ADR-006) |
| TB2 Edge → app chains | Proxied requests | App trusts `X-Forwarded-For` only from Caddy's fixed address (a `/32`, API.md §A8); two filter chains with disjoint credentials (LLD §9.1) |
| TB3 App → DB | SQL | Non-owner `wf_app` without `BYPASSRLS` (D-21), composite FKs, RLS from slice 7.6 (D-10), definer functions only for cross-wedding lookups (TEN §4) |
| TB4 App ↔ Keycloak | OIDC back channel | Confidential client + PKCE, ID-token validation, signed logout tokens, admin client limited to `manage-users` (ADR-004) |
| TB5 App → third parties | Login federation, email, backups, the AI seating suggestion | Tokens rendered into emails only at send time (HLD §6.3); provider idempotency key; backups encrypted; the Claude request carries opaque aliases and couple-authored labels only, never guest names, contacts, notes, dietary notes or meals (D-102, TM-I16) |
| TB6 Operator → host | SSH, Keycloak console, SQL | Key-only SSH, admin console not public (ADR-006), read-only DB role without session access (TEN §5) |

## 4. STRIDE threats and mitigations

### Spoofing
| ID | Threat | Mitigation | Trace |
|---|---|---|---|
| TM-S1 | Stolen or fixed session cookie | `__Host-SESSION; HttpOnly; Secure; SameSite=Lax`; session id rotated at login; 24 h idle / 7 d absolute; back-channel logout deletes JDBC sessions; account deletion deletes all sessions | D-09, D-24, ADR-004 §3, LLD §9.1–9.2; S6, S7 |
| TM-S2 | Google login auto-linked to an existing password account by email → takeover | First-broker-login never auto-links; link requires re-authentication (§6); E2E test | D-16, ADR-004 §1, HLD §7.1; AT-17 |
| TM-S3 | Credential stuffing / brute force on the login form | Keycloak brute-force detection, password policy (§6); app limits on login start/callback (L1/L2) | ADR-004; API.md §A8; D-43 |
| TM-S4 | Guessing or enumerating invitation tokens | 256-bit random token; lookup by SHA-256 hash via a definer function; generic 404 for every cause; failed-lookup bucket P2 | INV-2, D-14, D-22, RSVP-7, US-04; T7, AT-03, AT-04 |
| TM-S5 | Leaked/forwarded co-owner invite grants OWNER | Accept only with the invited, verified email (case-insensitive); single use; 7-day expiry; owner-only creation and revocation; not acceptable on a read-only wedding, and pending invites are revoked when the wedding is cancelled or archived; generic `invalid-invite`; U2 bucket | IAM-6, D-26, LLD §5.4; T7, AT-09 |
| TM-S6 | Spoofed `X-Forwarded-For` to dodge per-IP limits or poison logs | Caddy ignores incoming `X-Forwarded-*` (no `trusted_proxies`); app trusts the header only from Caddy's fixed address (`WF_TRUSTED_PROXIES`, a `/32` on the private `edge` network; amended 2026-12-18, PR #40) | HLD §9.2, API.md §A8; AT-11 |
| TM-S7 | Forged back-channel logout token (mass logout) | Spring Security validates signature, issuer, `aud` of logout tokens against Keycloak's JWKS | D-24, LLD §9.2; S7 |

### Tampering
| ID | Threat | Mitigation | Trace |
|---|---|---|---|
| TM-T1 | CSRF against the cookie-authenticated API | `csrf.spa()` token on every unsafe request incl. logout; `SameSite=Lax`; `__Host-XSRF-TOKEN` against cookie tossing (D-45) | ADR-004 §4, LLD §9.1, API.md §A10, D-45; S10, AT-01 |
| TM-T2 | IDOR: ids of another wedding in path or body (US-02) | `WeddingAccess.require` first in every tx; `WHERE wedding_id = :ctx AND id = :id`; composite FKs; RLS | IAM-5, ADR-003, TEN §1; T1, T2, T3 |
| TM-T3 | A guest answers for a member of another household | Membership check under L3; D-32 household-level FK as backstop | RSVP-2, D-32; T3b, T3c |
| TM-T4 | Lost updates between partners / family members | `version` → 409 `stale-version`; household `rsvpVersion` → `stale-rsvp` | WED-2, RSVP-6, ADR-005 §4; CONC §5, §10 |
| TM-T5 | Mass assignment (`role`, `status`, `weddingId`, `origin` in a body) | Explicit request records; unknown properties → 400; tenant from the path and membership, never the body | ADR-005, API.md §A2; AT-13 |
| TM-T6 | Concurrency breaks seating/ownership invariants | Lock protocols + unique constraints, global lock order | SEAT-4/5, D-29, D-35, CONC §0.2; CONC §2–4, §12 |
| TM-T7 | SQL injection | Constant SQL only (R7), bound parameters, JPA; RLS limits blast radius | LLD §11.2 R7; TEN §3.5 |
| TM-T8 | Retried send emails households twice | `Idempotency-Key` required; unique email idempotency key; provider idempotency key | INV-4, D-33, HLD §6.3; CONC §8, AT-12 |
| TM-T9 | Malicious CSV: formula injection, bad encoding, oversized | 1 MB / 2,000 rows; strict UTF-8; control chars rejected; export escapes `= + - @ TAB CR` | GST-5, GST-7, US-03; AT-10 |
| TM-T10 | Swapping ciphertexts between DB rows to reveal another household's link | AES-GCM AAD = `wedding_id‖id`: decryption fails on any other row | D-14, DBD §4.4 |
| TM-T11 | Prompt injection through couple-authored text (instructions, tag names, venue labels) or a manipulated AI reply | The AI has no tools and no data beyond the one wedding's aliased plan; its reply is untrusted input: strict JSON schema, only known aliases map back (others dropped), the rule checker re-enforces every hard rule (capacity, attending only, one seat, households, rules, pins) and apply re-checks against the current plan in one transaction; AI text is stripped of control characters, aliases replaced, capped (300/1,000) and rendered as text (TM-I6); a draft changes nothing until a member applies it | D-101, D-103, SEAT-20; `SeatingCheckerTest`, `SuggestionPromptTest`, `SeatingSuggestionIT` |

### Repudiation
| ID | Threat | Mitigation | Trace |
|---|---|---|---|
| TM-R1 | A member denies exporting, revealing a link, deleting or erasing | Audit row in the same transaction (actor id, action, target, trace id), append-only, 24 months | PRV-5, HLD §4.2, D-30; T12 |
| TM-R2 | Denied or rate-limited attempts leave no audit row | Structured security log events (`AUTHZ_DENIED`, `RATE_LIMITED`, `INVITE_EMAIL_MISMATCH`), no PII; accepted gap for rolled-back actions | HLD §4.2, LLD §2.2 |
| TM-R3 | A guest disputes what was submitted | `rsvp_submission` with diff and token generation (RSVP-9); no IP/device stored (minimization, accepted) | RSVP-9, DBD §4.4 |

### Information disclosure
| ID | Threat | Mitigation | Trace |
|---|---|---|---|
| TM-I1 | Learning that a wedding or resource exists | 404 (not 403) for non-members and foreign ids; malformed UUID → 404 | IAM-5, API.md §A1; T1, AT-08 |
| TM-I2 | Token leakage via logs, Referer, history, prefetchers | Token in the fragment, sent as `Authorization: Invitation` (Caddy redacts it); `replaceState`; `Referrer-Policy: no-referrer` on the whole origin; `toString` guards; log-scanning test, extended to invite acceptance and link reveal | D-22, RSVP-8, HLD §9.1–9.2, LLD R14; AT-14 |
| TM-I3 | A forwarded/leaked RSVP link exposes the household | Minimal `RsvpPage` (names and answers of one household, no contacts or notes); revoke/regenerate; links die when the wedding leaves `PLANNING`. `confirmationEmailSent` (G-7) tells a link holder only whether the household has a contact email, never the address (accepted: the summary email itself goes to the household) | RSVP-2, INV-6, INV-7, D-07 (accepted by design), API.md §B7 |
| TM-I4 | Oracle on token validity (status, body, timing) | Identical generic response for all causes; P2 charged for all; residual timing (malformed skips DB, expired costs one read) accepted | RSVP-7, PROBLEM_TYPES §3; AT-03 |
| TM-I5 | Internals in error responses | Problem rules (no stack, SQL, constraint names); `internal-error` carries only `traceId` | ADR-005 §3, RFC 9457 §4–5; AT-07 |
| TM-I6 | XSS steals data or drives the API (CSRF tokens are readable to scripts) | React escaping, lint ban on `dangerouslySetInnerHTML`; CSP `script-src 'self'`, no third-party scripts; user text (names, notes, `invitationMessage`) rendered as text in the SPA and HTML-escaped in emails | RSVP-8, API.md §A12; AT-05 |
| TM-I7 | Clickjacking of seating/deletion screens | CSP `frame-ancestors 'none'`, `X-Frame-Options: DENY` | API.md §A12; AT-05 |
| TM-I8 | DB dump or backup reveals usable links | Only hash + ciphertext stored; key outside DB; backups encrypted | INV-2, D-14, US-04, ADR-006 |
| TM-I9 | Sensitive responses cached by browser or proxy | `Cache-Control: no-store` on all API responses; reveal is POST | ADR-005 §5, API.md §A13 |
| TM-I10 | PII or tokens in logs, events, audit, idempotency rows | Events carry ids only (R10); typed audit details (ids, counts); idempotency bodies are summaries; JSON log redaction filter + test | HLD §6, LLD §3.7, DBD §4.6 |
| TM-I11 | Cross-origin reads | No CORS at all | ADR-004, API.md §A11; AT-06 |
| TM-I12 | Bearer tokens in session rows | No-op authorized-client repository: no access/refresh token persisted | ADR-004 §2, LLD §9.1; S6 |
| TM-I13 | Cross-tenant facts through constraint errors | Covert-channel review; errors mapped to generic types | TEN §2.3 |
| TM-I14 | Guest names in request URIs end up in Caddy access logs, app or trace logs (name search) | Free-text search is a POST body (`searchGuests`, `searchHouseholds`, `searchInvitations`); query strings carry only ids, enums and numbers; the SPA keeps the search out of its own URL too (UX.md §12) | UX gap G-4, D-66, API.md §A3, §B10; AT-14 |
| TM-I15 | A `VIEWER` reads guests' dietary notes (health or religion, §8.2) | Withheld on the server by role: notes not even selected for a `VIEWER`; `dietaryNotes: null` + `dietaryNotesRedacted: true` on every answer, so existence isn't revealed; `dietaryNotes` entries filtered out of the RSVP history in SQL (`jsonb_path_query_array`, never selected); a notes-only edit shows a `VIEWER` an empty diff, indistinguishable from a no-op save because every `PUT` records a submission (CONC §5 step 7); export `EDITOR`+ | D-57, D-67, D-42, API.md §B10; AT-18 |
| TM-I16 | Guest personal data sent to the AI provider (Anthropic as a sub-processor, §8.1) | Data minimization (D-102): per-request aliases (G1, H1, T1…, never real UUIDs), household groupings, tag names, age groups, takes-a-seat, table numbers/capacities/shapes/positions (with D-115: whether a table may be removed, the tag alias it was created from, and the numbers and positions of the tables it may add, N1…), venue items, rules, pins and the couple's instructions only; with D-116 the side, relation and closeness codes, the couple's relation type names (as `R1…` with the name as written) and links as pairs of guest aliases; never a table name the couple typed or a link label. Never names, emails, phones, notes, dietary notes, meal choices or RSVP data. The instructions box tells couples not to enter personal details. The request's `toString` is redacted; logs carry the suggestion id, token counts and outcome only. The local provider (D-113, `provider: ollama`, development only) sends the same aliased request to an Ollama server on the developer's own machine: nothing leaves the machine as long as `ollama.base-url` points at it, and no third party is a sub-processor | D-102, D-113, SEAT-19; `SuggestionPromptTest`, `SeatingSuggestionIT` (the prompt holds no name, email, note or id), `OllamaSeatingAdvisorTest` (the Ollama body is that prompt and nothing more) |

| TM-I17 | D-119, "Add from contacts": the browser reads the user's phone contacts or a `.vcf` file, so a whole address book could reach the server, the logs or storage | The Contact Picker returns only the contacts the user picks, with only name, email and phone (`properties`); a `.vcf` file is parsed in the browser (no upload). Everything stays in page memory until the user presses "Add N guests": the duplicate check runs in the browser against the guest list the user can already read, never by sending contacts to the server. Only the checked rows' first name, last name, one email and one phone (plus the couple's preset) are sent, to `bulkCreateSoloGuests`; nothing is written to `localStorage`/`sessionStorage`, and the list is dropped when the page closes. The idempotency row stores ids only; no contact data in logs (the request body is never logged) | GST-13…15, API.md §B4; `SoloGuestBatchIT` (stored body has no name, email or phone), `contacts.test.tsx` |
| TM-I18 | D-106: a personal RSVP link, forwarded or leaked, exposes the family; or the holder reads relatives' answers | A personal page shows only its person and the plus-ones they brought: no other member's name or answer (PQ-106: "Only themselves (Recommended)"); same token handling as the household link (256-bit, hashed + sealed, fragment only, never logged, generic 404 for every invalid cause, P1–P4 per link); revoke/regenerate per person; the switch off kills every personal link of the household at once; links die with INV-7, the guest's erasure or deletion, a move to a household without the switch, and retention. The confirmation email goes only to the person's own address. Residual: a holder can still add plus-ones within their own allowance, as the household link can | RSVP-2, INV-10…13, API.md §B7, CONCURRENCY §5a; `PersonalLinkIT` |

### Denial of service
| ID | Threat | Mitigation | Trace |
|---|---|---|---|
| TM-D1 | Flooding the public RSVP endpoints | Buckets P1–P4; 32 KB body limit on the bytes received (chunked bodies included); cheap pre-checks before the DB (format, length) | RSVP-7, API.md §A8; AT-04; D-41 (no edge limit) |
| TM-D2 | Flooding login start (pre-auth session rows) | L1/L2 per IP; expired-session cleanup | ADR-004 risks, HLD §9.2 |
| TM-D3 | Expensive operations (CSV parse, export, dashboard) | W3/W4, row/size limits, `statement_timeout` 60 s on import commit | GST-5, CONC §9 |
| TM-D4 | One long transaction blocks others | `lock_timeout` 5 s → 503 + `Retry-After: 1`, SPA retries once | D-36, CONC §0.3 |
| TM-D5 | One wedding exhausts the daily email quota | W1/W2; queue spreads sends across days | ADR-006 (Resend 100/day), HLD R4 |
| TM-D6 | Cost exhaustion of the paid Claude API (a member requests suggestions in a loop) | `EDITOR`+ only; W6 = 10 per wedding per day; one running suggestion per wedding (partial unique index); at most `max-concurrent` (2) calls in flight server-wide; `max_tokens` 32,000, a 4-minute timeout per attempt and one SDK retry (checked at startup to end before stale-after); stale runs fail after 10 minutes and a run that waited that long never starts its call. Discarding a running suggestion frees the slot but doesn't abort the call in flight (its result is dropped), so a member can have a few paid calls in flight by discarding and re-creating; W6 and the global cap bound that | D-101, D-103, API.md §A8; `SeatingSuggestionIT` |

### Elevation of privilege
| ID | Threat | Mitigation | Trace |
|---|---|---|---|
| TM-E1 | VIEWER writes; EDITOR does owner actions | `minRole` per operation, enforced in `WeddingAccess` inside the tx; no method-security annotations to forget | LLD §3.2, §9.4; AT-08 (matrix §5) |
| TM-E2 | Writes to a read-only wedding | `WRITE` intent → 409 on `ARCHIVED`/`CANCELLED`; only three services may pass `DELETE` and only `MembershipService` `MEMBERSHIP` (ArchUnit R15) | WED-4, D-37, D-47, LLD §3.2; AT-15 |
| TM-E3 | Couple session used on the public chain, or guest token on the BFF chain | Disjoint chains: public is STATELESS with a request-attribute context repository; the BFF chain ignores `Authorization: Invitation` | D-22, LLD §9.1, §9.3; S8, AT-02 |
| TM-E4 | Demoting/removing the last owner, or deleting an account that orphans a wedding | L1 lock + owner count → `last-owner`; account deletion blocked while last `OWNER` of a `PLANNING`/`COMPLETED` wedding elsewhere (D-39). On a read-only wedding the last owner may leave (D-47): the wedding stays with its workspace, read-only, and is anonymized by retention, so account erasure is never stuck | CONC §12, D-39, D-47; T14 |
| TM-E5 | App role escalates in the DB | No `BYPASSRLS`, owns nothing, no role membership | D-21; T4, T11 |
| TM-E6 | Code execution via Java-serialized session attributes (Spring Session JDBC) | Only the app writes session rows; the read-only ops role has no access; DB not exposed. Accepted residual risk (needs DB write access first) | TEN §5 |
| TM-E7 | Open redirect after login/logout used for phishing | Fixed post-login `/app` and fixed `post_logout_redirect_uri` (`/signed-out`, D-68); no redirect parameters | API.md §A14; AT-16 |

### Abuse by legitimate users
| ID | Threat | Mitigation | Trace |
|---|---|---|---|
| TM-A1 | A malicious member bulk-scrapes guest PII | U1 bucket; export `EDITOR`+ and audited; remove member is immediate (checked per request) | GST-7, PRV-5, D-42 |
| TM-A2 | A malicious editor erases or deletes guests | Audited; `VIEWER` can't; owners can remove editors. Erasure is irreversible by design (PRV-3) | PRV-3, PRV-5 |
| TM-A3 | A compromised owner session deletes the wedding | Typed confirmation; CSRF; audit survives (D-20); restore from backup (D-31) | WED-6, D-28 |
| TM-A4 | Account deletion triggered by mistake or stale view | Typed `DELETE` + `previewHash` must match the recomputed preview | PRV-4, LLD §6.8 |
| TM-A5 | The platform used as a spam/phishing relay (invitations to arbitrary addresses, links in `invitationMessage`, co-owner invite floods) | W1/W2 + provider daily quota; fixed template (INV-8), message as plain text, not linkified; no-reply sender with `Reply-To` the couple (A-09); SPF/DKIM/DMARC at deployment | INV-8, A-09, ADR-006, API.md §A8 |

### Mitigation status (audit of 2026-12-22)
From the hardening audit of PR #114, updated with PRs #113 (logs), #120 (TM-I17) and the review-notes cleanup. **Done** = built and covered by the tests in the threat's Trace column (and named here when the audit added them); **gap** = not built yet; **accepted** = a residual risk of §9.

| ID | Status | Notes |
|---|---|---|
| TM-S1 | done; gap | Cookie flags, rotation, 24 h idle / 7 d absolute, back-channel logout (`BffLoginFlowIT`); CSRF cookie SameSite fixed in #114. **Gap:** "account deletion deletes all sessions" waits for `deleteAccount` (PRV-4, not built) |
| TM-S2 | done (config); gap (test) | `google-idp.json.example` never auto-links. **Gap:** the AT-17 realm test against Keycloak |
| TM-S3 | done; gap (test) | Realm brute-force detection and D-43 policy; L1/L2 (`RateLimitsIT`). **Gap:** AT-17 |
| TM-S4…S7 | done | `TokenCodecTest`, `RsvpEndpointIT`, `PersonalLinkIT`, `MemberInviteEndpointIT`, `ForwardedHeadersIT`, `BffLoginFlowIT` |
| TM-T1 | done | `csrf.spa()`, `__Host-XSRF-TOKEN`, SameSite (#114); `MeEndpointIT` (AT-01) |
| TM-T2 | done | `EndpointAuthorizationIT` (#114): every wedding-scoped mapping → 404 for a non-member; `RowLevelSecurityIT` |
| TM-T3…T8, T10, T11 | done | As traced |
| TM-T9 | done | 1 MB / 2,000 rows, strict UTF-8, formula escaping; multipart capped at 1 MB + 64 KB in `application.yml` too (chunked bodies included), besides Caddy's 2 MB and the declared-length check |
| TM-R1…R3 | done | As traced |
| TM-I1 | done | `EndpointAuthorizationIT` (#114) |
| TM-I2…I4, I6…I9, I11…I15 | done | As traced; TM-I7 test extended in #114 |
| TM-I5 | done | `ProblemDetailsAdvice`; `ErrorResponseLeakIT` (#114). Requests the firewall rejects before Spring MVC now get a catalog Problem from `ProblemErrorController` (`no-store`, nosniff). Tomcat's own connector rejections (a malformed request line or header) keep Tomcat's minimal error page, which names nothing |
| TM-I10 | done | Ids-only events (ArchUnit R10), ECS JSON logs with ids only and the logging guards (#113); records that hold personal data print no name, contact or note in `toString` (`PersonalDataToStringTest`) |
| TM-I16 | done | `SuggestionPromptTest`, `SeatingSuggestionIT`, `AiPromptDataMinimizationTest` (#114) |
| TM-I17 | done | `SoloGuestBatchIT`, `contacts.test.tsx` (#120) |
| TM-I18 | done | `PersonalLinkIT` |
| TM-D1, D2, D4…D6 | done | As traced; TM-D1 has no edge limit (D-41, accepted) |
| TM-D3 | done | BFF JSON body cap 256 KB (`RequestBodyLimitFilter`, #114) |
| TM-E1 | done | `EndpointAuthorizationIT` (#114): every §5 "VIEWER 403" operation → 403 `ROLE`, nothing written |
| TM-E2…E5, E7 | done | As traced |
| TM-E6 | accepted | Serialized session attributes (TEN §5), Phase 10 residual |
| TM-A1…A4 | done | As traced |
| TM-A5 | done in the app; gap at deploy | W1/W2 and a plain-text message; SPF, DKIM and DMARC at deployment |

## 5. Authorization matrix

Columns: a session user who is `OWNER`/`EDITOR`/`VIEWER` of the wedding in the path; a signed-in **non-member**; a request with only a **guest token** (`Authorization: Invitation`, no session); **anonymous** (neither). Legend: ✓ allowed on every wedding status (`READ` or `DELETE` intent); **✓ʷ** allowed, but 409 `wedding-archived` on `ARCHIVED`/`CANCELLED` (`WRITE`, D-37); **✓ᵐ** allowed on every status through the `MEMBERSHIP` intent (D-47; `last-owner` rules in API.md §B2); **✓ˢ** only for the caller's own membership (leaving, `MEMBERSHIP` intent, every status), else 403; **✓ᵈ** as ✓, with guests' dietary notes withheld (D-57, see the notes below the table); **404ᵍ** generic `invalid-invitation`; 401 `unauthenticated`; 403 `forbidden`; 404 `not-found`. Rows are keyed by `operationId` (API.md); test AT-08 generates one case per cell and fails if the spec has an operation that is missing here. The two Spring Security endpoints that receive requests outside the spec (logout, back-channel logout) are listed too; login start and callback are top-level redirects covered by L1/L2 and AT-16.

| operationId | OWNER | EDITOR | VIEWER | Non-member | Guest token | Anonymous |
|---|---|---|---|---|---|---|
| **Account (no wedding in path)** | | | | | | |
| `getMe`, `getAccountDeletionPreview`, `deleteAccount`, `createWedding`, `acceptMemberInvite` | ✓ | ✓ | ✓ | ✓ | 401 | 401 |
| `POST /logout` (not an `operationId`) | 302 to Keycloak end-session with a valid CSRF token; 403 `CSRF` without | same | same | same | 403 `CSRF` (no token); with a token 302 to `/` (no session to end) | same as guest token |
| `POST /logout/connect/back-channel/keycloak` (not an `operationId`; Keycloak → app) | n/a: accepts only a logout token signed by the realm (issuer, `aud`, signature via JWKS); anything else is rejected with 400 and ends no session. No session or CSRF involved (S7) | | | | | |
| **Members and invites** | | | | | | |
| `listMembers` | ✓ | ✓ | ✓ | 404 | 401 | 401 |
| `updateMemberRole` | ✓ᵐ | 403 | 403 | 404 | 401 | 401 |
| `removeMember` | ✓ᵐ | ✓ˢ | ✓ˢ | 404 | 401 | 401 |
| `listMemberInvites` | ✓ | 403 | 403 | 404 | 401 | 401 |
| `createMemberInvite`, `revokeMemberInvite` | ✓ʷ | 403 | 403 | 404 | 401 | 401 |
| **Wedding** | | | | | | |
| `getWedding`, `listMealOptions` | ✓ | ✓ | ✓ | 404 | 401 | 401 |
| `updateWedding`, `createMealOption`, `updateMealOption`, `retireMealOption` | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |
| `cancelWedding` | ✓ʷ | 403 | 403 | 404 | 401 | 401 |
| `deleteWedding` | ✓ | 403 | 403 | 404 | 401 | 401 |
| **Guests and households** | | | | | | |
| `listHouseholds`, `searchHouseholds`, `getHousehold`, `listGuests`, `searchGuests`, `getGuest`, `listTags`, `listRelationTypes`, `listGuestLinks` | ✓ | ✓ | ✓ᵈ | 404 | 401 | 401 |
| `createHousehold`, `updateHousehold`, `deleteHousehold`, `createGuest`, `bulkCreateSoloGuests`, `updateGuest`, `deleteGuest`, `bulkTagGuests`, `bulkDeleteGuests`, `moveGuests`, `createTag`, `updateTag`, `deleteTag`, `bulkSetGuestRelations`, `createRelationType`, `updateRelationType`, `deleteRelationType`, `createGuestLink`, `updateGuestLink`, `deleteGuestLink` | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |
| `eraseGuest` | ✓ | ✓ | 403 | 404 | 401 | 401 |
| **Import and export** | | | | | | |
| `createImport`, `commitImport`, `cancelImport` | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |
| `getImport`, `listImportRows`, `exportGuests` | ✓ | ✓ | 403 | 404 | 401 | 401 |
| **Invitations** | | | | | | |
| `listInvitations`, `searchInvitations`, `getInvitation`, `listRsvpSubmissions` | ✓ | ✓ | ✓ᵈ | 404 | 401 | 401 |
| `sendInvitations`, `revealInvitationLink`, `regenerateInvitationLink`, `revokeInvitationLink` | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |
| D-106 personal links: `setPersonalLinks`, `revealPersonalInvitationLink`, `regeneratePersonalInvitationLink`, `revokePersonalInvitationLink` | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |
| D-125 the couple records an answer: `getRecordedRsvp` | ✓ | ✓ | 403 | 404 | 401 | 401 |
| D-125: `recordRsvp` (planning weddings only; 409 wedding-not-planning on a completed wedding) | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |
| **Public RSVP** (session ignored) | | | | | | |
| `getPublicRsvp` | 404ᵍ | 404ᵍ | 404ᵍ | 404ᵍ | ✓ own household (a personal link: only its person and their own plus-ones, D-106); 404ᵍ when the wedding isn't `PLANNING` | 404ᵍ |
| `submitPublicRsvp` | 404ᵍ | 404ᵍ | 404ᵍ | 404ᵍ | ✓ own household (a personal link: only its person and their own plus-ones, D-106); 409 `rsvp-closed` after the deadline; 404ᵍ when not `PLANNING` | 404ᵍ |
| **Dashboard and seating** | | | | | | |
| `getDashboard`, `getSeatingPlan`, `listSeatingAttention`, `getTableSuggestion` | ✓ | ✓ | ✓ | 404 | 401 | 401 |
| `createTable`, `updateTable`, `deleteTable`, `assignSeat`, `moveSeat`, `unassignSeat`, `seatHousehold` | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |
| Seating v2 (D-95…D-99): `updateSeatingPlan`, `createTables`, `deleteEmptyTables`, `createTablesFromHouseholds`, `createTablesFromTag`, `renumberTables`, `createVenueItem`, `updateVenueItem`, `deleteVenueItem` | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |
| AI seating suggestion (D-101…D-104): `getSeatingPreferences`, `listSeatingSuggestions`, `getSeatingSuggestion` | ✓ | ✓ | ✓ | 404 | 401 | 401 |
| `updateSeatingPreferences`, `createSeatingRule`, `deleteSeatingRule`, `createSeatingPin`, `deleteSeatingPin`, `createSeatingSuggestion`, `applySeatingSuggestion`, `discardSeatingSuggestion` | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |
| Seating resets and undo (D-110): `resetSeating`, `resetSeatingByTag`, `restoreSeating` | ✓ʷ | ✓ʷ | 403 | 404 | 401 | 401 |

Notes: **✓ᵈ** = allowed, with guests' dietary notes withheld (D-57): `getHousehold` returns `dietaryNotes: null`, `dietaryNotesRedacted: true` on every answer, and `listRsvpSubmissions` leaves out `dietaryNotes` changes (D-67, API.md §B10); the other operations in those rows carry no notes for any role. The `…/search` operations are POSTs with `READ` intent, so they work on every status and need the CSRF header (AT-01). The "non-member" outcome is also what any member gets for a child id belonging to another wedding (US-02). The 401 for "guest token" holds because the BFF chain never reads `Authorization: Invitation` (TM-E3). `deleteAccount` can still end in 409 `last-owner` (D-39), and `acceptMemberInvite` in 404 `invalid-invite` (D-26), for any caller.

## 6. Keycloak realm hardening

HLD §13 "Phase 4" item; applied in the committed realm export (synthetic users only) and verified by AT-17. Setting names follow the Keycloak Server Administration Guide's sections ("Brute force attacks", "Password policy types", "Default first login flow authenticators", "Detect existing user first login flow"); exact property keys are confirmed when the realm JSON is written in Phase 6.

| Area | Setting | Why |
|---|---|---|
| Registration | Self-registration on; **verify email on**; login with email; username = email, not editable | D-16, IAM-1 |
| Brute force | Detection on, **temporary** lockout: 10 failures, wait increment 1 min, max wait 15 min, failure reset 12 h, quick-login check on (no permanent lockout, which would let anyone lock a victim out) | TM-S3 |
| Password policy | D-43: minimum length 15, maximum ≥ 64, not username, not email, blocklist of common passwords, **no composition rules** (NIST SP 800-63B-4 §3.1.1.2: 15 for single-factor passwords; "SHALL NOT impose other composition rules"; blocklist comparison) [src: https://pages.nist.gov/800-63-4/sp800-63b.html, 2026-12-16]. Hashing: Keycloak default | TM-S3 |
| Google IdP | Trust email **off**; first-broker-login: on an existing account with the same email, **confirm link + verify by re-authentication** (password); never "automatically set existing user"; sync mode "import" | TM-S2, ADR-004 §1 |
| Client `weddingflow-bff` | Confidential; standard flow only (no implicit, no direct access grants, no device flow); PKCE S256 required; exact redirect URI; empty web origins (no CORS); `offline_access` removed from default scopes; back-channel logout URL `https://app.<domain>/logout/connect/back-channel/keycloak` with "session required"; front-channel logout off | ADR-004, LLD §9.2, D-24 |
| Sessions | SSO session idle 24 h, max 7 d (aligned with the app, D-24) | D-24 |
| Admin client | Service account only, role `manage-users` (ADR-004 §8: this can modify any realm user, accepted; secret in env) | asset A6 |
| Admin console | Not reachable through public Caddy routes (ADR-006); operator via SSH tunnel | TB6 |
| Events | Login and admin events on, short expiry (7 days) because they hold email addresses and IPs | Forensics vs minimization |
| Themes | EN/HE login theme (Phase 5); no third-party resources | RSVP-8 spirit |

## 7. API security tests (to be listed in `testing/TEST_STRATEGY.md`)

| ID | Test | Proves |
|---|---|---|
| AT-01 | Every unsafe BFF `operationId` without `X-XSRF-TOKEN` → 403 `CSRF`; with it → not 403 | TM-T1 |
| AT-02 | A couple's session cookie on `/api/v1/public/rsvp` without a token → 404ᵍ, and 0 `spring_session` statements (S8); a guest token on a BFF route → 401 | TM-E3 |
| AT-03 | Seven causes of an invalid link → byte-identical Problem (minus `traceId`) and headers | TM-S4, TM-I4 |
| AT-04 | 10 failed lookups from one IP then 1 more → 429 + `Retry-After`; refill restores the 404. A valid token from that IP is still served (amended by the pre-deploy hardening PR, 2026-12-21: guests behind one carrier-grade NAT address must not lock each other out; was "also for a valid token") | RSVP-7, US-04 |
| AT-05 | Header snapshot of `index.html`, `/rsvp`, `GET /api/v1/users/me`, a Problem: CSP, `Referrer-Policy: no-referrer`, HSTS, nosniff, frame denial, `no-store` | TM-I6, TM-I7, RSVP-8 |
| AT-06 | Cross-origin preflight and simple request → no `Access-Control-Allow-Origin` | TM-I11 |
| AT-07 | Fuzzed bad inputs on every operation → `application/problem+json`, catalog `type`, no `Exception`, `org.`, `SQL`, constraint names | TM-I5 |
| AT-08 | Generated authorization matrix (§5) × every `operationId`, on `PLANNING` weddings | TM-E1, TM-I1 |
| AT-09 | Invite acceptance: unknown, expired, revoked, used, other email, unverified email, **wedding `ARCHIVED` or `CANCELLED`** → identical `invalid-invite`; cancelling or archiving a wedding revokes its pending invites and cancels their queued emails; mismatch emits `INVITE_EMAIL_MISMATCH` | TM-S5, D-26 |
| AT-10 | CSV: non-UTF-8 → 400, 2,001 rows → 400, 1 MB + 1 byte → 413; formula cells escaped in the export (US-03 #3) | TM-T9 |
| AT-11 | `X-Forwarded-For` sent directly to the app port, or by a client through Caddy, doesn't change the rate-limit key | TM-S6 |
| AT-12 | Idempotency: missing key → 400; replay → same status/body; other body → 422; two concurrent identical requests → one set of email rows (CONC §8 a–c) | TM-T8, D-33 |
| AT-13 | Bodies with `role`, `weddingId`, `status`, `origin` or any unknown property → 400, nothing changed | TM-T5 |
| AT-14 | Log scan (HLD §9.1) extended: known invitation and invite tokens appear in no app log, Caddy log or HTTP-exchange record after RSVP, invite acceptance and link reveal; a known guest name used in `searchGuests` appears in none of them either (G-4) | TM-I2, TM-I14 |
| AT-15 | Every `✓ʷ` operation on an `ARCHIVED` and a `CANCELLED` wedding → 409 `wedding-archived`; `deleteWedding`, `eraseGuest`, `exportGuests`, `updateMemberRole` and `removeMember` (incl. the last `OWNER` leaving) succeed; account deletion of the last `OWNER` of such a wedding in another workspace succeeds | TM-E2, D-37, D-47 |
| AT-16 | Login and logout ignore any redirect parameters; post-login lands on `/app` | TM-E7 |
| AT-17 | Realm checks against Keycloak in Testcontainers: Google first-login with an existing email doesn't link without re-authentication; 10 bad passwords → temporary lockout; weak password rejected | TM-S2, TM-S3 |
| AT-18a | D-125, recorded answers: a `VIEWER` gets 403 on `getRecordedRsvp` (it carries dietary notes) and `recordRsvp`; a member of another wedding gets 404 through either wedding's path and nothing is written; the recorder in the history is the session's user, never a body field (`RecordRsvpIT`) | TM-E1, TM-I1, TM-I15 |
| AT-18 | Dietary notes by role (D-57): a household with one note and one attending member without; as `VIEWER`, `getHousehold` returns `dietaryNotes: null` and `dietaryNotesRedacted: true` for both members (identical shape), and `listRsvpSubmissions` contains no `dietaryNotes` change; **notes-only resubmission:** the household saves again changing only a note, then saves once more with no change; as `VIEWER` both new submissions show `changes: []` (identical); as `EDITOR` the first shows the `dietaryNotes` change and the second `[]`; as `EDITOR` and `OWNER` the note and the change are present and `dietaryNotesRedacted` is `false`; no response of `listGuests`/`searchGuests` contains a note for any role | TM-I15 |

## 8. Data privacy (GDPR baseline, D-03)

### 8.1 Roles
For guest data the couple is the **controller** and WeddingFlow the **processor** (A-10, not yet legally reviewed); the RSVP page's privacy notice says so (PRV-6). For account data (couple members' email, name, sign-in) WeddingFlow is the controller. Sub-processors in the demo: the VM host (ADR-006), the email provider (Q-08), Anthropic (the Claude API, only when the operator sets `ANTHROPIC_API_KEY` and a couple asks for an AI seating suggestion; it receives the aliased plan and couple-authored text of D-102, never guest names or contacts), off-site object storage for backups, Google only for users who choose Google sign-in.

### 8.2 PII inventory
The authoritative column-level inventory, with the erasure and retention action for each column, is [DATABASE_DESIGN §6](../database/DATABASE_DESIGN.md#6-pii-inventory-and-retention). API-level additions:
- The public `RsvpPage` exposes only the household's names, answers and the wedding's public details; never contact details or notes (API.md §B7).
- `Me`, `Member` and `DeletionPreview` expose co-members' display names and emails only to members of the same wedding.
- `invitationMessage` and the couple's names/venue are couple data shown to their guests by design.
- The AI seating suggestion (D-102) sends the AI provider (Anthropic, with the Claude provider) the aliased plan: household groupings, tag names, age groups, takes-a-seat, tables, venue items, rules, pins and the couple's free-text instructions. Tag names, relation type names (D-116), venue labels and instructions are couple-authored text and go as written; link labels never go; the UI tells couples not to put personal details in them (UX.md §6.10a). The draft stored back (`seating_suggestion.result`) holds ids and the AI's notes with aliases replaced; it never holds names. With the local Ollama provider (D-113, development only) the same request goes to a model on the developer's machine and nothing leaves it; pointing `ollama.base-url` at another host would send the plan there, so it is meant for `localhost` or the Docker host only.
- **Add from contacts (D-119):** the phone's contacts or a `.vcf` file are read in the browser only; only the contacts the user checks, and of them only the name, one email and one phone, are sent and stored, as ordinary guests (TM-I17). Nothing else from the address book is kept anywhere.
- Dietary notes may reveal health or religion (GDPR Art. 9 categories). Mitigations: optional, 500 chars, UI warning (PRV-1), nulled on erasure and retention; in the portal readable by `EDITOR`+ only (D-57: `getHousehold`, the RSVP history, the export; TM-I15). Not encrypted at column level (accepted; disk encryption is a Phase 10 item).

### 8.3 Data-subject rights mapping
| Right | Guest (request goes to the couple, the controller) | Account holder (WeddingFlow is controller) |
|---|---|---|
| Access (Art. 15) | `exportGuests` (GST-7) — the couple extracts the guest's rows; the guest sees their household's data on the RSVP page | `getMe`; their weddings' data through the app. Gap: no single "export my account" file (§9) |
| Rectification (Art. 16) | `updateGuest`/`updateHousehold`; the guest edits their answers until the deadline (RSVP-5) | Profile name/email are managed in Keycloak (account console) and copied at next login (IAM-3) |
| Erasure (Art. 17) | `eraseGuest` (PRV-3, also on `ARCHIVED`/`CANCELLED`, D-37); `deleteGuest`/`deleteHousehold`; whole wedding `deleteWedding` (WED-6) | `deleteAccount` (PRV-4, D-17, D-39; never stuck behind a read-only wedding, D-47) |
| Portability (Art. 20) | `exportGuests` CSV (GST-7) | Weddings' CSV exports |
| Restriction / objection (Art. 18/21) | No feature; the couple can stop processing by erasing or deleting | Delete account |
| Automated decisions (Art. 22) | None: the AI seating suggestion is a draft a couple member previews and applies (D-103); nothing about a guest is decided automatically | None |

### 8.4 Retention (summary; sources in brackets)
| Data | Retention |
|---|---|
| Guest PII | Anonymized 12 months after the event; `CANCELLED`: after the earlier of cancellation and event date (D-11, D-23, OPERATIONS §3) |
| RSVP history (`rsvp_submission`) | Deleted at retention; scrubbed on erasure (DBD §6) |
| Import previews | Nulled on commit/cancel; deleted after 24 h |
| AI seating suggestions (`seating_suggestion`, ids and AI notes) | Finished ones deleted 30 days after creation (at the wedding's next request); with the wedding (D-102) |
| Email queue rows (recipient addresses) | 90 days after finishing |
| Closed co-owner invites | 30 days after closing |
| Idempotency rows | 24 h |
| Sessions | 24 h idle / 7 d absolute (D-24) |
| Audit log (ids only) | 24 months (D-30) |
| Event publications | Completed ones purged after 7 days (HLD §6.4) |
| Keycloak events | 7 days (§6) |
| Application logs | No PII by rule; Docker log rotation (ADR-006), proposal ≤ 14 days |
| Backups | 14 daily + 8 weekly ≈ 8 weeks, disclosed in the privacy notice; retention re-run after every restore; erasures replayed from `GUEST_ERASED` audit rows when possible (D-31) |

### 8.5 Privacy by design in the API
Data minimization in responses (public page, list items without notes); no IP or device stored for guests (DBD §4.4); PII never in URLs (ids only; tokens in the fragment; invite tokens in the body; name search in a POST body, G-4, D-66, TM-I14); no PII in events, audit, idempotency bodies or Problem `detail`; exports and link reveals audited.

## 9. Accepted residual risks
| Risk | Why accepted | Revisit |
|---|---|---|
| A forwarded RSVP link gives full household access (D-07) | No guest accounts by design; regenerate/revoke and expiry limit it | If abuse is reported |
| Timing difference between malformed/expired/unknown tokens | Reveals nothing secret; bounded by P2 | — |
| No edge (Caddy) rate limiting (D-41) | App buckets cover the MVP; a custom Caddy build is a supply-chain decision | Phase 10 |
| Rolled-back or denied actions leave no audit row | Security log events cover them (HLD §4.2) | — |
| Spring Session stores JDK-serialized attributes | Exploitation requires DB write access | Phase 10 hardening |
| Up to 24 h of erasures can be undone by a full restore when the old DB is lost (D-31) | Disclosed | Before real users |
| P2 (failed lookups per IP) also blocks valid guests behind the same carrier-grade NAT for up to 10 minutes (US-04 is applied literally) | Demo scale; a 256-bit token makes the attack pointless, so P2 could be relaxed or keyed by IP + token prefix if real users report it | Phase 10 |
| A read-only wedding can end with no `OWNER` member after its last owner leaves (D-47) | It stays with its workspace, read-only, is anonymized by retention and deleted with the workspace owner's account | — |
| No self-service "export my account" file for account holders | Account data is minimal (profile from Keycloak, memberships visible in the app) | Before real users |
| `manage-users` service account can modify any realm user | Keycloak's coarsest fitting role; secret only in env | Phase 10 |
| Couples may type personal details into the AI instructions, tag names or venue labels, which go to Anthropic as written (D-102) | Couple-authored text the couple chose to send; the UI warns next to the box; the text is capped at 2,000 characters and used for that one request; filtering names out of free text is unreliable | Before real users (Anthropic DPA and zero-retention terms reviewed with A-10) |
