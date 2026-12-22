# shellcheck shell=bash
# Shared helpers for infra/backup/{backup,restore,drill}.sh. Sourced, never run.
#
# Every database command runs inside the Compose `postgres` container as the `postgres`
# superuser over the container's local socket (docs/database/OPERATIONS.md §2.1): no password is
# read, passed or printed. A superuser bypasses RLS, so the dump and the row counts see every row.
# The Compose project is the usual one (COMPOSE_PROJECT_NAME, default `weddingflow` from
# compose.yaml); the drill sets its own.

WF_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
WF_CALLER_PWD=$PWD
cd "$WF_ROOT" || exit 1

# An argument path as the caller meant it (relative to where the script was started).
abs_path() { case "$1" in /*) printf '%s' "$1" ;; *) printf '%s/%s' "$WF_CALLER_PWD" "$1" ;; esac; }

log() { printf '%s: %s\n' "$WF_SCRIPT" "$*"; }
die() { printf '%s: %s\n' "$WF_SCRIPT" "$*" >&2; exit 1; }

require_tools() {
  local tool
  for tool in "$@"; do
    command -v "$tool" >/dev/null || die "$tool is required"
  done
}

# docker compose exec into the postgres service; stdin is passed through (-T).
pg_exec() { docker compose exec -T postgres "$@"; }

# psql as postgres: no psqlrc, quiet, unaligned, tuples only, tab-separated, stop on error.
pg_psql() {
  local db=$1
  shift
  pg_exec psql -X -q -A -t -F "$(printf '\t')" -v ON_ERROR_STOP=1 -U postgres -d "$db" "$@"
}

require_postgres_running() {
  [[ -n "$(docker compose ps --status running -q postgres 2>/dev/null)" ]] \
    || die "the postgres service of Compose project '${COMPOSE_PROJECT_NAME:-weddingflow}' is not running"
}

db_exists() {
  [[ "$(pg_psql postgres -c "SELECT 1 FROM pg_database WHERE datname = '$1'")" == "1" ]]
}

# A plain, lower-case identifier, so database names never need quoting or escaping.
valid_db_name() { [[ "$1" =~ ^[a-z_][a-z0-9_]{0,62}$ ]]; }

sha256_write() { # files... (relative, in the current directory)
  if command -v sha256sum >/dev/null; then sha256sum "$@"; else shasum -a 256 "$@"; fi
}
sha256_verify() { # checksum file (in the current directory)
  if command -v sha256sum >/dev/null; then sha256sum --quiet -c "$1"; else shasum -a 256 --quiet -c "$1"; fi
}

file_size() { wc -c <"$1" | tr -d ' '; }

# The "inspection" of a database: what a restore must reproduce exactly. One line per fact,
# tab-separated, sorted, with no row contents (table names, counts and privileges only, so the
# file holds no personal data):
#   count   <schema.table>  <rows>         every ordinary table outside the system schemas
#   rls     <schema.table>  <enabled> <forced>   tables with row-level security enabled
#   policy  <schema.table>  <policy name>
#   acl     <relation or function>  <privileges>   grants (wf_app/wf_readonly rely on them)
#   flyway  <latest applied version>      only where platform.flyway_schema_history exists
# Row counts use query_to_xml so one statement counts every table, inside the caller's snapshot.
# shellcheck disable=SC2034  # used by the scripts that source this file
INSPECT_SQL=$(cat <<'SQL'
SELECT kind, a, b, c FROM (
  SELECT 'count' AS kind, format('%I.%I', n.nspname, c.relname) AS a,
         (xpath('/row/n/text()', query_to_xml(
            format('SELECT count(*) AS n FROM %I.%I', n.nspname, c.relname), false, true, '')))[1]::text AS b,
         '' AS c
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
   WHERE c.relkind = 'r' AND n.nspname NOT IN ('pg_catalog', 'information_schema')
     AND n.nspname NOT LIKE 'pg\_%'
  UNION ALL
  SELECT 'rls', format('%I.%I', n.nspname, c.relname), c.relrowsecurity::text, c.relforcerowsecurity::text
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
   WHERE c.relrowsecurity OR c.relforcerowsecurity
  UNION ALL
  SELECT 'policy', format('%I.%I', schemaname, tablename), policyname, '' FROM pg_policies
  UNION ALL
  SELECT 'acl', format('%I.%I', n.nspname, c.relname), c.relacl::text, ''
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
   WHERE c.relacl IS NOT NULL AND n.nspname NOT IN ('pg_catalog', 'information_schema')
  UNION ALL
  SELECT 'acl', format('%I.%I(%s)', n.nspname, p.proname, pg_get_function_identity_arguments(p.oid)),
         p.proacl::text, ''
    FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
   WHERE p.proacl IS NOT NULL AND n.nspname NOT IN ('pg_catalog', 'information_schema')
) facts ORDER BY kind, a, b;
SELECT to_regclass('platform.flyway_schema_history') IS NOT NULL AS wf_has_flyway \gset
\if :wf_has_flyway
SELECT 'flyway', version, '', '' FROM platform.flyway_schema_history
 WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1;
\endif
SQL
)

# Per-schema row totals from an inspection file: "<schema> <tables> <rows>".
schema_totals() {
  awk -F '\t' '$1 == "count" { split($2, p, "."); t[p[1]]++; r[p[1]] += $3 }
               END { for (s in t) printf "%s\t%d\t%d\n", s, t[s], r[s] }' "$1" | sort
}
