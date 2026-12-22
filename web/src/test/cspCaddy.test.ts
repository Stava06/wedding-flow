/// <reference types="node" />
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { productionCsp } from '../../csp';

// infra/caddy/Caddyfile sends the SPA's CSP in the local Compose stack (API.md §A12). It must be
// web/csp.ts's policy, with only the Keycloak origin added to form-action: sign-out's form POST is
// redirected to Keycloak's end-session endpoint, and Chrome applies form-action to that redirect.
// Read with Node for the same reason as cspDoc.test.ts (the file is outside Vite's root).
const caddyfile = readFileSync(resolve(process.cwd(), '../infra/caddy/Caddyfile'), 'utf8');
const KEYCLOAK_ORIGIN = '{$WF_KEYCLOAK_ORIGIN}';

const policies = [...caddyfile.matchAll(/^\s*Content-Security-Policy "([^"]+)"/gm)].map((match) => match[1] ?? '');

describe('the Caddyfile sends web/csp.ts (API.md §A12)', () => {
  it('sets exactly one Content-Security-Policy', () => {
    expect(policies).toHaveLength(1);
  });

  it('adds only the Keycloak origin to form-action', () => {
    const caddy = policies[0] ?? '';
    expect(caddy).toContain(`form-action 'self' ${KEYCLOAK_ORIGIN}`);
    expect(caddy.replace(` ${KEYCLOAK_ORIGIN}`, '')).toBe(productionCsp());
  });

  it("never allows 'unsafe-inline' or 'unsafe-eval'", () => {
    expect(caddyfile).not.toMatch(/unsafe-(inline|eval)/);
  });
});

// THREAT_MODEL TB1, TM-I2, TM-I7, API.md §A9, §A12: the edge's other security headers.
describe('the Caddyfile sets the edge security headers (API.md §A12)', () => {
  const snippet = (name: string) => caddyfile.match(new RegExp(`^\\(${name}\\) \\{\\n([\\s\\S]*?)^\\}`, 'm'))?.[1] ?? '';
  const spa = snippet('spa_headers');
  const bff = caddyfile.match(/handle @bff \{\n([\s\S]*?)^\t\}/m)?.[1] ?? '';

  it('sends HSTS for a year on the SPA and on the BFF routes, without preload', () => {
    expect(snippet('hsts')).toContain('Strict-Transport-Security "max-age=31536000; includeSubDomains"');
    expect(spa).toContain('import hsts');
    expect(bff).toContain('import hsts');
    expect(snippet('hsts')).not.toContain('preload');
  });

  it('sends nosniff, no-referrer, frame denial and a Permissions-Policy with the SPA', () => {
    expect(spa).toContain('X-Content-Type-Options "nosniff"');
    expect(spa).toContain('Referrer-Policy "no-referrer"');
    expect(spa).toContain('X-Frame-Options "DENY"');
    expect(spa).toContain("frame-ancestors 'none'");
    expect(spa).toMatch(/Permissions-Policy "camera=\(\), microphone=\(\), geolocation=\(\)/);
  });

  it('drops client-chosen trace headers before the BFF', () => {
    expect(bff).toContain('request_header -traceparent');
    expect(bff).toContain('request_header -tracestate');
  });
});
