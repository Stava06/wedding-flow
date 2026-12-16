// Loads the production build (`vite preview`, which sends the production CSP; vite.config.ts) in
// headless Chrome, exercises the shell (account menu, theme switch, navigation drawer) and fails on
// any CSP violation, injected <style> element or uncaught exception.
//
// Why a real browser: React Aria skips its runtime <style> injection when NODE_ENV is "test", so
// jsdom can't see it (src/styles/reactAriaCsp.ts). No dependency: Chrome DevTools Protocol over
// Node's built-in WebSocket. Chrome: $CHROME_PATH, else the platform's default install.
// Run after `pnpm build`.
import { spawn } from 'node:child_process';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const webDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const PREVIEW = 'http://localhost:4173';
const DEBUG_PORT = 9333;
const ROUTE = '/weddings/0190a1b2-0000-7000-8000-000000000001/guests';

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
  if (!csp.includes("style-src 'self'") || !csp.includes("script-src 'self'")) {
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
  const failures = [];
  ws.addEventListener('message', (event) => {
    const message = JSON.parse(event.data);
    if (message.id !== undefined) {
      pending.get(message.id)?.(message);
      pending.delete(message.id);
    } else if (message.method === 'Log.entryAdded' && /Content Security Policy/i.test(message.params.entry.text)) {
      failures.push(`console: ${message.params.entry.text}`);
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
    console.log(`  ok: ${name}`);
  };

  await send('Log.enable');
  await send('Runtime.enable');
  await send('Page.enable');
  // Below bp.lg, so the navigation drawer exists.
  await send('Emulation.setDeviceMetricsOverride', { width: 400, height: 800, deviceScaleFactor: 1, mobile: false });
  await send('Page.addScriptToEvaluateOnNewDocument', {
    source:
      "window.__cspViolations=[];document.addEventListener('securitypolicyviolation',e=>window.__cspViolations.push(e.violatedDirective+' '+(e.blockedURI||'')+' '+(e.sample||'')));",
  });
  await send('Page.navigate', { url: PREVIEW + ROUTE });
  await sleep(1500);

  const heading = await evaluate("document.querySelector('h1')?.textContent ?? ''");
  if (heading !== 'Guests') throw new Error(`the app did not render (h1 = "${heading}")`);
  console.log('  ok: rendered under the production CSP');
  await step('open the account menu', `document.querySelector('button[aria-label="Account menu"]').click()`);
  await step(
    'choose the dark theme',
    `[...document.querySelectorAll('[role=menuitemradio]')].find((e) => e.textContent === 'Dark').click()`,
  );
  const theme = await evaluate('document.documentElement.dataset.theme');
  if (theme !== 'dark') failures.push(`theme not applied (data-theme = ${theme})`);
  await step('open the navigation drawer', `document.querySelector('button[aria-label="Open navigation"]').click()`);
  const dialog = await evaluate("document.querySelector('[role=dialog]') !== null");
  if (!dialog) failures.push('navigation drawer did not open');

  const styles = await evaluate("[...document.querySelectorAll('style')].map((e) => e.id || e.outerHTML.slice(0, 80))");
  for (const style of styles) failures.push(`<style> element in the document: ${style}`);
  for (const violation of await evaluate('window.__cspViolations')) failures.push(`CSP violation: ${violation}`);

  ws.close();
  if (failures.length > 0) {
    console.error(`Browser CSP check failed:\n  ${failures.join('\n  ')}`);
    process.exitCode = 1;
  } else {
    console.log('Browser CSP check passed: no violations, no <style> elements, no exceptions.');
  }
}

main()
  .catch((error) => {
    console.error(`Browser CSP check could not run: ${error instanceof Error ? error.message : String(error)}`);
    process.exitCode = 1;
  })
  .finally(stopAll);
