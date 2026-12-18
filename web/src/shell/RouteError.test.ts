import { describe, expect, it } from 'vitest';
import { isChunkLoadError } from './RouteError';

describe('isChunkLoadError', () => {
  it.each([
    'Failed to fetch dynamically imported module: https://app.test/assets/SettingsPage-abc.js', // Chromium
    'error loading dynamically imported module: https://app.test/assets/SettingsPage-abc.js', // Firefox
    'Importing a module script failed.', // Safari
  ])('recognizes "%s"', (message) => {
    expect(isChunkLoadError(new TypeError(message))).toBe(true);
  });

  it('treats other errors as other errors', () => {
    expect(isChunkLoadError(new Error('Cannot read properties of undefined'))).toBe(false);
    expect(isChunkLoadError('Failed to fetch dynamically imported module')).toBe(false);
  });
});
