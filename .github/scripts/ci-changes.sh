#!/usr/bin/env bash
# Decides which CI job groups a pull request needs (.github/workflows/ci.yml, job `changes`).
#
# Usage: .github/scripts/ci-changes.sh <event-name>
# Writes backend=, web= and stack= (true|false) to $GITHUB_OUTPUT, or to stdout when it is unset.
#
# Fail-safe: everything runs unless EVERY changed file falls into a known bucket below. Any other
# path (.github/**, root build or config files, a new top-level folder) runs every job. Pushes to
# main and manual runs always run everything.
#
# Cross-folder inputs (keep in sync when a test starts reading a new file outside its folder):
#   backend tests read contracts/openapi.yaml (OpenApiContractIT) and docs/api/PROBLEM_TYPES.md;
#   web tests read contracts/openapi.yaml (api:generate), docs/api/API.md (cspDoc.test.ts) and
#   infra/caddy/Caddyfile (cspCaddy.test.ts); the stack images copy backend/, web/, contracts/
#   and infra/caddy/, and the Compose check reads compose.yaml, .env.example and infra/; a backend
#   test (ThrowawayKeyGuardTest) reads .env.example.
#
# On pull_request, actions/checkout checks out GitHub's merge commit (fetch-depth: 2), so HEAD^1
# is the base branch tip and `git diff HEAD^1 HEAD` is exactly what the PR changes against it.
# --no-renames lists a moved file under both its old and its new path, so moving a file out of
# backend/ or web/ (into docs/, say) still runs the jobs that may have needed it.
set -euo pipefail

event="${1:?usage: ci-changes.sh <event-name>}"
out="${GITHUB_OUTPUT:-/dev/stdout}"

emit() {
  {
    echo "backend=$1"
    echo "web=$2"
    echo "stack=$3"
  } >> "$out"
  echo "backend=$1 web=$2 stack=$3"
}

if [[ "$event" != "pull_request" ]]; then
  echo "Event '$event': running every job."
  emit true true true
  exit 0
fi

cd "$(git rev-parse --show-toplevel)"
if ! files="$(git diff --name-only --no-renames HEAD^1 HEAD)"; then
  echo "::warning::Could not diff against the base branch; running every job."
  emit true true true
  exit 0
fi

backend=false web=false stack=false
while IFS= read -r f; do
  [[ -n "$f" ]] || continue
  case "$f" in
    backend/*)              backend=true; stack=true ;;
    web/*)                  web=true; stack=true ;;
    contracts/*)            backend=true; web=true; stack=true ;;
    docs/api/*)             backend=true; web=true ;;
    infra/*)                web=true; stack=true ;;   # infra/caddy is read by web tests
    .env.example)           backend=true; stack=true ;;
    compose.yaml)           stack=true ;;
    docs/*)                 ;;                         # other docs: no build or test reads them
    *)
      if [[ "$f" != */* && "$f" == *.md ]]; then
        continue                                       # root Markdown (README.md, CLAUDE.md …)
      fi
      echo "Unclassified path '$f': running every job."
      emit true true true
      exit 0
      ;;
  esac
done <<< "$files"

printf 'Changed files:\n%s\n' "$files"
emit "$backend" "$web" "$stack"
