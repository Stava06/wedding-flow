// The production Content-Security-Policy of the SPA (API.md §A12), in one place: `vite preview`
// sends it (vite.config.ts) and `pnpm check:csp:browser` verifies the build against it. Caddy sets
// the same header in the demo (with the Keycloak origin added to form-action).

/**
 * D-61: React Aria injects two constant <style> elements, which `style-src 'self'` would block.
 * They are allowed by hash (CSP3 hash sources apply to inline <style> elements; no nonce, so it
 * works with static hosting). No 'unsafe-inline'. A React Aria upgrade that changes either text
 * makes `check:csp:browser` fail with a violation; update the hash and API.md §A12 together.
 */
export const REACT_ARIA_STYLE_HASHES = {
  /** usePress: `@layer { [data-react-aria-pressable] { touch-action: pan-x pan-y pinch-zoom; } }` (every pressable). */
  pressable: 'sha256-38RhXrc7EdReTKsOm23ZPOCUgniTUUcjky8QOOrQx6o=',
  /** usePreventScroll on iOS/iPadOS WebKit: `@layer { * { overscroll-behavior: contain; } }` (every open Modal). */
  preventScrollIos: 'sha256-gYiS/BvZvRcK27JIXTuwhZ3hs2+VJ1X+2gUlE+farlg=',
} as const;

export function productionCsp(hashes: readonly string[] = Object.values(REACT_ARIA_STYLE_HASHES)): string {
  return [
    "default-src 'self'",
    "script-src 'self'",
    ["style-src 'self'", ...hashes.map((hash) => `'${hash}'`)].join(' '),
    "img-src 'self' data:",
    "font-src 'self'",
    "connect-src 'self'",
    "manifest-src 'self'",
    "worker-src 'self'",
    "object-src 'none'",
    "base-uri 'none'",
    "frame-ancestors 'none'",
    "form-action 'self'",
  ].join('; ');
}
