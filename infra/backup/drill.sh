#!/usr/bin/env bash
# Restore drill: proves backup.sh and restore.sh end to end on a THROWAWAY Compose project, never
# on your stack. Design: docs/database/OPERATIONS.md §2.2 ("Restore test") and §2.4.
#
#   infra/backup/drill.sh [--with-keycloak]
#
# 1. Starts postgres (and with --with-keycloak, Keycloak, which imports the synthetic realm) in
#    the Compose project `wf-drill` (WF_DRILL_PROJECT), on its own volume and random local ports,
#    with throwaway passwords generated for this run and never printed.
# 2. Runs the `migrate` service (Flyway as wf_owner) from the local image weddingflow-app:local
#    (build it first: docker compose --profile stack build migrate).
# 3. Seeds a little synthetic data with SQL (one wedding, households, guests, tags; reserved
#    .test addresses only).
# 4. backup.sh twice with --keep 1 (the prune must leave one folder).
# 5. Two refusals: restore into the live `weddingflow` without --force, and a restore of a copy
#    with a tampered dump (checksum mismatch).
# 6. restore.sh into a new database (and Keycloak's too with --with-keycloak); then --force over
#    that copy after changing it; then an independent count of every table in the source and the
#    restored database.
# 7. Tears the project down with `down -v` (its own volume only), also on failure.
#
# WF_DRILL_REQUIRE_LATEST=1 fails the drill when the image's latest migration is older than the
# repository's (CI sets it; locally a stale image only warns).
set -euo pipefail
WF_SCRIPT=drill
# shellcheck source=infra/backup/lib.sh
source "$(dirname "$0")/lib.sh"

with_keycloak=false
case "${1:-}" in
  "") ;;
  --with-keycloak) with_keycloak=true ;;
  -h|--help) sed -n '2,/^set -euo/p' "$0" | sed '$d; s/^# \{0,1\}//'; exit 0 ;;
  *) die "unknown argument: $1 (see --help)" ;;
esac
require_tools docker openssl

export COMPOSE_PROJECT_NAME=${WF_DRILL_PROJECT:-wf-drill}
[[ "$COMPOSE_PROJECT_NAME" != weddingflow ]] || die "the drill never runs in the project 'weddingflow'"
[[ "$COMPOSE_PROJECT_NAME" =~ ^[a-z0-9][a-z0-9_-]*$ ]] || die "WF_DRILL_PROJECT must be a Compose project name"
docker image inspect weddingflow-app:local >/dev/null 2>&1 \
  || die "no local image weddingflow-app:local; build it: docker compose --profile stack build migrate"

# Throwaway values for this run only (the shell environment beats a .env file in Compose).
rnd() { openssl rand -hex 16; }
export POSTGRES_PASSWORD WF_OWNER_PASSWORD WF_APP_PASSWORD WF_READONLY_PASSWORD KEYCLOAK_DB_PASSWORD \
  KEYCLOAK_ADMIN_USER KEYCLOAK_ADMIN_PASSWORD WF_OIDC_CLIENT_SECRET WF_TOKEN_KEYS
POSTGRES_PASSWORD=$(rnd); WF_OWNER_PASSWORD=$(rnd); WF_APP_PASSWORD=$(rnd)
WF_READONLY_PASSWORD=$(rnd); KEYCLOAK_DB_PASSWORD=$(rnd); KEYCLOAK_ADMIN_USER=drill-admin
KEYCLOAK_ADMIN_PASSWORD=$(rnd); WF_OIDC_CLIENT_SECRET=$(rnd)
WF_TOKEN_KEYS="drill-1:$(openssl rand -base64 32)"
# Port 0 = a free port chosen by Docker; nothing here needs a fixed one. Keycloak's port also
# names its issuer URL, so it gets a fixed, unusual one.
export WF_POSTGRES_PORT=0 WF_KEYCLOAK_PORT=${WF_DRILL_KEYCLOAK_PORT:-28180}

work=$(mktemp -d)
teardown() {
  local status=$?
  log "tearing down Compose project $COMPOSE_PROJECT_NAME (down -v: its own volume only)"
  docker compose --profile stack down -v --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$work"
  if (( status == 0 )); then log "DRILL PASSED in $(( $(date +%s) - drill_started )) s"; else log "DRILL FAILED"; fi
}
drill_started=$(date +%s)
trap teardown EXIT

step_started=0
step() { step_started=$(date +%s); log "== $*"; }
step_done() { log "   ok ($(( $(date +%s) - step_started )) s)"; }

