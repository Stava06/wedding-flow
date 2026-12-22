#!/usr/bin/env bash
# Backs up the Compose PostgreSQL: a custom-format pg_dump of `weddingflow` and of `keycloak`, the
# cluster's roles without password hashes, a manifest and SHA-256 checksums, into a timestamped
# folder. Design: docs/database/OPERATIONS.md §2 (runbook "Backups and restore", §2.4).
#
#   infra/backup/backup.sh [--out DIR] [--keep N]
#
#   --out DIR   where backup folders go (default: WF_BACKUP_DIR, else <repo>/backups, git-ignored)
#   --keep N    after a successful backup, delete all but the newest N backup folders in DIR
#
# Output: DIR/weddingflow-<UTC timestamp>/ with
#   weddingflow.dump, keycloak.dump     pg_dump -Fc (restore with infra/backup/restore.sh)
#   weddingflow.inspect.tsv, keycloak.inspect.tsv   row counts per table, RLS flags, policies,
#                                       grants and the Flyway version, taken in the SAME snapshot
#                                       as the dump, so a restore must reproduce them exactly
#   globals.sql                         pg_dumpall --globals-only --no-role-passwords (reference)
#   manifest.json, SHA256SUMS
#
# Each dump and its inspection run in one REPEATABLE READ transaction whose snapshot pg_dump
# shares (pg_dump --snapshot), so the counts match the dump even while the app is writing.
# The folder is written as <name>.partial and renamed only when everything succeeded.
# Credentials: none are read; the postgres superuser connects over the container's local socket.
# The dumps hold whatever the database holds (synthetic data only, CLAUDE.md): they are written
# with mode 600 in a mode 700 folder. Encryption (age) and the off-site upload are the demo VM's
# job (OPERATIONS §2.1) and are not done here.
# Another Compose project: COMPOSE_PROJECT_NAME as for `docker compose up`.
set -euo pipefail
WF_SCRIPT=backup
# shellcheck source=infra/backup/lib.sh
source "$(dirname "$0")/lib.sh"

out=${WF_BACKUP_DIR:-$WF_ROOT/backups}
keep=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --out) out=$(abs_path "${2:?--out needs a folder}"); shift 2 ;;
    --keep) keep=${2:?--keep needs a number}; shift 2 ;;
    -h|--help) sed -n '2,/^set -euo/p' "$0" | sed '$d; s/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown argument: $1 (see --help)" ;;
  esac
done
[[ -z "$keep" || "$keep" =~ ^[1-9][0-9]*$ ]] || die "--keep needs a whole number of at least 1"
MIN_DUMP_BYTES=${WF_BACKUP_MIN_BYTES:-1024}

require_tools docker
require_postgres_running

umask 077
mkdir -p "$out"
name="weddingflow-$(date -u +%Y%m%dT%H%M%SZ)"
dest="$out/$name"
[[ ! -e "$dest" ]] || die "$dest already exists"
work="$dest.partial"
mkdir "$work"
fifo_dir=$(mktemp -d)
cleanup() {
  rm -rf "$fifo_dir"
  [[ -d "$work" ]] && rm -rf "$work"
  return 0
}
trap cleanup EXIT

