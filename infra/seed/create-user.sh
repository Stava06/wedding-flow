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
# its name and gets the password set again. Keycloak owns accounts (the app stores no passwords);
# the app's identity.app_user row is created on the first sign-in, so the script then signs the
# user in once through the BFF (full stack by default; WF_SIGNIN_URL for dev mode).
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

# Sign in once through the real BFF (authorization code flow, as a browser would): the app creates
# the user's identity.app_user row on the first signed-in request. Skipped when no BFF answers.
# WF_SIGNIN_URL: the BFF's origin; default the full stack (Caddy), http://localhost:8080 for `./mvnw spring-boot:run`.
BASE=${WF_SIGNIN_URL:-http://localhost:${WF_STACK_PORT:-8088}}
command -v curl >/dev/null || { echo "create-user: curl not found; sign in once to create the app's user row"; exit 0; }
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
jar="$WORK/jar"
pwfile="$WORK/password"
( umask 077; printf '%s' "$password" >"$pwfile" )   # curl reads it from a file: off the command line
c() { curl -sS --max-time 15 -c "$jar" -b "$jar" "$@"; }
not_signed_in() { echo "create-user: $1; sign in once at $BASE to create the app's user row"; exit 0; }

next=$(c -o /dev/null -w '%{redirect_url}' "$BASE/oauth2/authorization/keycloak" 2>/dev/null) \
  || not_signed_in "no BFF answers at $BASE (full stack down? for dev mode set WF_SIGNIN_URL=http://localhost:8080)"
[[ $next == http*://*/protocol/openid-connect/auth\?* ]] || not_signed_in "the BFF at $BASE did not redirect to Keycloak"
action=$(c "$next" | grep -o 'action="[^"]*login-actions/authenticate[^"]*"' | head -n1 | sed 's/^action="//; s/"$//; s/&amp;/\&/g')
[[ -n $action ]] || not_signed_in "no Keycloak login form"
next=$(c -o /dev/null -w '%{redirect_url}' --data-urlencode "username=$email" --data-urlencode "password@$pwfile" \
  --data-urlencode "credentialId=" "$action")
[[ $next == "$BASE/login/oauth2/code/keycloak?"* ]] || not_signed_in "Keycloak did not accept the sign-in (next: ${next%%\?*})"
c -o /dev/null "$next"
status=$(c -o /dev/null -w '%{http_code}' -H 'Accept: application/json' "$BASE/api/v1/users/me")
[[ $status == 200 ]] || not_signed_in "GET /api/v1/users/me returned HTTP $status"
c -o /dev/null -X POST -H "X-XSRF-TOKEN: $(awk '$6 == "__Host-XSRF-TOKEN" { print $7 }' "$jar" | tail -n1)" "$BASE/logout" || true
echo "create-user: signed in once through $BASE: the app's identity.app_user row exists"
echo "create-user: sign in at $BASE"
