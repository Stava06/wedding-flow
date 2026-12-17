// Generates the API client with Orval (D-51) from the committed contract (API.md §C3).
// The SPA imports the generated hooks (src/api/generated/, git-ignored), so a missing spec is an
// error with a clear message rather than a silent skip followed by confusing type errors.
import { spawnSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const webDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const spec = resolve(webDir, '../contracts/openapi.yaml');

if (!existsSync(spec)) {
  console.error(`api:generate failed: ${spec} is missing. The contract is committed by the backend (API.md §C3).`);
  process.exit(1);
}

const result = spawnSync('pnpm', ['exec', 'orval', '--config', 'orval.config.ts'], {
  cwd: webDir,
  stdio: 'inherit',
});
process.exit(result.status ?? 1);