if [[ -n "$(docker compose ps -a -q 2>/dev/null)" ]]; then
  log "removing a leftover $COMPOSE_PROJECT_NAME project from an earlier run"
  docker compose --profile stack down -v --remove-orphans >/dev/null 2>&1
fi

step "1. start postgres$($with_keycloak && echo ' and keycloak') (project $COMPOSE_PROJECT_NAME)"
services=(postgres)
$with_keycloak && services+=(keycloak)
docker compose up -d --wait --quiet-pull "${services[@]}" >"$work/up.log" 2>&1 \
  || { tail -n 20 "$work/up.log" >&2; die "the services did not become healthy"; }
step_done

step "2. migrate (Flyway as wf_owner, image weddingflow-app:local)"
docker compose --profile stack run --rm --no-deps migrate >"$work/migrate.log" 2>&1 \
  || { tail -n 30 "$work/migrate.log" >&2; die "the migrate service failed"; }
applied=$(pg_psql weddingflow -c "SELECT version FROM platform.flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")
latest=$(find backend/src/main/resources/db/migration -name 'V*__*.sql' | sed -E 's|.*/V([0-9]+)__.*|\1|' | sort -n | tail -n 1)
log "   Flyway version $applied applied (repository: V$latest)"
if [[ "$applied" != "$latest" ]]; then
  [[ "${WF_DRILL_REQUIRE_LATEST:-}" == 1 ]] && die "the image is older than the repository's migrations"
  log "   warning: the local image is older than the repository; rebuild it to drill the latest schema"
fi
step_done

step "3. seed synthetic data (SQL as postgres)"
pg_psql weddingflow >/dev/null <<'SQL'
BEGIN;
INSERT INTO identity.app_user (id, issuer, subject, email, email_verified, display_name) VALUES
  ('019b0000-0000-7000-8000-000000000001', 'http://drill.test/realms/weddingflow', 'drill-dana', 'dana.drill@example.test', true, 'Dana Drill'),
  ('019b0000-0000-7000-8000-000000000002', 'http://drill.test/realms/weddingflow', 'drill-alex', 'alex.drill@example.test', true, 'Alex Drill');
INSERT INTO identity.workspace (id, name, personal_for_user_id) VALUES
  ('019b0000-0000-7000-8000-000000000011', 'Dana Drill', '019b0000-0000-7000-8000-000000000001');
INSERT INTO identity.workspace_member (workspace_id, user_id, role) VALUES
  ('019b0000-0000-7000-8000-000000000011', '019b0000-0000-7000-8000-000000000001', 'OWNER');
INSERT INTO wedding.wedding (id, workspace_id, display_name, partner1_name, partner2_name, event_date, time_zone, currency) VALUES
  ('019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000011', 'Drill wedding', 'Dana', 'Alex', DATE '2027-06-01', 'Asia/Jerusalem', 'ILS');
INSERT INTO wedding.wedding_member (wedding_id, user_id, role) VALUES
  ('019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000001', 'OWNER'),
  ('019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000002', 'OWNER');
INSERT INTO guest.household (id, wedding_id, display_name, contact_email) VALUES
  ('019b0000-0000-7000-8000-000000000031', '019b0000-0000-7000-8000-000000000021', 'The Levi family', 'levi@example.test'),
  ('019b0000-0000-7000-8000-000000000032', '019b0000-0000-7000-8000-000000000021', 'Noa Cohen', NULL),
  ('019b0000-0000-7000-8000-000000000033', '019b0000-0000-7000-8000-000000000021', 'The Smith family', 'smith@example.test');
INSERT INTO guest.guest (id, wedding_id, household_id, first_name, last_name, age_group, needs_seat, name_key) VALUES
  ('019b0000-0000-7000-8000-000000000041', '019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000031', 'Avi', 'Levi', 'ADULT', true, 'avi levi'),
  ('019b0000-0000-7000-8000-000000000042', '019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000031', 'Maya', 'Levi', 'ADULT', true, 'maya levi'),
  ('019b0000-0000-7000-8000-000000000043', '019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000031', 'Tom', 'Levi', 'INFANT', false, 'tom levi'),
  ('019b0000-0000-7000-8000-000000000044', '019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000032', 'Noa', 'Cohen', 'ADULT', true, 'noa cohen'),
  ('019b0000-0000-7000-8000-000000000045', '019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000033', 'John', 'Smith', 'ADULT', true, 'john smith'),
  ('019b0000-0000-7000-8000-000000000046', '019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000033', 'Emma', 'Smith', 'CHILD', true, 'emma smith');
INSERT INTO guest.tag (id, wedding_id, name) VALUES
  ('019b0000-0000-7000-8000-000000000051', '019b0000-0000-7000-8000-000000000021', 'Family'),
  ('019b0000-0000-7000-8000-000000000052', '019b0000-0000-7000-8000-000000000021', 'Friends');
