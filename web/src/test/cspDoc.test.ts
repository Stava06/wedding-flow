/// <reference types="node" />
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { productionCsp, REACT_ARIA_STYLE_HASHES } from '../../csp';

// Read with Node, not a Vite `?raw` import: Vite only serves files inside its workspace root, and
// docs/ is outside web/ (whether it's allowed depended on files in parent directories).
// Vitest runs from web/ (its root), under jsdom, where import.meta.url isn't a file: URL.
const apiDoc = readFileSync(resolve(process.cwd(), '../docs/api/API.md'), 'utf8');

// API.md §A12 documents the production CSP that Caddy will send; web/csp.ts is what `vite preview`
// sends and `check:csp:browser` verifies. After a React Aria upgrade both must change together (D-61).

function section(markdown: string, heading: string): string {
  const start = markdown.indexOf(`### ${heading}`);
  if (start < 0) throw new Error(`API.md has no "### ${heading}" section`);
  const end = markdown.indexOf('\n### ', start + 1);
  return markdown.slice(start, end < 0 ? undefined : end);
}

function styleSrc(policy: string): string {
  const directive = policy.split(';').map((part) => part.trim()).find((part) => part.startsWith('style-src '));
  if (directive === undefined) throw new Error(`no style-src in "${policy.slice(0, 80)}…"`);
  return directive;
}

const a12 = section(apiDoc, 'A12. Security headers and CSP');
const documentedPolicy = /\| `Content-Security-Policy` \| `([^`]+)`/.exec(a12)?.[1];

describe('API.md §A12 and web/csp.ts agree (D-61)', () => {
  it('documents the SPA policy in the header table', () => {
    expect(documentedPolicy).toBeDefined();
  });

  it('has the same style-src directive, hashes included', () => {
    expect(styleSrc(documentedPolicy ?? '')).toBe(styleSrc(productionCsp()));
  });

  it('names every React Aria style hash, and no other, in §A12', () => {
    const documented = new Set(a12.match(/sha256-[A-Za-z0-9+/]+=*/g));
    expect(documented).toEqual(new Set(Object.values(REACT_ARIA_STYLE_HASHES)));
  });

  it('has the same script-src, default-src and object-src', () => {
    for (const name of ['default-src', 'script-src', 'object-src', 'base-uri', 'frame-ancestors']) {
      const pick = (policy: string) => policy.split(';').map((part) => part.trim()).find((part) => part.startsWith(`${name} `));
      expect(pick(documentedPolicy ?? ''), name).toBe(pick(productionCsp()));
    }
  });
});
