# Local seed data

Synthetic data for the **local** stack only (`docker compose --profile stack up -d --wait`, README "Run the full stack"). Every name is invented, every address is on a reserved test domain (`.test`, `.example`), and no phone numbers are set. None of these scripts may point at a shared or deployed environment.

| Command | What it does |
|---|---|
| `infra/seed/create-user.sh <email> [first] [last]` | One Keycloak user with a verified email and a local-only password, signed in once so the app's user row exists. |
| `infra/seed/seed.sh` | Three users (Alice, Ben, Carol) and the small "Seed wedding: Alice and Ben" with four households, a co-owner and an editor (through the real invite emails in Mailpit). Needs `curl`, `jq`. |
| `pnpm --dir web seed:demo` | The demo wedding below: a realistic wedding of about 120 guests, for trying the app or showing it. Needs Node 26 (no `pnpm install`). |

All three sign in through the real BFF login (authorization code flow, the session cookie and the CSRF double submit) and use the public REST API, so every authorization rule, invariant, domain event, rate limit and audit entry applies exactly as in the app. No SQL, no migrations.

## The demo wedding (`pnpm --dir web seed:demo`)

```sh
pnpm --dir web seed:demo            # create it, or complete what is missing
pnpm --dir web seed:demo --reset    # delete the demo wedding, then create it again
pnpm --dir web seed:demo --delete   # delete the demo wedding only
```

Then sign in at http://localhost:8088 as `alice.seed@example.test` / `seed-alice-local-stack-only` and open **Demo wedding: Maya & Daniel**.

- **Owner:** the seed user `alice.seed@example.test`. The script runs `create-user.sh` for her first (created if missing, password set to the documented one), so it works on a fresh stack with or without `seed.sh`.
- **Idempotent:** a second run finds the wedding by name and creates only what is missing: households by name, RSVPs only for households (or people) without an answer, venue items and tables only when the plan has none, seats only for guests not yet seated, the rule and the pin only when there are none. It never edits what is there, so to get the original state back after playing with it, use `--reset`.
- **`--reset` / `--delete`** delete only the wedding named "Demo wedding: Maya & Daniel" that Alice owns (the app's own deletion, `POST …/deletion` with the name as confirmation). Other weddings, including the `seed.sh` one, are untouched.
- **Rate limits:** each full run reveals about 53 invitation links, and W5 (API.md §A8) allows 300 an hour per user, so about five `--reset` runs in an hour exhaust it. On a 429 the script waits `Retry-After` (at most 120 s) and tries again, up to 20 times per request, then fails; wait for the hour to pass. Every reveal is audited (`LINK_REVEALED`), so the demo wedding's audit log shows them.
- **Local only:** it refuses any origin other than `http://localhost`, `127.0.0.1` or `[::1]`, and any redirect off this machine.
- **Another copy of the stack:** `WF_STACK_PORT` (or `WF_DEMO_URL=http://localhost:<port>`) and `COMPOSE_PROJECT_NAME`, as for `up`.

What it creates:

| Area | Content |
|---|---|
| Wedding | "Demo wedding: Maya & Daniel", about 200 days ahead, RSVP deadline 30 days before, meal options Meat, Fish and Vegetarian |
| Guests | 121 in 56 households: families of 2–6 with children and three infants (Ella Brennan needs a seat of her own, D-19), couples, and solo guests (D-112); a few families and guests with Hebrew names, to show right-to-left text |
| Tags | School friends, Work, Army, Neighbors, Bride's family, Groom's family |
| Plus-ones | Per-person allowances (D-106) on several adults, seven of them already named in the RSVP ("+1"); one household-level pool (the Novaks) |
| Personal links | On for the Whitaker family (five adults, D-106); four answered through their own personal links, one hasn't answered |
| RSVPs | Saved through the guests' own links (`/api/v1/public/rsvp`), as guests would: 86 attending (71 %), 17 declined (14 %), 18 no answer (15 %); some generic dietary notes ("vegetarian", "gluten-free", "vegan", "no nuts") |
| Venue | Stage, dance floor, bar (turned 90°) and entrance; 12 tables: the couple's table (number 1, rectangular), round tables of 8 and 10, rectangular tables of 10 and 12, three of them turned |
| Seating | 45 of the 86 attending guests seated (the couple, both families' tables, school, work and army friends); the rest are left for the seating page and the AI assistant |
| AI assistant | One keep-apart rule (Jonah Price and Ethan Cole), one pin (the Navarro family near the dance floor) and short free-text instructions. Running a suggestion needs an AI provider (README, `.env.example`) |

**TODO (D-116):** guest relations (side, relation, closeness and guest links) are on the open PR #106 (`feat/guest-relations`). Once it merges, the demo data should set them too (the `TODO(D-116)` in `web/scripts/seed-demo.ts`).

The script is `web/scripts/seed-demo.ts`: TypeScript run by Node 26's type stripping, with no packages (Node's `fetch` and a small cookie jar). `pnpm --dir web lint` and `pnpm --dir web typecheck` check it.
