import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';
import { productionCsp } from './csp.ts';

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
  plugins: [react(), tailwindcss()],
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
