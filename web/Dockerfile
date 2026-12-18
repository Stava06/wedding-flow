# WeddingFlow web image: the SPA build served by the standard Caddy image (ADR-006, D-41: no custom
# Caddy build), with infra/caddy/Caddyfile. Build from the repository root, because the API client is
# generated from contracts/openapi.yaml:
#   docker build -f web/Dockerfile -t weddingflow-web:local .
# Base images are pinned by tag and digest; bump both together.

# ---- build: pnpm (the version in package.json's packageManager) on Node 26 ----
FROM node:26.15.1-trixie-slim@sha256:733cc443cf6497f7bbaa3e522c0367f36a806b53713eae68cbc28bfbc5e8849b AS build
# Node 26 no longer bundles Corepack, so pnpm is installed at the pinned version.
RUN npm install --global --no-fund --no-audit pnpm@9.15.9
WORKDIR /src/web
COPY web/package.json web/pnpm-lock.yaml web/.npmrc ./
# Its own layer: rebuilt only when the manifest or the lockfile changes (no BuildKit features, so
# the classic builder works too).
RUN pnpm install --frozen-lockfile
COPY contracts/openapi.yaml /src/contracts/openapi.yaml
COPY web/ ./
RUN pnpm api:generate && pnpm build

# ---- runtime: standard Caddy, non-root ----
FROM caddy:2.11.9@sha256:ba5419d52b77fc3e52d78418342ed27f009d9d36dbae790d12a5dfbbde1b4ab7
COPY infra/caddy/Caddyfile /etc/caddy/Caddyfile
COPY --from=build /src/web/dist/ /srv/
# The site listens on 8088 (no privileged port) with automatic HTTPS and the admin API off, so
# Caddy needs no root and no writable state beyond its default directories.
RUN chown -R 65532:65532 /data /config
USER 65532:65532
EXPOSE 8088
