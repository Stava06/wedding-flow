// Loads the production build (`vite preview`, which sends the production CSP from csp.ts) in
// headless Chrome, opens the signed-out landing page (a lazy route that links its own stylesheet),
// exercises the shell (account menu, theme switch, navigation drawer) and fails on
// any CSP violation, uncaught exception, or <style> element whose hash isn't allowed by the CSP.
//
// Two passes: desktop Chrome, and iOS WebKit emulation (iPhone UA and platform, touch), because
// React Aria injects a second <style> only on iOS/iPadOS WebKit (D-61). The iOS pass fails if that
// <style> doesn't appear, so the emulation can't silently stop exercising the path.
//
// Why a real browser: React Aria skips these injections under NODE_ENV=test, so jsdom can't see
// them. No dependency: Chrome DevTools Protocol over Node's built-in WebSocket (and Node's native
// TypeScript support to read csp.ts). Chrome: $CHROME_PATH, else the platform's default install.
// There is no backend here: `GET /api/v1/users/me` and `GET /api/v1/weddings/{id}` are answered by
// DevTools (Fetch domain) with synthetic data, so the signed-in wedding shell renders. Run after
// `pnpm build`.
import { spawn } from 'node:child_process';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { REACT_ARIA_STYLE_HASHES } from '../csp.ts';

const webDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const PREVIEW = 'http://localhost:4173';
const DEBUG_PORT = 9333;
const WEDDING_ID = '0190a1b2-0000-7000-8000-000000000001';
const ROUTE = `/weddings/${WEDDING_ID}/guests`;
const ALLOWED_STYLE_HASHES = new Set(Object.values(REACT_ARIA_STYLE_HASHES));
const DISPLAY_NAME = 'Dana Levi';
// Synthetic `Me` (contracts/openapi.yaml), answered in place of the BFF.
const ME = {
  user: { id: '0190a1b2-0000-7000-8000-0000000000aa', displayName: DISPLAY_NAME, email: 'dana@example.test', emailVerified: true, locale: 'en' },
  workspaces: [{ id: '0190a1b2-0000-7000-8000-0000000000bb', name: DISPLAY_NAME, kind: 'PERSONAL', role: 'OWNER' }],
  weddings: [{ id: WEDDING_ID, displayName: 'Dana & Noa', eventDate: '2027-06-20', status: 'PLANNING', role: 'OWNER', inMyWorkspace: true }],
};
// Synthetic `Wedding` for the wedding layout's getWedding.
const WEDDING = {
  id: WEDDING_ID,
  displayName: 'Dana & Noa',
  partner1Name: 'Dana',
  partner2Name: 'Noa',
  eventDate: '2027-06-20',
  startTime: '18:00',
  timeZone: 'Europe/Lisbon',
  venueName: 'Quinta do Mar',
  venueAddress: null,
  currency: 'EUR',
  rsvpDeadline: '2027-05-30',
  expectedGuestCount: 120,
  locale: 'en',
  invitationMessage: null,
  status: 'PLANNING',
  completedAt: null,
  archivedAt: null,
  cancelledAt: null,
  myRole: 'OWNER',
  version: 1,
  createdAt: '2026-12-01T10:00:00Z',
  updatedAt: '2026-12-01T10:00:00Z',
};
const answerFor = (url) => (new URL(url).pathname === `/api/v1/weddings/${WEDDING_ID}` ? WEDDING : ME);
// The landing page runs signed out: its getMe probe gets the BFF's 401 (API.md §A14).
const UNAUTHENTICATED = { type: 'about:blank', title: 'Unauthorized', status: 401, code: 'unauthenticated' };
let signedIn = false;

