// Fails if the production build would need CSP 'unsafe-inline' or 'unsafe-eval' (API.md §A12:
// script-src 'self'; style-src 'self' plus React Aria's hashes). Run after `pnpm build`.
//
// HTML: no inline <script> (only external src=), no <style> elements, no style="" attributes,
// no on*="" handlers, no javascript: URLs, no external origins.
// JS:   no eval / new Function (the Vite and React builds need neither).
// A static scan can't see <style> elements created by JavaScript at runtime: those are covered by
// src/test/csp.test.tsx (jsdom) and `pnpm check:csp:browser` (real Chrome, incl. React Aria's
// hash-allowed styles, D-61).
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const dist = resolve(dirname(fileURLToPath(import.meta.url)), '../dist');

function files(dir) {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name);
    return statSync(path).isDirectory() ? files(path) : [path];
  });
}

const all = files(dist);
const problems = [];
const report = (file, message) => problems.push(`${relative(dist, file)}: ${message}`);

for (const file of all.filter((f) => f.endsWith('.html'))) {
  const html = readFileSync(file, 'utf8');
  for (const [tag] of html.matchAll(/<script\b[^>]*>/gi)) {
    if (!/\bsrc\s*=/.test(tag)) report(file, `inline script: ${tag}`);
    if (/\bsrc\s*=\s*["']?(https?:)?\/\//i.test(tag)) report(file, `external script: ${tag}`);
  }
  if (/<style\b/i.test(html)) report(file, '<style> element');
  if (/\sstyle\s*=/i.test(html)) report(file, 'style="" attribute');
  if (/\son[a-z]+\s*=/i.test(html)) report(file, 'inline event handler attribute');
  if (/javascript:/i.test(html)) report(file, 'javascript: URL');
  for (const [tag] of html.matchAll(/<link\b[^>]*>/gi)) {
    if (/\bhref\s*=\s*["']?(https?:)?\/\//i.test(tag)) report(file, `external resource: ${tag}`);
  }
}

for (const file of all.filter((f) => f.endsWith('.js'))) {
  const js = readFileSync(file, 'utf8');
  if (/\beval\s*\(/.test(js)) report(file, 'eval(');
  if (/\bnew\s+Function\s*\(/.test(js)) report(file, 'new Function(');
}

const counts = `${all.filter((f) => f.endsWith('.html')).length} HTML, ${all.filter((f) => f.endsWith('.js')).length} JS, ${all.filter((f) => f.endsWith('.css')).length} CSS files`;
if (problems.length > 0) {
  console.error(`CSP check failed (${counts}):\n  ${problems.join('\n  ')}`);
  process.exit(1);
}
console.log(`CSP check passed: ${counts} in dist/, no inline scripts, styles, handlers or eval.`);
