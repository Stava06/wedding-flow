# ADR-006 — Hosted demo topology and cost (target decided as D-25; compares Q-08)

| | |
|---|---|
| Status | **Accepted** (2026-12-16, Phase 1 gate approved by the owner). Nothing provisioned, nothing bought |
| Related | D-02 (≤ $20/month), D-06, D-08, D-09; PRD §6 (Availability, Cost); [HLD §11](../architecture/HLD.md#11-deployment-topology); [ADR-002](ADR-002-technology-stack.md), [ADR-004](ADR-004-authentication.md) |

## Context
The hosted demo runs: the Spring Boot app (one JVM), **Keycloak** (a second JVM; Keycloak's sizing guide gives about **1,250 MB RAM** as the base per instance, heap = 70% of the container limit plus about 300 MB non-heap; see ADR-002), PostgreSQL 18 (small: < 1 GB of data, two databases), the static SPA, and transactional email (a few hundred emails/month). It must cost ≤ $20/month (D-02), keep **SPA and API on one origin** (ADR-004), meet RPO ≤ 24 h / RTO ≤ 4 h with a tested restore (PRD §6), and use synthetic data only. Object storage isn't needed by the MVP's features (there are no uploads; CSV import is parsed in memory). It is needed only as an off-site backup target.

Minimum memory budget (working figures, to be confirmed in Phase 10 load tests): app about 1 GB (heap capped at about 512–768 MB), Keycloak about 1.25 GB, Postgres about 0.5 GB, Caddy and OS about 0.5 GB, so **about 3.3 GB plus headroom**.

## Problem
Pick a topology that fits the budget with Keycloak's memory needs, without free tiers that expire or pause, and with acceptable demo UX (no 20-second JVM cold starts on login).

## Price data (all checked 2026-12-15/16; prices excl. VAT)

| Item | Price | Source |
|---|---|---|
| Hetzner CX23 (x86, 2 vCPU / 4 GB / 40 GB) | €5.99/mo incl. IPv4 | https://www.hetzner.com/cloud/cost-optimized/ |
| Hetzner CX33 (x86, 4 vCPU / 8 GB / 80 GB) | €8.99/mo incl. IPv4 | same. **Shown as "currently unavailable"** for all cost-optimized plans on 2026-12-16 |
| Hetzner CAX21 (Arm, 4 vCPU / 8 GB / 80 GB) | €10.99/mo incl. IPv4 | same (also shown as unavailable) |
| Hetzner backups | "20% of the price of the server", 7 slots. Primary IPs are billed as separate items, so the base is the price **without** IPv4: about €1.70 for CX33 | https://docs.hetzner.com/cloud/billing/faq/ |
| Hetzner Regular Performance (CPX) | 8 GB CPX32: €30.49 (HEL1) / €35.99 (FSN1/NBG1). **Also shown as "currently unavailable"** on 2026-12-16 | https://www.hetzner.com/cloud/regular-performance/ |
| OVHcloud VPS-2 (4 vCores / 8 GB / 75 GB) | "from" **€7.21/mo excl. VAT** (EU site) / $8.50 (US site); commitment or promotional terms not shown on the page | https://www.ovhcloud.com/en-ie/vps/ ; https://www.ovhcloud.com/en/vps/ |
| DigitalOcean droplet 2 GB / 4 GB | $12 / $24 per month | https://www.digitalocean.com/pricing/droplets |
| Oracle Always Free Ampere A1 | 1,500 OCPU-hours + 9,000 GB-hours per month, i.e. 2 OCPU / 12 GB running continuously, home region only; **idle instances can be reclaimed** (CPU, network and memory < 20% over 7 days) | https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm |
| Fly.io shared-cpu-1x 1 GB | $6.70/mo (cheapest regions); extra RAM $6/GB/mo; shared-cpu-2x 2 GB $13.39/mo; volumes $0.15/GB; shared IPv4 free, dedicated IPv4 $2/mo (optional); egress $0.02/GB in North America and Europe | https://docs.fly.io/about/pricing |
| Fly.io Managed Postgres "Developer" | $4/mo (256 MB, 1 GB storage); next tier $38/mo | https://docs.fly.io/mpg |
| Render web service 512 MB / 2 GB | $7 / $25 per month; free Postgres is **deleted after 30 days** (+14-day grace) | https://render.com/pricing ; https://render.com/docs/free |
| Railway | Hobby $5/mo incl. $5 usage; RAM $10/GB/mo, CPU $20/vCPU/mo | https://railway.com/pricing |
| Neon free | 1 GB storage, 100 CU-hours/project/month, always scales to zero after 5 min idle | https://neon.com/pricing |
| Supabase free | 500 MB DB; **pauses after 7 days of inactivity** | https://supabase.com/pricing |
| Cloudflare Pages free | 500 builds/mo | https://developers.cloudflare.com/pages/platform/limits/ |
| Cloudflare R2 | 10 GB-month free, free egress. Enabling R2 may require a payment method on file (stated in the PR review; the pricing page itself doesn't say, so confirm when provisioning) | https://developers.cloudflare.com/r2/pricing/ |
| Backblaze B2 | first 10 GB free; $6.95/TB/mo | https://www.backblaze.com/cloud-storage/pricing |

Not costed: the **domain name** (needed for TLS and for an email sending domain with SPF/DKIM/DMARC; depends on Q-01) and **exchange rates** (€ → $ is approximate).

## Alternatives

| | A. **Single 8 GB VM + Compose** (recommended) | B. Fly.io (app + Keycloak) + managed/serverless Postgres | C. Railway or Render PaaS | D. Oracle Always Free VM |
|---|---|---|---|---|
| Layout | Caddy + app + Keycloak + Postgres 18 on one VM (OVH VPS-2, or Hetzner CX33/CAX21 if in stock); SPA served by Caddy | App machine 1 GB (serves the SPA too, for same origin) + Keycloak machine about 2 GB + Fly MPG Developer or Neon free | App + Keycloak + Postgres services | Same as A on a free 12 GB Arm VM |
| Compute + DB | €7.21 (OVH) or €8.99–10.99 (Hetzner, if in stock) | $6.70 + about $12.70 + $4 = **about $23.40** before the included-usage allowance; about $19.40 with Neon free | Railway: about 2.75 GB × $10 = **about $27.50** RAM alone. Render: Keycloak needs the $25 2 GB tier | $0 |
| Backups | +20% (Hetzner, optional) + pg_dump → R2/B2 free | MPG/Neon built-in (limits vary) + pg_dump | Plan-dependent | pg_dump → R2 |
| Email | Free-tier provider (below) | same | same | same |
| **Estimated total** | **≈ €7–13/month excl. VAT (≈ $8–15)** | **≈ $19–24/month**, borderline | **> $25/month**: over budget | **$0**, but fragile |
| Same origin | ✓ trivially (Caddy) | ✓ if the app serves the SPA; Cloudflare Pages would need a proxy for `/api` | ✓ similar to B | ✓ |
| Keycloak UX | Always warm | Always on (scale-to-zero would mean multi-second JVM cold starts during login) | Always on | Always warm |
| Ops burden | **Highest**: OS patching, firewall, TLS (automatic with Caddy), backups, monitoring are ours | Low–medium | Low | Same as A, plus reclamation risk and account or capacity issues |
| Portfolio value | Shows real ops: Compose, backups, restore drill | Shows PaaS skills | — | — |
| Lock-in | None (any VM) | Medium (Fly config) | Medium | Oracle account |

Rejected outright:
- **Neon or Supabase free tier as the only DB for Keycloak:** Supabase pauses after 7 idle days. Neon's mandatory scale-to-zero adds cold-start latency to every first login after 5 idle minutes, and the 100 CU-hour cap is shared with the app.
- **Render free Postgres:** deleted after 30 days.
- **SPA on Cloudflare Pages with the API on another host without a same-origin proxy:** breaks the BFF cookie model (ADR-004).

## Decision
**Option A:** one 8 GB VM running Docker Compose. Preference order:
1. **OVHcloud VPS-2** (€7.21/month excl. VAT). This is the practical primary choice, because every Hetzner cloud plan showed as "currently unavailable" on 2026-12-16. Its contract terms (commitment, renewal price, setup fee) must be read before buying.
2. Hetzner CX33 (x86, €8.99) or CAX21 (Arm, €10.99), **if** they are in stock at provisioning time. All the images we use have arm64 builds, but this must be checked for each pinned tag. Hetzner's Regular Performance line is **not** a fallback: it showed the same "unavailable" notice, and its 8 GB plan (€30.49+) is over budget.
3. Fallback: Option B on Fly.io, accepting about $20/month.

Configuration (decided at provisioning, Phase 10; listed here for costing):
- Compose services: `caddy` (TLS via ACME, `app.<domain>` → SPA + `/api`/`/oauth2`/`/login`/`/logout` → app; `auth.<domain>` → Keycloak, with the admin console path blocked publicly; *(Amended by D-41 / Phase 4, 2026-12-16: the standard Caddy image, no edge rate limiting, because `rate_limit` needs the third-party `caddy-ratelimit` module and a custom `xcaddy` build; Caddy keeps only `request_body max_size`; the app's buckets are the only rate limiting in the MVP, API.md §A8; revisit in Phase 10)*), `app` (`-XX:MaxRAMPercentage` with a container memory limit of about 1.25 GB), `keycloak` (`start --optimized`, a pre-built image, about 1.5 GB limit), `postgres:18-alpine` (about 1 GB limit, a volume). Only ports 80/443 (and SSH restricted by key and firewall) are exposed.
- **Backups:** nightly `pg_dump -Fc` of each database (`weddingflow`, `keycloak`) plus `pg_dumpall --globals-only` (roles), encrypted with `age` and uploaded to Cloudflare R2's free tier (10 GB), or Backblaze B2 (first 10 GB free) if R2's account requirements are a problem. Keep 14 daily and 8 weekly copies. Optionally provider snapshots or backups (Hetzner +20%) for fast whole-VM restore. A **restore drill** onto a fresh VM before the public demo satisfies RTO ≤ 4 h and RPO ≤ 24 h.
- **Secrets** (DB passwords, Keycloak client secret, token encryption keys, email API key) live in a root-only `.env` on the VM, never in git. Moving to a secret manager is a later concern.
- **Estimated monthly cost:** €7.21 (OVH) to €10.99 (Hetzner CAX21) server + up to about €2.10 provider backups (optional) + €0 object storage + €0 email = **about €7–13/month excl. VAT (about $8–15)**, leaving headroom under $20. The domain is extra (Q-01).

### Email provider (Q-08)

| Provider | Free tier (checked 2026-12-15/16) | Bounce webhooks | Idempotency | Source |
|---|---|---|---|---|
| **Resend** | 3,000/month, **100/day**, 3 domains | Yes (1 endpoint on free) | **Yes**: `Idempotency-Key` header (24 h retention); `Resend-Idempotency-Key` header over SMTP | https://resend.com/pricing ; https://resend.com/docs/dashboard/emails/idempotency-keys |
| Mailgun | 100/day, 3,000/month, 1 domain | Yes | Not checked | https://www.mailgun.com/pricing/ |
| Amazon SES | $0.10 per 1,000 (à la carte); new-account credits | Through SNS/event publishing (not shown on the pricing page) | Not checked | https://aws.amazon.com/ses/pricing/ |
| Postmark | 100/month free; $15/month for 10k | Not verified per plan | Not checked | https://postmarkapp.com/pricing |
| Brevo | 300/day (confirmed by the PR review against the pricing page on 2026-12-16; my own fetch didn't render it) | Not checked | Not checked | https://www.brevo.com/pricing/ |

**Proposal:** **Resend free** for the demo. Its idempotency key closes the duplicate-send window in HLD §6.3 (INV-4, risk R5), it has webhooks, and it works over both API and SMTP (Keycloak needs SMTP). **SES** is the candidate for a real product (cheapest at volume). The `EmailTransport` abstraction (NTF-1) keeps the switch cheap. **The 100/day cap** means a 180-household invitation batch spreads over two days. The email worker must respect a configurable daily quota and keep the rest queued (risk R4).

## Rationale
A single VM is the only option that leaves comfortable headroom for two JVMs under $20, keeps Keycloak warm, gives same origin for free, and mirrors the local Compose setup (dev/prod parity). The ops burden is real, but it is small for a demo and is part of the portfolio story (backups, restore drill, hardening in Phase 10).

## Consequences
- We operate the OS: unattended security upgrades, SSH hardening, a firewall, Docker log rotation, disk alerts. A Phase 10 checklist covers them.
- Single host = single point of failure. Accepted (PRD §6: no SLA).
- Observability stays minimal: structured logs on disk with rotation, Actuator health, and an external uptime check (a free-tier service, chosen in Phase 10).
- CI/CD later: build images in GitHub Actions, push to GHCR, deploy with `docker compose pull && up -d` over SSH. Details in Phase 10.

## Risks
- **Stock:** on 2026-12-16 Hetzner showed both its Cost-Optimized and Regular Performance plans as "currently unavailable", and it raised prices for new orders in 2026. That's why OVH is ranked first.
- **OVH terms:** the "from" price may depend on commitment length or be introductory. Read the terms before buying; if the real price is above about €12, re-rank.
- **4 GB is too tight** (Keycloak's 1.25 GB base plus the app plus Postgres). Don't choose a 4 GB plan unless the Phase 10 load test proves it works.
- **Email free-tier caps and deliverability** (R4). SPF/DKIM/DMARC on the sending domain are required.
- **Price changes:** re-check every price at provisioning time. This ADR's figures are a snapshot.

## Status
Accepted — Phase 1 architecture gate approved by the owner on 2026-12-16 (with decisions D-20…D-25). This fixes the deployment *target* only: provisioning itself still needs separate owner approval (CLAUDE.md: paid services, cloud resources; Phase 10).