INSERT INTO guest.guest_tag (wedding_id, guest_id, tag_id) VALUES
  ('019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000041', '019b0000-0000-7000-8000-000000000051'),
  ('019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000042', '019b0000-0000-7000-8000-000000000051'),
  ('019b0000-0000-7000-8000-000000000021', '019b0000-0000-7000-8000-000000000044', '019b0000-0000-7000-8000-000000000052');
COMMIT;
SQL
step_done

step "4. backup.sh twice with --keep 1"
backups="$work/backups"
infra/backup/backup.sh --out "$backups" --keep 1 | sed 's/^/   /'
sleep 1   # backup folder names have one-second resolution
infra/backup/backup.sh --out "$backups" --keep 1 | sed 's/^/   /'
count=$(find "$backups" -mindepth 1 -maxdepth 1 -type d | wc -l | tr -d ' ')
[[ "$count" == 1 ]] || die "expected 1 backup folder after --keep 1, found $count"
backup=$(find "$backups" -mindepth 1 -maxdepth 1 -type d)
log "   files: $(cd "$backup" && find . -type f | sed 's|^\./||' | sort | tr '\n' ' ')"
step_done

step "5. refusals: the live database without --force, and a tampered dump"
if infra/backup/restore.sh "$backup" --target weddingflow >"$work/refuse.log" 2>&1; then
  die "restore.sh wrote over the live database without --force"
fi
grep -q 'already exists' "$work/refuse.log" || { cat "$work/refuse.log" >&2; die "unexpected failure"; }
log "   refused to restore over weddingflow without --force"
cp -R "$backup" "$work/tampered"
printf 'x' >>"$work/tampered/weddingflow.dump"
if infra/backup/restore.sh "$work/tampered" >"$work/tamper.log" 2>&1; then
  die "restore.sh accepted a tampered dump"
fi
grep -q 'checksum mismatch' "$work/tamper.log" || { cat "$work/tamper.log" >&2; die "unexpected failure"; }
log "   refused a tampered dump (checksum mismatch)"
step_done

step "6. restore into new databases and compare"
infra/backup/restore.sh "$backup" --target weddingflow_drill | sed 's/^/   /'
# --force replaces an existing database (here the copy just made, never the live one).
pg_psql weddingflow_drill -c "DELETE FROM guest.guest_tag" >/dev/null
infra/backup/restore.sh "$backup" --target weddingflow_drill --force >"$work/force.log" 2>&1 \
  || { cat "$work/force.log" >&2; die "restore.sh --force failed"; }
grep -q 'match the backup exactly' "$work/force.log" || die "restore.sh --force did not verify the copy"
# The old database is kept beside it under _previous (with the change), then dropped here.
db_exists weddingflow_drill_previous || die "restore.sh --force did not keep the old database as weddingflow_drill_previous"
[[ "$(pg_psql weddingflow_drill_previous -c "SELECT count(*) FROM guest.guest_tag")" == 0 ]] \
  || die "weddingflow_drill_previous is not the database that was replaced"
pg_psql postgres -c "DROP DATABASE weddingflow_drill_previous" >/dev/null
log "   --force swapped a checked copy in for the changed weddingflow_drill (kept as _previous) and it matches the backup again"
if $with_keycloak; then
  infra/backup/restore.sh "$backup" --db keycloak --target keycloak_drill | sed 's/^/   /'
  realms=$(pg_psql keycloak_drill -c "SELECT count(*) FROM realm WHERE name = 'weddingflow'")
  [[ "$realms" == 1 ]] || die "the restored Keycloak database has no weddingflow realm"
  log "   keycloak_drill holds the weddingflow realm"
fi
# Independent of the inspection files: count every table live, in source and copy.
pairs=("weddingflow weddingflow_drill")
$with_keycloak && pairs+=("keycloak keycloak_drill")
for pair in "${pairs[@]}"; do
  read -r source copy <<<"$pair"
  pg_psql "$source" <<<"$INSPECT_SQL" | grep '^count' >"$work/source.tsv"
  pg_psql "$copy" <<<"$INSPECT_SQL" | grep '^count' >"$work/copy.tsv"
  diff "$work/source.tsv" "$work/copy.tsv" >/dev/null || die "$source and $copy row counts differ"
  log "   $source = $copy: $(wc -l <"$work/source.tsv" | tr -d ' ') tables, $(awk -F '\t' '{ n += $3 } END { print n }' "$work/source.tsv") rows, every count equal"
done
step_done
