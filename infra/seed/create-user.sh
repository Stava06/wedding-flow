#!/usr/bin/env bash
# Creates (or resets) one local test user in the running Keycloak, ready to sign in at once:
# email verified, password set, no verification email. For manual testing on the local stack
# (`docker compose up` or `--profile stack up`) only; never point it at a shared Keycloak.
#
#   infra/seed/create-user.sh <email> [first name] [last name]
#   WF_TEST_PASSWORD='at-least-15-chars' infra/seed/create-user.sh dana@example.test Dana Test
#
# Synthetic data only (CLAUDE.md): the address must be on a reserved domain (.test, .example,
# .invalid, .localhost, or example.com/.net/.org). The password defaults to a documented
# throwaway one; it reaches the container on stdin, never on the host's command line. An existing user keeps
# its name and gets the password set again. The app's identity.app_user row appears on the
# user's first sign-in (Keycloak owns accounts; the app stores no passwords).
# Another copy of the stack: COMPOSE_PROJECT_NAME as for `up`.
set -euo pipefail

cd "$(dirname "$0")/../.."
command -v docker >/dev/null || { echo "create-user: docker is required" >&2; exit 1; }

usage() { echo "usage: $0 <email> [first name] [last name]" >&2; exit 2; }
[[ $# -ge 1 && $# -le 3 ]] || usage
email=$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')
first=${2:-Test}
last=${3:-User}
password=${WF_TEST_PASSWORD:-wf-local-stack-test-user-only}

[[ "$email" =~ ^[a-z0-9._%+-]+@[a-z0-9.-]+$ ]] || { echo "create-user: not an email address: $email" >&2; exit 2; }
domain=${email#*@}
if ! [[ "$domain" =~ (^|\.)(test|example|invalid|localhost)$ || "$domain" =~ ^example\.(com|net|org)$ ]]; then
  echo "create-user: use a reserved test domain (e.g. name@example.test), not $domain: synthetic data only" >&2
  exit 2
fi
(( ${#password} >= 15 )) || { echo "create-user: the password needs at least 15 characters (D-43)" >&2; exit 2; }
for v in "$first" "$last"; do
  [[ "$v" =~ ^[[:alnum:]\ .\'-]{1,60}$ ]] || { echo "create-user: names may contain letters, digits, spaces and . ' - only" >&2; exit 2; }
done

printf '%s\n' "$password" | docker compose exec -T \
  -e WF_U_EMAIL="$email" -e WF_U_FIRST="$first" -e WF_U_LAST="$last" keycloak bash -c '
  set -euo pipefail
  IFS= read -r password
  K=/opt/keycloak/bin/kcadm.sh
  CFG=$(mktemp)
  trap "rm -f \"$CFG\"" EXIT
  $K config credentials --config "$CFG" --server http://localhost:8180 --realm master \
    --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" >/dev/null 2>&1
  id=$($K get users --config "$CFG" -r weddingflow -q "email=$WF_U_EMAIL" -q exact=true --fields id --format csv --noquotes)
  if [ -z "$id" ]; then
    id=$($K create users --config "$CFG" -r weddingflow -s "username=$WF_U_EMAIL" -s "email=$WF_U_EMAIL" \
      -s "firstName=$WF_U_FIRST" -s "lastName=$WF_U_LAST" -s enabled=true -s emailVerified=true -i)
    echo "create-user: $WF_U_EMAIL created (email verified)"
  else
    $K update "users/$id" --config "$CFG" -r weddingflow -s enabled=true -s emailVerified=true >/dev/null
    echo "create-user: $WF_U_EMAIL exists; enabled, verified, password set again"
  fi
  $K set-password --config "$CFG" -r weddingflow --userid "$id" --new-password "$password" >/dev/null
'
if [[ -z "${WF_TEST_PASSWORD:-}" ]]; then
  echo "create-user: password: $password (the documented local-only default)"
fi
echo "create-user: sign in at http://localhost:${WF_STACK_PORT:-8088} (full stack) or http://localhost:5173 (pnpm dev)"
