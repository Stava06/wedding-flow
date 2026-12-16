#!/bin/sh
# Bootstrap, run once per cluster by the postgres superuser.
# The official postgres image runs /docker-entrypoint-initdb.d scripts only when the
# data directory is empty; the same script is used locally, in Testcontainers and on
# the demo VM. Design: docs/database/MIGRATIONS_AND_ENVIRONMENTS.md §4 (ADR-008, D-21).
# Passwords come from environment variables; nothing secret is stored here.
set -eu

: "${WF_OWNER_PASSWORD:?WF_OWNER_PASSWORD is required}"
: "${WF_APP_PASSWORD:?WF_APP_PASSWORD is required}"
: "${WF_READONLY_PASSWORD:?WF_READONLY_PASSWORD is required}"
: "${KEYCLOAK_DB_PASSWORD:?KEYCLOAK_DB_PASSWORD is required}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
     -v owner_pw="$WF_OWNER_PASSWORD" -v app_pw="$WF_APP_PASSWORD" \
     -v ro_pw="$WF_READONLY_PASSWORD" -v kc_pw="$KEYCLOAK_DB_PASSWORD" <<'SQL'
CREATE ROLE wf_owner    LOGIN PASSWORD :'owner_pw' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION BYPASSRLS;
CREATE ROLE wf_app      LOGIN PASSWORD :'app_pw'   NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
CREATE ROLE wf_readonly LOGIN PASSWORD :'ro_pw'    NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
CREATE ROLE keycloak    LOGIN PASSWORD :'kc_pw'    NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;

ALTER ROLE wf_app      SET statement_timeout = '15s';
ALTER ROLE wf_app      SET lock_timeout = '5s';
ALTER ROLE wf_app      SET idle_in_transaction_session_timeout = '60s';
ALTER ROLE wf_readonly SET default_transaction_read_only = on;
ALTER ROLE wf_readonly SET statement_timeout = '60s';

CREATE DATABASE weddingflow OWNER wf_owner;
CREATE DATABASE keycloak    OWNER keycloak;
REVOKE ALL ON DATABASE weddingflow FROM PUBLIC;
REVOKE ALL ON DATABASE keycloak    FROM PUBLIC;
GRANT CONNECT ON DATABASE weddingflow TO wf_app, wf_readonly;

\connect weddingflow
REVOKE ALL ON SCHEMA public FROM PUBLIC;
SQL