# Dumps database $1 into $work/$1.dump and writes $work/$1.inspect.tsv from the same snapshot.
dump_database() {
  local db=$1 snapshot line session
  # A psql session that holds the snapshot open: we write SQL into one FIFO, read rows from the other.
  rm -f "$fifo_dir/in" "$fifo_dir/out"
  mkfifo "$fifo_dir/in" "$fifo_dir/out"
  pg_psql "$db" <"$fifo_dir/in" >"$fifo_dir/out" &
  session=$!
  exec 3>"$fifo_dir/in" 4<"$fifo_dir/out"

  printf '%s\n' 'BEGIN ISOLATION LEVEL REPEATABLE READ, READ ONLY;' 'SELECT pg_export_snapshot();' >&3
  IFS= read -r -t 30 snapshot <&4 || die "$db: no snapshot from the database"
  [[ "$snapshot" =~ ^[0-9A-F-]+$ ]] || die "$db: unexpected snapshot id"

  pg_exec pg_dump -U postgres -d "$db" --format=custom --snapshot="$snapshot" >"$work/$db.dump" \
    || die "$db: pg_dump failed"

  printf '%s\n' "$INSPECT_SQL" '\echo __WF_END__' >&3
  : >"$work/$db.inspect.tsv"
  while IFS= read -r -t 120 line <&4; do
    [[ "$line" == "__WF_END__" ]] && break
    printf '%s\n' "$line" >>"$work/$db.inspect.tsv"
  done
  [[ "$line" == "__WF_END__" ]] || die "$db: the inspection did not finish"
  printf '%s\n' 'COMMIT;' '\q' >&3
  exec 3>&- 4<&-
  wait "$session" || die "$db: the snapshot session failed"

  local size
  size=$(file_size "$work/$db.dump")
  (( size >= MIN_DUMP_BYTES )) || die "$db: the dump is only $size bytes (minimum $MIN_DUMP_BYTES)"
  log "$db: $size bytes, $(grep -c '^count' "$work/$db.inspect.tsv") tables, $(awk -F '\t' '$1 == "count" { n += $3 } END { print n + 0 }' "$work/$db.inspect.tsv") rows"
}

log "Compose project '${COMPOSE_PROJECT_NAME:-weddingflow}' → $dest"
databases=(weddingflow keycloak)
for db in "${databases[@]}"; do
  db_exists "$db" || die "database $db does not exist"
  dump_database "$db"
done

pg_exec pg_dumpall -U postgres --globals-only --no-role-passwords >"$work/globals.sql" \
  || die "pg_dumpall --globals-only failed"
! grep -qiE "PASSWORD '|SCRAM-SHA-256\\$" "$work/globals.sql" || die "globals.sql contains a password hash"

flyway=$(awk -F '\t' '$1 == "flyway" { print $2 }' "$work/weddingflow.inspect.tsv")
[[ -n "$flyway" ]] || die "weddingflow has no successful Flyway migration: is it migrated?"
server_version=$(pg_psql postgres -c 'SHOW server_version' | awk '{ print $1 }')
pg_dump_version=$(pg_exec pg_dump --version | awk '{ print $NF }')
{
  printf '{\n'
  printf '  "format": 1,\n'
  printf '  "name": "%s",\n' "$name"
  printf '  "created_at": "%s",\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  printf '  "server_version": "%s",\n' "$server_version"
  printf '  "pg_dump_version": "%s",\n' "$pg_dump_version"
  printf '  "flyway_version": "%s",\n' "$flyway"
  printf '  "databases": {\n'
  for i in "${!databases[@]}"; do
    db=${databases[$i]}
    sep=","; (( i == ${#databases[@]} - 1 )) && sep=""
    printf '    "%s": { "dump": "%s.dump", "bytes": %s, "tables": %s }%s\n' "$db" "$db" \
      "$(file_size "$work/$db.dump")" "$(grep -c '^count' "$work/$db.inspect.tsv")" "$sep"
  done
  printf '  }\n}\n'
} >"$work/manifest.json"

(cd "$work" && sha256_write ./*.dump ./*.tsv globals.sql manifest.json >SHA256SUMS)
mv "$work" "$dest"
log "done: $name (Flyway $flyway, PostgreSQL $server_version)"

if [[ -n "$keep" ]]; then
  # Only finished backup folders count; names sort by time (UTC timestamps).
  old=()
  while IFS= read -r folder; do old+=("$folder"); done < <(
    find "$out" -mindepth 1 -maxdepth 1 -type d -name 'weddingflow-[0-9]*T[0-9]*Z' | sort -r | tail -n "+$((keep + 1))")
  for folder in ${old[@]+"${old[@]}"}; do
    rm -rf "$folder"
    log "pruned $(basename "$folder")"
  done
  log "keeping the newest $keep backup(s) in $out"
fi
