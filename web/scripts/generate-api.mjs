// Generates the API client with Orval (D-51), or does nothing while the contract doesn't exist yet.
// contracts/openapi.yaml is added by the backend's slice 7.1; until then the frontend builds without
// a generated client.
import { spawnSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const webDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const spec = resolve(webDir, '../contracts/openapi.yaml');

if (!existsSync(spec)) {
  console.log(`api:generate skipped: ${spec} does not exist yet (added by backend slice 7.1).`);
  process.exit(0);
}

const result = spawnSync('pnpm', ['exec', 'orval', '--config', 'orval.config.ts'], {
  cwd: webDir,
  stdio: 'inherit',
});
process.exit(result.status ?? 1);
