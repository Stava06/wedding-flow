#!/usr/bin/env bash
# Seeds the running full local stack (`docker compose --profile stack up`) with SYNTHETIC demo data.
# Never real people: every name is invented and every address is on the reserved .test domain.
#
#   1. Keycloak (kcadm in the keycloak container): three users with verified emails and the
#      throwaway passwords below (local stack only; the realm's D-43 policy accepts them).
#   2. The real API through a real BFF login (authorization code flow with PKCE, the
#      __Host-SESSION cookie and the __Host-XSRF-TOKEN double submit), as each user, so every
#      authorization rule applies:
#      - Alice creates "Seed wedding: Alice and Ben" with two meal options and a few households;
#      - she invites Ben as a co-owner (OWNER) and Carol as an EDITOR; the invite emails go to
#        Mailpit, the script reads the token from there and each invitee accepts it while signed in.
#
# Re-runnable: what exists is kept (users get their documented password again; the wedding,
# memberships, meal options and households are created only when missing).
# Needs: docker compose, curl, jq. Run from anywhere, after the stack is up:
#   infra/seed/seed.sh
# Another copy of the stack: COMPOSE_PROJECT_NAME and WF_STACK_PORT / WF_MAILPIT_UI_PORT as for `up`.
set -euo pipefail

cd "$(dirname "$0")/../.."
for tool in curl jq docker; do
  command -v "$tool" >/dev/null || { echo "seed: $tool is required" >&2; exit 1; }
done

STACK_URL="http://localhost:${WF_STACK_PORT:-8088}"
MAILPIT_URL="http://localhost:${WF_MAILPIT_UI_PORT:-8025}"
WEDDING_NAME="Seed wedding: Alice and Ben"

# email | first name | last name | password (throwaway, local stack only)
USERS=(
  "alice.seed@example.test|Alice|Seed|seed-alice-local-stack-only"
  "ben.seed@example.test|Ben|Seed|seed-ben-local-stack-only"
  "carol.seed@example.test|Carol|Seed|seed-carol-local-stack-only"
)

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

log() { printf 'seed: %s\n' "$*"; }
die() { printf 'seed: %s\n' "$*" >&2; exit 1; }
field() { local IFS='|'; read -r -a parts <<<"$1"; printf '%s' "${parts[$2]}"; }

# ---- 0. Keycloak: the stack's client exists (an older Keycloak volume may predate it) ----
infra/keycloak/sync-realm-clients.sh | sed 's/^/seed: /'

# ---- 1. Keycloak users (create if missing, then set the documented password) ----
printf '%s\n' "${USERS[@]}" | docker compose exec -T keycloak bash -c '
  set -euo pipefail
  K=/opt/keycloak/bin/kcadm.sh
  CFG=$(mktemp)
  trap "rm -f \"$CFG\"" EXIT
  $K config credentials --config "$CFG" --server http://localhost:8180 --realm master \
    --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" >/dev/null 2>&1
  while IFS="|" read -r email first last password; do
    id=$($K get users --config "$CFG" -r weddingflow -q "email=$email" -q exact=true --fields id --format csv --noquotes)
    if [ -z "$id" ]; then
      $K create users --config "$CFG" -r weddingflow -s "username=$email" -s "email=$email" \
        -s "firstName=$first" -s "lastName=$last" -s enabled=true -s emailVerified=true >/dev/null 2>&1
      echo "seed: user $email created"
    else
      echo "seed: user $email exists"
    fi
    $K set-password --config "$CFG" -r weddingflow --username "$email" --new-password "$password" >/dev/null 2>&1
  done
'

# ---- 2. The API, signed in through the BFF ----

