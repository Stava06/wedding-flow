#!/usr/bin/env bash
# Adds the clients of infra/keycloak/import/weddingflow-realm.json that are missing from the running
# local realm. Keycloak imports the realm file only on its first start, so a Keycloak volume created
# before a client was added (for example `weddingflow-bff-stack`, the full stack's client) never gets
# it. This script:
#   - creates missing clients only (Keycloak partial import, ifResourceExists=SKIP): an existing
#     client, the realm's other settings and every user are left exactly as they are;
#   - fills the file's ${WF_OIDC_CLIENT_SECRET} and ${WF_STACK_ORIGIN} placeholders from the
#     Keycloak container's environment, as the startup import does;
#   - sets the realm's mail server (Mailpit) from the file when the running realm has none;
#   - never deletes anything and never touches a Docker volume.
# Safe to run any number of times. Needs docker compose and jq; run from anywhere:
#   infra/keycloak/sync-realm-clients.sh
# A second copy of the stack: set COMPOSE_PROJECT_NAME (and the WF_*_PORT variables) as for `up`.
set -euo pipefail

cd "$(dirname "$0")/../.."
command -v jq >/dev/null || { echo "jq is required (macOS 15+ ships it; else brew install jq)" >&2; exit 1; }

jq '{ifResourceExists: "SKIP", clients: .clients}' infra/keycloak/import/weddingflow-realm.json |
docker compose exec -T keycloak bash -c '
  set -euo pipefail
  K=/opt/keycloak/bin/kcadm.sh
  CFG=$(mktemp)
  trap "rm -f \"$CFG\"" EXIT
  json=$(cat)
  json=${json//"\${WF_OIDC_CLIENT_SECRET}"/"$WF_OIDC_CLIENT_SECRET"}
  json=${json//"\${WF_STACK_ORIGIN}"/"$WF_STACK_ORIGIN"}
  $K config credentials --config "$CFG" --server http://localhost:8180 --realm master \
    --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" >/dev/null 2>&1
  printf "%s" "$json" | $K create partialImport --config "$CFG" -r weddingflow -o -f -
' | jq -r '.results[] | "client \(.resourceName): \(if .action == "ADDED" then "added" else "already there, unchanged" end)"'

# The realm's mail server (Mailpit) arrived with the realm file too: without it Keycloak can't send
# the verification email of a self-registration. Set it only when the running realm has none, so a
# mail server configured by hand is never overwritten.
smtp_args=()
while IFS= read -r kv; do smtp_args+=(-s "smtpServer.$kv"); done \
  < <(jq -r '.smtpServer | to_entries[] | "\(.key)=\(.value)"' infra/keycloak/import/weddingflow-realm.json)
(( ${#smtp_args[@]} )) || { echo "no smtpServer in infra/keycloak/import/weddingflow-realm.json" >&2; exit 1; }
docker compose exec -T keycloak bash -c '
  set -euo pipefail
  K=/opt/keycloak/bin/kcadm.sh
  CFG=$(mktemp)
  trap "rm -f \"$CFG\"" EXIT
  $K config credentials --config "$CFG" --server http://localhost:8180 --realm master \
    --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" >/dev/null 2>&1
  if $K get realms/weddingflow --config "$CFG" --fields "smtpServer(host)" | grep -q "\"host\" *: *\"[^\"]"; then
    echo "realm mail server: already set, unchanged"
  else
    $K update realms/weddingflow --config "$CFG" "$@"
    echo "realm mail server: set (Mailpit)"
  fi
' bash "${smtp_args[@]}"
