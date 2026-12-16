#!/usr/bin/env bash
# Flyway migration guard (docs/database/MIGRATIONS_AND_ENVIRONMENTS.md §1 rules 2 and 10, §2,
# §5.2 item 5).
#
# Usage: .github/scripts/check-migrations.sh [<base-ref>]
#
#   1. Conventions (always), over every migration file at HEAD:
#      - path is  <MIGRATION_DIR>/<module>/<file>, exactly one folder deep;
#      - <module> is one of the Flyway schemas in application.yml (spring.flyway.schemas);
#      - <file> is  V<n>__<module>_<what>.sql  with the same <module> as the folder and
#        <what> in lower snake_case; no R__ (rule 10) or U__ scripts;
#      - every version <n> is unique across all folders (one global sequence, rule 3).
#   2. Immutability (when <base-ref> is given: the PR's target branch, or on push the commit
#      before the push): against the merge base of <base-ref> and HEAD, a migration file may
#      only be Added. Modified, renamed, deleted or type-changed files fail (rule 2: "an applied
#      migration is never edited"). An all-zero base (a newly created branch) skips this part.
#   3. No migrations outside the checked folder: Flyway would also run SQL migrations under
#      src/test/resources/db/migration and Java migrations in the db.migration package (main or
#      test sources), which steps 1-2 would never see. (Java migrations registered as Spring
#      beans can have any name; an ArchUnit rule banning JavaMigration covers those.)
#
# Run from anywhere inside the repository. Exits non-zero on any violation.
set -euo pipefail

MIGRATION_DIR="backend/src/main/resources/db/migration"
APP_CONFIG="backend/src/main/resources/application.yml"

cd "$(git rev-parse --show-toplevel)"

errors=0
fail() {
  # $1 = file (may be empty), $2 = message. GitHub turns ::error lines into annotations.
  errors=$((errors + 1))
  if [[ -n "$1" ]]; then
    echo "::error file=$1::$2"
  else
    echo "::error::$2"
  fi
}

# --- 1. Conventions ---------------------------------------------------------------------------
schemas_line=$(grep -E '^[[:space:]]+schemas:[[:space:]]*' "$APP_CONFIG" | head -n 1 || true)
if [[ -z "$schemas_line" ]]; then
  fail "$APP_CONFIG" "Cannot find spring.flyway.schemas; the module list for the migration check comes from it."
  exit 1
fi
modules=$(sed -E 's/^[[:space:]]*schemas:[[:space:]]*//; s/[[:space:]]*#.*$//' <<<"$schemas_line" | tr ',' ' ')
echo "Modules (spring.flyway.schemas): $modules"

seen_versions=""   # lines "<version> <path>"; no associative arrays (macOS ships bash 3.2)
count=0
while IFS= read -r path; do
  [[ -z "$path" ]] && continue
  count=$((count + 1))
  rel=${path#"$MIGRATION_DIR"/}
  if [[ "$rel" != */* || "$rel" == */*/* ]]; then
    fail "$path" "Migration must be exactly one folder deep: $MIGRATION_DIR/<module>/V<n>__<module>_<what>.sql"
    continue
  fi
  module=${rel%%/*}
  file=${rel#*/}

  if [[ " $modules " != *" $module "* ]]; then
    fail "$path" "Folder '$module' is not a Flyway schema/module (expected one of: $modules)."
  fi
  if [[ "$file" =~ ^[RU][0-9]*__ ]]; then
    fail "$path" "Repeatable (R__) and undo (U__) migrations are not allowed (MIGRATIONS §1 rule 10); use a versioned V<n>__ script."
    continue
  fi
  if [[ ! "$file" =~ ^V([1-9][0-9]*)__([a-z0-9]+)_([a-z0-9]+(_[a-z0-9]+)*)\.sql$ ]]; then
    fail "$path" "File name must match V<n>__<module>_<what>.sql (n without leading zeros, lower snake_case)."
    continue
  fi
  version=${BASH_REMATCH[1]}
  file_module=${BASH_REMATCH[2]}
  if [[ "$file_module" != "$module" ]]; then
    fail "$path" "Module in the file name ('$file_module') must match its folder ('$module')."
  fi
  previous=$(awk -v v="$version" '$1 == v { print $2; exit }' <<<"$seen_versions")
  if [[ -n "$previous" ]]; then
    fail "$path" "Version V$version is already used by $previous (one global sequence, MIGRATIONS §1 rule 3)."
  else
    seen_versions+="$version $path"$'\n'
  fi
done < <(git ls-files -- "$MIGRATION_DIR")
echo "Checked conventions of $count migration file(s)."

# --- 2. Immutability --------------------------------------------------------------------------
if [[ $# -ge 1 && -n "$1" && ! "$1" =~ ^0+$ ]]; then
  base_ref=$1
  if ! git rev-parse --verify --quiet "$base_ref^{commit}" >/dev/null \
     || ! merge_base=$(git merge-base "$base_ref" HEAD 2>/dev/null); then
    fail "" "Cannot find a merge base between $base_ref and HEAD (history rewritten or not fetched); refusing to skip the immutability check."
    echo "Migration check failed with $errors error(s)."
    exit 1
  fi
  echo "Immutability: comparing HEAD with merge base $merge_base ($base_ref)."
  changes=0
  # --find-renames so a rename shows as R (not as A + D) and gets its own message.
  while IFS=$'\t' read -r status old new; do
    [[ -z "$status" ]] && continue
    changes=$((changes + 1))
    case "$status" in
      DIFF_FAILED) fail "" "git diff against the merge base failed; refusing to pass the immutability check." ;;
      A) echo "  added: $old" ;;
      M) fail "$old" "Applied migration modified. Never edit a migration that exists on main; fix it with a new migration (MIGRATIONS §1 rule 2)." ;;
      D) fail "$old" "Migration deleted. Migrations that exist on main must never be removed (MIGRATIONS §1 rule 2)." ;;
      R*) fail "$new" "Migration renamed from $old. Renaming changes Flyway's history (MIGRATIONS §1 rule 2)." ;;
      *) fail "$old" "Migration changed (git status $status). Only added files are allowed (MIGRATIONS §1 rule 2)." ;;
    esac
  done < <(git diff --name-status --find-renames "$merge_base" HEAD -- "$MIGRATION_DIR" || echo "DIFF_FAILED")
  echo "Found $changes changed migration path(s) since the merge base."
else
  echo "Immutability: skipped (no base ref given)."
fi

# --- 3. Nothing Flyway could pick up outside the checked folder ------------------------------
while IFS= read -r path; do
  [[ -z "$path" ]] && continue
  fail "$path" "Migration outside $MIGRATION_DIR: Flyway would run it but this check can't see it. Put SQL migrations in $MIGRATION_DIR/<module>/ (MIGRATIONS §2)."
done < <(git ls-files -- 'backend/src/test/resources/db/migration/*' 'backend/src/*/java/db/migration/*' 'backend/src/main/resources/db/**/*.sql' | grep -v "^$MIGRATION_DIR/" || true)

if [[ $errors -gt 0 ]]; then
  echo "Migration check failed with $errors error(s)."
  exit 1
fi
echo "Migration check passed."