# Signs in as $1 (password $2) with cookie jar $WORK/<email>.jar: BFF login start → Keycloak's
# login form → the BFF callback → getMe (which also sets the CSRF cookie).
login() {
  local email=$1 password=$2 jar="$WORK/$1.jar" next page action
  : >"$jar"
  next=$(curl -sS -o /dev/null -w '%{redirect_url}' -c "$jar" -b "$jar" "$STACK_URL/oauth2/authorization/keycloak")
  [[ $next == http*://*/protocol/openid-connect/auth\?* ]] || die "login start for $email did not redirect to Keycloak ($next)"
  page=$(curl -sS -c "$jar" -b "$jar" "$next")
  action=$(grep -o 'action="[^"]*login-actions/authenticate[^"]*"' <<<"$page" | head -n1 | sed 's/^action="//; s/"$//; s/&amp;/\&/g')
  [[ -n $action ]] || die "no Keycloak login form for $email"
  next=$(curl -sS -o /dev/null -w '%{redirect_url}' -c "$jar" -b "$jar" \
    --data-urlencode "username=$email" --data-urlencode "password=$password" --data-urlencode "credentialId=" "$action")
  [[ $next == "$STACK_URL/login/oauth2/code/keycloak?"* ]] || die "Keycloak rejected the login of $email (next: ${next%%\?*})"
  next=$(curl -sS -o /dev/null -w '%{redirect_url}' -c "$jar" -b "$jar" "$next")
  [[ $next == "$STACK_URL/app" ]] || die "the BFF callback for $email did not end at /app (${next%%\?*})"
  api "$email" GET /api/v1/users/me >/dev/null
}

# api <email> <method> <path> [json body] → prints the response body; fails on a non-2xx status.
api() {
  local email=$1 method=$2 path=$3 body=${4:-} jar="$WORK/$1.jar" xsrf out status
  xsrf=$(awk '$6 == "__Host-XSRF-TOKEN" { print $7 }' "$jar" | tail -n1)
  out="$WORK/response"
  local args=(-sS -o "$out" -w '%{http_code}' -c "$jar" -b "$jar" -X "$method" -H 'Accept: application/json')
  [[ -n $xsrf ]] && args+=(-H "X-XSRF-TOKEN: $xsrf")
  [[ -n $body ]] && args+=(-H 'Content-Type: application/json' --data "$body")
  status=$(curl "${args[@]}" "$STACK_URL$path")
  [[ $status == 2?? ]] || die "$method $path as $email → HTTP $status: $(cat "$out")"
  cat "$out"
}

# Waits for a new Mailpit message to $1 (newer than message id $2) and prints the invite token.
invite_token() {
  local to=$1 previous=$2 id token
  for _ in $(seq 1 30); do
    id=$(latest_mail_id "$to")
    if [[ -n $id && $id != "$previous" ]]; then
      token=$(curl -sS "$MAILPIT_URL/api/v1/message/$id" | jq -r '.Text' | grep -oE 'invite#[A-Za-z0-9_-]{43}' | head -n1)
      [[ -n $token ]] && { printf '%s' "${token#invite#}"; return; }
    fi
    sleep 1
  done
  die "no invite email to $to arrived in Mailpit within 30 s"
}
latest_mail_id() {
  curl -sS -G "$MAILPIT_URL/api/v1/search" --data-urlencode "query=to:\"$1\"" | jq -r '.messages[0].ID // empty'
}

# Adds $2 (email, password) to wedding $3 with role $4 through a co-owner invite sent by $1.
ensure_member() {
  local owner=$1 email=$2 password=$3 wedding=$4 role=$5 previous token
  login "$email" "$password"
  if api "$email" GET /api/v1/users/me | jq -e --arg id "$wedding" '.weddings[] | select(.id == $id)' >/dev/null; then
    log "$email is already a member"
    return
  fi
  previous=$(latest_mail_id "$email")
  api "$owner" POST "/api/v1/weddings/$wedding/member-invites" \
    "$(jq -nc --arg email "$email" --arg role "$role" '{email: $email, role: $role}')" >/dev/null
  token=$(invite_token "$email" "$previous")
  api "$email" POST /api/v1/member-invites/acceptance "$(jq -nc --arg token "$token" '{token: $token}')" |
    jq -r --arg email "$email" '"seed: \($email) joined as \(.role)"'
}

ALICE=$(field "${USERS[0]}" 0); ALICE_PW=$(field "${USERS[0]}" 3)
BEN=$(field "${USERS[1]}" 0);   BEN_PW=$(field "${USERS[1]}" 3)
CAROL=$(field "${USERS[2]}" 0); CAROL_PW=$(field "${USERS[2]}" 3)

curl -sS -o /dev/null "$STACK_URL/" || die "the stack is not reachable on $STACK_URL (docker compose --profile stack up -d --wait)"
login "$ALICE" "$ALICE_PW"
log "signed in as $ALICE through the BFF"

# The wedding: about nine months ahead, so it stays PLANNING for a while.
WEDDING=$(api "$ALICE" GET /api/v1/users/me | jq -r --arg name "$WEDDING_NAME" '[.weddings[] | select(.displayName == $name)][0].id // empty')
if [[ -z $WEDDING ]]; then
  EVENT_DATE=$(date -u -v+270d +%F 2>/dev/null || date -u -d '+270 days' +%F)
  WEDDING=$(api "$ALICE" POST /api/v1/weddings "$(jq -nc --arg name "$WEDDING_NAME" --arg date "$EVENT_DATE" '{
      displayName: $name, partner1Name: "Alice Seed", partner2Name: "Ben Seed", eventDate: $date,
      startTime: "16:30", timeZone: "Europe/Lisbon", currency: "EUR", locale: "en",
      venueName: "Quinta do Exemplo", venueAddress: "1 Example Road, Sintra", expectedGuestCount: 40}')" | jq -r .id)
  log "wedding created ($WEDDING, $EVENT_DATE)"
else
  log "wedding exists ($WEDDING)"
fi

if [[ $(api "$ALICE" GET "/api/v1/weddings/$WEDDING/meal-options" | jq length) == 0 ]]; then
  for meal in Fish Vegetarian; do
    api "$ALICE" POST "/api/v1/weddings/$WEDDING/meal-options" "$(jq -nc --arg name "$meal" '{name: $name}')" >/dev/null
  done
  log "meal options created"
fi

if [[ $(api "$ALICE" GET "/api/v1/weddings/$WEDDING/households?size=1" | jq .totalItems) == 0 ]]; then
  while IFS= read -r household; do
    api "$ALICE" POST "/api/v1/weddings/$WEDDING/households" "$household" >/dev/null
  done <<'JSON'
{"displayName":"The Rivera family","contactEmail":"rivera.seed@example.test","plusOneAllowance":0,"guests":[{"firstName":"Maria","lastName":"Rivera"},{"firstName":"Tomas","lastName":"Rivera"},{"firstName":"Lia","lastName":"Rivera","ageGroup":"CHILD"}]}
{"displayName":"Noah Okafor","contactEmail":"noah.seed@example.test","plusOneAllowance":1,"guests":[{"firstName":"Noah","lastName":"Okafor"}]}
{"displayName":"The Lindqvists","contactPhone":"+15555550100","guests":[{"firstName":"Erik","lastName":"Lindqvist"},{"firstName":"Saga","lastName":"Lindqvist"},{"firstName":"Baby","lastName":"Lindqvist","ageGroup":"INFANT"}]}
{"displayName":"Priya and Sam","contactEmail":"priya.seed@example.test","guests":[{"firstName":"Priya","lastName":"Natarajan"},{"firstName":"Sam","lastName":"Cole"}]}
JSON
  log "households and guests created"
else
  log "households exist"
fi

ensure_member "$ALICE" "$BEN" "$BEN_PW" "$WEDDING" OWNER
ensure_member "$ALICE" "$CAROL" "$CAROL_PW" "$WEDDING" EDITOR

api "$ALICE" GET "/api/v1/weddings/$WEDDING/households?size=100" |
  jq -r '"seed: done: \(.totalItems) households, \([.items[].memberCount] | add // 0) guests"'
log "sign in at $STACK_URL as $ALICE / $ALICE_PW (Ben and Carol: README \"Run the full stack\")"
