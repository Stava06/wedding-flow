#!/usr/bin/env bash
# Restores one database of a backup made by infra/backup/backup.sh into a NEW database of the
# Compose PostgreSQL, then checks it against the backup. Design: docs/database/OPERATIONS.md §2.2
# and the runbook in §2.4.
#
#   infra/backup/restore.sh <backup folder> [--db weddingflow|keycloak] [--target NAME] [--force]
#
#   --db NAME      which dump to restore (default: weddingflow)
#   --target NAME  the database to create (default: <db>_restore_<UTC timestamp>)
#   --force        allow a target that already exists, including the live database itself. The
#                  backup is restored into a side database <target>_incoming and checked there;
#                  only when every check passes is it swapped in by renaming (the old database
#                  becomes <target>_previous, kept until you drop it). A failed restore or check
#                  leaves the existing target untouched. Without --force the script never touches
#                  an existing database.
#
# Steps: verify every SHA-256 checksum → create the target, or <target>_incoming (owner wf_owner or
# keycloak, CONNECT grants as in backend/db/bootstrap) → pg_restore --exit-on-error
# --single-transaction → compare it with the backup's inspection file: Flyway version, row count
# of every table, RLS enabled and forced on the same tables, the same policies and the same grants.
# Any difference fails the run (exit 1) and prints the differing lines (names and counts only, no
# row data). With --force over an existing target: close its connections and swap the names.
# The roles must already exist (the bootstrap creates them); globals.sql is reference only.
# A restored copy is left in place for inspection; drop it when done (the script prints how).
# Credentials: none are read; the postgres superuser connects over the container's local socket.
# Another Compose project: COMPOSE_PROJECT_NAME as for `docker compose up`.
set -euo pipefail
WF_SCRIPT=restore
# shellcheck source=infra/backup/lib.sh
source "$(dirname "$0")/lib.sh"

usage() { sed -n '2,/^set -euo/p' "$0" | sed '$d; s/^# \{0,1\}//'; }
backup=""
db=weddingflow
target=""
force=false
while [[ $# -gt 0 ]]; do
  case "$1" in
    --db) db=${2:?--db needs a name}; shift 2 ;;
    --target) target=${2:?--target needs a name}; shift 2 ;;
    --force) force=true; shift ;;
    -h|--help) usage; exit 0 ;;
    -*) die "unknown option: $1 (see --help)" ;;
    *) [[ -z "$backup" ]] || die "only one backup folder, please"; backup=$(abs_path "$1"); shift ;;
  esac
done
[[ -n "$backup" ]] || { usage >&2; exit 2; }
case "$db" in
  weddingflow) owner=wf_owner; connect_roles="wf_app, wf_readonly" ;;
  keycloak) owner=keycloak; connect_roles="" ;;
  *) die "--db must be weddingflow or keycloak" ;;
esac
target=${target:-${db}_restore_$(date -u +%Y%m%d%H%M%S)}
valid_db_name "$target" || die "--target must be a plain lower-case name ([a-z_][a-z0-9_]*)"
[[ "$target" != postgres && "$target" != template0 && "$target" != template1 ]] \
  || die "refusing to restore into the system database $target"

require_tools docker
[[ -d "$backup" ]] || die "no such backup folder: $backup"
for f in SHA256SUMS "$db.dump" "$db.inspect.tsv"; do
  [[ -f "$backup/$f" ]] || die "the backup has no $f"
done

# 1. Checksums: every file listed must match, and the dump must be listed.
grep -q "[ *]\./$db\.dump\$" "$backup/SHA256SUMS" || die "$db.dump is not in SHA256SUMS"
(cd "$backup" && sha256_verify SHA256SUMS) || die "checksum mismatch: the backup is damaged or was changed"
log "checksums OK ($(wc -l <"$backup/SHA256SUMS" | tr -d ' ') files)"

require_postgres_running
pg_psql postgres -c "SELECT 1 FROM pg_roles WHERE rolname = '$owner'" | grep -q 1 \
  || die "role $owner does not exist: start postgres on a volume made by the bootstrap first"

# 2. The database restored into: the target itself when it doesn't exist yet; with --force over an
# existing one, a side database that is swapped in only after the checks (step 5).
restore_db=$target
swap=false
if db_exists "$target"; then
  $force || die "database $target already exists; choose another --target, or add --force to replace it"
  swap=true
  restore_db=${target}_incoming
  previous=${target}_previous
  { valid_db_name "$restore_db" && valid_db_name "$previous"; } \
    || die "--target is too long for --force: ${target}_incoming and ${target}_previous must fit in 63 characters"
  ! db_exists "$previous" \
    || die "$previous (kept by an earlier --force) still exists; drop it first: docker compose exec postgres dropdb -U postgres $previous"
  if db_exists "$restore_db"; then
    log "dropping $restore_db, left over from an earlier --force that failed"
    pg_psql postgres -c "DROP DATABASE $restore_db WITH (FORCE)" >/dev/null
  fi
  log "--force: restoring into $restore_db; $target stays as it is until the checks pass"
