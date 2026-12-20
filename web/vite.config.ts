import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import type { Plugin } from 'vite';
import { defineConfig } from 'vitest/config';
import { productionCsp } from './csp.ts';

const ROOT = dirname(fileURLToPath(import.meta.url));

/**
 * `virtual:rsvp-catalog/<locale>`: the RSVP page's messages only (keys starting with `rsvp.`) of one
 * catalog, so the separate RSVP entry (D-63) loads the active locale's keys and nothing else
 * (ACCESSIBILITY_AND_I18N §4.1: "the RSVP page loads only its own keys"). en.json and he.json stay
 * the single source, checked by `pnpm check:i18n`.
 */
function rsvpCatalogs(): Plugin {
  const PREFIX = 'virtual:rsvp-catalog/';
  return {
    name: 'wf-rsvp-catalog',
    resolveId(id) {
      return id.startsWith(PREFIX) ? `\0${id}` : undefined;
    },
    load(id) {
      if (!id.startsWith(`\0${PREFIX}`)) return undefined;
      const locale = id.slice(PREFIX.length + 1);
      if (!/^(en|he)$/.test(locale)) this.error(`No RSVP catalog for "${locale}"`);
      const file = resolve(ROOT, 'src/i18n', `${locale}.json`);
      this.addWatchFile(file);
      const catalog = JSON.parse(readFileSync(file, 'utf8')) as Record<string, string>;
      const subset = Object.fromEntries(Object.entries(catalog).filter(([key]) => key.startsWith('rsvp.')));
      return `export default ${JSON.stringify(subset)};`;
    },
  };
}

// The BFF (Spring Boot, backend/) listens on 8080. The dev server proxies every path the BFF owns
// (API.md §A1), so the SPA and the API share one origin, as they do behind Caddy in the demo.
// changeOrigin stays false: Spring builds the OAuth2 redirect_uri from the Host header, which must be
// the dev server's, so the Keycloak callback comes back through this proxy and the session cookie
// is set on the SPA's origin.
const BFF = 'http://localhost:8080';
const bffProxy = { target: BFF, changeOrigin: false, xfwd: true };

// The production CSP and Referrer-Policy are set by Caddy (API.md §A12). `vite preview` serves the
// production build with the same policy (csp.ts), so a CSP violation in the built app shows up in the
// browser console, and in `pnpm check:csp:browser`, before it reaches the demo.
const PRODUCTION_CSP = productionCsp();

export default defineConfig({
  plugins: [react(), tailwindcss(), rsvpCatalogs()],
  server: {
    port: 5173,
    strictPort: true,
    headers: { 'Referrer-Policy': 'no-referrer' },
    proxy: {
      '/api': bffProxy,
      '/oauth2': bffProxy,
      '/login': bffProxy,
      '/logout': bffProxy,
    },
  },
  preview: {
    port: 4173,
    strictPort: true,
    headers: {
      'Content-Security-Policy': PRODUCTION_CSP,
      'Referrer-Policy': 'no-referrer',
    },
    proxy: {
      '/api': bffProxy,
      '/oauth2': bffProxy,
      '/login': bffProxy,
      '/logout': bffProxy,
    },
  },
  build: {
    // Never inline assets as data: URIs; everything is a same-origin file (CSP font-src/img-src).
    assetsInlineLimit: 0,
    sourcemap: false,
    // Two entries: the SPA, and the public RSVP page (D-63) without React Router, TanStack Query or
    // React Aria. `/rsvp` serves rsvp.html (Vite's html fallback here; a Caddy rewrite in the stack).
    rolldownOptions: {
      input: { main: resolve(ROOT, 'index.html'), rsvp: resolve(ROOT, 'rsvp.html') },
    },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    restoreMocks: true,
    unstubGlobals: true,
    css: true,
  },
});