const PASSES = [
  {
    name: 'desktop Chrome',
    setup: [['Emulation.setDeviceMetricsOverride', { width: 400, height: 800, deviceScaleFactor: 1, mobile: false }]],
    requiredStyles: [REACT_ARIA_STYLE_HASHES.pressable],
  },
  {
    name: 'iOS WebKit (emulated iPhone)',
    setup: [
      [
        'Emulation.setUserAgentOverride',
        {
          userAgent:
            'Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1',
          platform: 'iPhone',
        },
      ],
      ['Emulation.setTouchEmulationEnabled', { enabled: true, maxTouchPoints: 5 }],
      ['Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 3, mobile: true }],
    ],
    requiredStyles: [REACT_ARIA_STYLE_HASHES.pressable, REACT_ARIA_STYLE_HASHES.preventScrollIos],
  },
];

const sha256 = (text) => `sha256-${createHash('sha256').update(text, 'utf8').digest('base64')}`;

const chromePath =
  process.env.CHROME_PATH ??
  (process.platform === 'darwin' ? '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' : 'google-chrome');

const sleep = (ms) => new Promise((done) => setTimeout(done, ms));
const children = [];
const stopAll = () => children.forEach((child) => child.kill());

async function waitFor(url, attempts = 100) {
  for (let i = 0; i < attempts; i++) {
    try {
      const response = await fetch(url);
      if (response.ok) return response;
    } catch {
      // not up yet
    }
    await sleep(200);
  }
  throw new Error(`timed out waiting for ${url}`);
}

async function main() {
  children.push(spawn(join(webDir, 'node_modules/.bin/vite'), ['preview'], { cwd: webDir, stdio: 'ignore' }));
  const page = await waitFor(PREVIEW + ROUTE);
  const csp = page.headers.get('content-security-policy') ?? '';
  if (!csp.includes("style-src 'self'") || !csp.includes("script-src 'self'") || csp.includes('unsafe-inline')) {
    throw new Error(`vite preview does not send the production CSP: "${csp}"`);
  }

  children.push(
    spawn(
      chromePath,
      [
        '--headless=new',
        '--no-first-run',
        '--no-default-browser-check',
        `--remote-debugging-port=${DEBUG_PORT}`,
        `--user-data-dir=${mkdtempSync(join(tmpdir(), 'wf-csp-'))}`,
        ...(process.env.CI ? ['--no-sandbox'] : []),
        'about:blank',
      ],
      { stdio: 'ignore' },
    ),
  );
  const targets = await (await waitFor(`http://127.0.0.1:${DEBUG_PORT}/json`)).json();
  const target = targets.find((t) => t.type === 'page');
  const ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((done, fail) => {
    ws.addEventListener('open', done);
    ws.addEventListener('error', fail);
  });

  let nextId = 0;
  const pending = new Map();
  let failures = [];
  ws.addEventListener('message', (event) => {
    const message = JSON.parse(event.data);
    if (message.id !== undefined) {
      pending.get(message.id)?.(message);
      pending.delete(message.id);
    } else if (message.method === 'Log.entryAdded' && /Content Security Policy/i.test(message.params.entry.text)) {
      failures.push(`console: ${message.params.entry.text}`);
    } else if (message.method === 'Fetch.requestPaused') {
      send('Fetch.fulfillRequest', {
        requestId: message.params.requestId,
        responseCode: signedIn ? 200 : 401,
        responseHeaders: [
          { name: 'Content-Type', value: signedIn ? 'application/json' : 'application/problem+json' },
          { name: 'Cache-Control', value: 'no-store' },
        ],
        body: Buffer.from(JSON.stringify(signedIn ? answerFor(message.params.request.url) : UNAUTHENTICATED)).toString('base64'),
      });
    } else if (message.method === 'Runtime.exceptionThrown') {
      failures.push(`exception: ${message.params.exceptionDetails.exception?.description ?? message.params.exceptionDetails.text}`);
    }
  });
  const send = (method, params = {}) =>
    new Promise((done) => {
      const id = ++nextId;
      pending.set(id, done);
      ws.send(JSON.stringify({ id, method, params }));
    });
  const evaluate = async (expression) => {
    const { result } = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (result.exceptionDetails) throw new Error(`${expression}: ${result.exceptionDetails.exception?.description}`);
    return result.result.value;
  };
  const step = async (name, expression, wait = 400) => {
    await evaluate(expression);
    await sleep(wait);
    console.log(`    ok: ${name}`);
  };

  await send('Log.enable');
  await send('Runtime.enable');
  await send('Page.enable');
  await send('Fetch.enable', {
    patterns: [
      { urlPattern: '*/api/v1/users/me', requestStage: 'Request' },
      { urlPattern: `*/api/v1/weddings/${WEDDING_ID}`, requestStage: 'Request' },
    ],
  });
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source:
      "window.__cspViolations=[];document.addEventListener('securitypolicyviolation',e=>window.__cspViolations.push(e.violatedDirective+' '+(e.blockedURI||'')+' '+(e.sample||'')));",
  });

  const allFailures = [];

  // The landing page (`/`): its chunk and stylesheet load lazily (app/routes.tsx). The stylesheet
  // must arrive as a same-origin <link> (style-src 'self'), never as a <style>.
  console.log('  landing page, signed out:');
  await send('Page.navigate', { url: `${PREVIEW}/` });
  const landingDeadline = Date.now() + 10_000;
  const readLanding = () => evaluate("document.querySelector('.lp h1')?.textContent ?? ''");
  let landingHeading = await readLanding();
  while (landingHeading === '' && Date.now() < landingDeadline) {
    await sleep(200);
    landingHeading = await readLanding();
  }
  if (landingHeading === '') throw new Error('the landing page did not render');
  console.log('    ok: rendered under the production CSP');
  const landingFailures = [];
  const spacing = await evaluate("getComputedStyle(document.querySelector('.lp')).getPropertyValue('--s-1').trim()");
  if (spacing !== '4px') landingFailures.push(`the landing stylesheet did not apply (--s-1 = "${spacing}")`);
  else console.log('    ok: the landing stylesheet applied');
  for (const text of await evaluate("[...document.querySelectorAll('style')].map((e) => e.textContent)")) {
    const hash = sha256(text);
    if (!ALLOWED_STYLE_HASHES.has(hash)) landingFailures.push(`<style> not allowed by the CSP (${hash}): ${text.slice(0, 80)}`);
  }
  for (const violation of await evaluate('window.__cspViolations')) landingFailures.push(`CSP violation: ${violation}`);
  allFailures.push(...failures.map((failure) => `landing page: ${failure}`), ...landingFailures.map((failure) => `landing page: ${failure}`));
  signedIn = true;

  for (const pass of PASSES) {
    console.log(`  ${pass.name}:`);
    failures = [];
    for (const [method, params] of pass.setup) await send(method, params);
    await send('Page.navigate', { url: PREVIEW + ROUTE });
    await sleep(1500);

    // The SPA renders after its chunks and the two mocked API calls; on a slow runner that can take
    // longer than the fixed pause, so poll for the heading (bounded at 10 s) before failing.
    const readHeading = () => evaluate("document.querySelector('h1')?.textContent ?? ''");
    const deadline = Date.now() + 10_000;
    let heading = await readHeading();
    while (heading !== 'Guests' && Date.now() < deadline) {
      await sleep(200);
      heading = await readHeading();
    }
    if (heading !== 'Guests') throw new Error(`${pass.name}: the app did not render (h1 = "${heading}")`);
    console.log('    ok: rendered under the production CSP');
    const shownName = await evaluate("document.querySelector('header bdi')?.textContent ?? ''");
    if (shownName !== DISPLAY_NAME) failures.push(`signed-in name not shown in the top bar (got "${shownName}")`);
    else console.log('    ok: getMe answered, name shown in the top bar');
    await step('open the account menu', `document.querySelector('button[aria-label="Account menu"]').click()`);
    await step(
      'choose the dark theme',
      `[...document.querySelectorAll('[role=menuitemradio]')].find((e) => e.textContent === 'Dark').click()`,
    );
    const theme = await evaluate('document.documentElement.dataset.theme');
    if (theme !== 'dark') failures.push(`theme not applied (data-theme = ${theme})`);
    await step('open the navigation drawer', `document.querySelector('button[aria-label="Open navigation"]').click()`);
    if (!(await evaluate("document.querySelector('[role=dialog]') !== null"))) failures.push('navigation drawer did not open');

    const styles = await evaluate("[...document.querySelectorAll('style')].map((e) => e.textContent)");
    const seen = new Set();
    for (const text of styles) {
      const hash = sha256(text);
      seen.add(hash);
      if (!ALLOWED_STYLE_HASHES.has(hash)) failures.push(`<style> not allowed by the CSP (${hash}): ${text.slice(0, 80)}`);
    }
    for (const hash of pass.requiredStyles) {
      if (!seen.has(hash)) failures.push(`expected React Aria <style> ${hash} did not appear (emulation or React Aria changed)`);
    }
    for (const violation of await evaluate('window.__cspViolations')) failures.push(`CSP violation: ${violation}`);
    allFailures.push(...failures.map((failure) => `${pass.name}: ${failure}`));
  }

  ws.close();
  if (allFailures.length > 0) {
    console.error(`Browser CSP check failed:\n  ${allFailures.join('\n  ')}`);
    process.exitCode = 1;
  } else {
    console.log('Browser CSP check passed: no violations, no exceptions, only hash-allowed React Aria <style> elements.');
  }
}

main()
  .catch((error) => {
    console.error(`Browser CSP check could not run: ${error instanceof Error ? error.message : String(error)}`);
    process.exitCode = 1;
  })
  .finally(stopAll);