fi
untouched=""
$swap && untouched=" The existing $target is untouched."
pg_psql postgres >/dev/null <<SQL
CREATE DATABASE $restore_db OWNER $owner;
REVOKE ALL ON DATABASE $restore_db FROM PUBLIC;
${connect_roles:+GRANT CONNECT ON DATABASE $restore_db TO $connect_roles;}
SQL
log "created database $restore_db (owner $owner)"

# 3. Restore, all or nothing.
started=$(date +%s)
pg_exec pg_restore -U postgres -d "$restore_db" --exit-on-error --single-transaction <"$backup/$db.dump" \
  || die "pg_restore failed; $restore_db is left empty (drop it, fix the cause, retry).$untouched"
log "pg_restore finished in $(( $(date +%s) - started )) s"

# 4. Checks against the backup's inspection (taken in the dump's own snapshot).
actual=$(mktemp)
trap 'rm -f "$actual"' EXIT
pg_psql "$restore_db" <<<"$INSPECT_SQL" >"$actual"

expected_flyway=$(awk -F '\t' '$1 == "flyway" { print $2 }' "$backup/$db.inspect.tsv")
actual_flyway=$(awk -F '\t' '$1 == "flyway" { print $2 }' "$actual")
if [[ -n "$expected_flyway" ]]; then
  [[ "$actual_flyway" == "$expected_flyway" ]] \
    || die "Flyway version: expected $expected_flyway, found ${actual_flyway:-none}"
  log "Flyway version $actual_flyway (as in the backup)"
fi

if [[ "$db" == weddingflow ]]; then
  forced=$(awk -F '\t' '$1 == "rls" && $3 == "true" && $4 == "true"' "$actual" | wc -l | tr -d ' ')
  not_forced=$(awk -F '\t' '$1 == "rls" && ($3 != "true" || $4 != "true") { print $2 }' "$actual")
  (( forced > 0 )) || die "no table has row-level security enabled and forced"
  [[ -z "$not_forced" ]] || die "RLS enabled but not forced (or the reverse) on: $not_forced"
  log "RLS enabled and forced on $forced tables, $(grep -c '^policy' "$actual") policies"
fi

if ! diff_out=$(diff <(sort "$backup/$db.inspect.tsv") <(sort "$actual")); then
  printf '%s\n' "$diff_out" | sed 's/^/  /' >&2
  die "the restored $restore_db differs from the backup (< backup, > restored).$untouched"
fi
log "row counts, RLS, policies and grants match the backup exactly"
printf '  %-14s %7s %9s\n' schema tables rows
schema_totals "$actual" | while IFS=$'\t' read -r schema tables rows; do
  printf '  %-14s %7s %9s\n' "$schema" "$tables" "$rows"
done

# 5. --force over an existing database: swap the checked copy in. New connections to the target
# are refused, its sessions closed, then both renames commit in one transaction.
if $swap; then
  allow_target() { pg_psql postgres -c "ALTER DATABASE $target WITH ALLOW_CONNECTIONS true" >/dev/null; }
  pg_psql postgres -c "ALTER DATABASE $target WITH ALLOW_CONNECTIONS false" >/dev/null
  sessions=1
  for _ in $(seq 1 20); do
    sessions=$(pg_psql postgres -c "SELECT count(*) FROM pg_stat_activity WHERE datname = '$target'")
    [[ "$sessions" == 0 ]] && break
    pg_psql postgres -c "SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity WHERE datname = '$target'" >/dev/null
    sleep 0.5
  done
  if [[ "$sessions" != 0 ]]; then
    allow_target
    die "$target still has $sessions sessions after 10 s; stop the app and retry. $restore_db is checked and kept (the next --force replaces it).$untouched"
  fi
  if ! pg_psql postgres >/dev/null <<SQL
BEGIN;
ALTER DATABASE $target RENAME TO $previous;
ALTER DATABASE $restore_db RENAME TO $target;
COMMIT;
SQL
  then
    allow_target
    die "renaming failed; $restore_db is checked and kept (the next --force replaces it).$untouched"
  fi
  pg_psql postgres -c "ALTER DATABASE $previous WITH ALLOW_CONNECTIONS true" >/dev/null
  log "swapped in: $target is the restored copy; the old database is $previous"
  log "once the smoke test passes: docker compose exec postgres dropdb -U postgres $previous"
else
  log "restored $db into $target. When done with it: docker compose exec postgres dropdb -U postgres $target"
fi
