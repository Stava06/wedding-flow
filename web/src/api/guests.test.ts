import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, json, WEDDING_ID } from '../test/api';
import { downloadGuestExport, REVOKE_AFTER_MS, saveTextFile } from './guests';

const EXPORT = `GET /api/v1/weddings/${WEDDING_ID}/exports/guests.csv`;

const createObjectURL = vi.fn(() => 'blob:x');
const revokeObjectURL = vi.fn();

beforeEach(() => {
  api.setCsrfCookie();
  createObjectURL.mockClear();
  revokeObjectURL.mockClear();
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
  vi.spyOn(URL, 'createObjectURL').mockImplementation(createObjectURL);
  vi.spyOn(URL, 'revokeObjectURL').mockImplementation(revokeObjectURL);
});

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe('saveTextFile', () => {
  it('revokes the Blob URL only a few seconds after the click', () => {
    vi.useFakeTimers();
    saveTextFile('a,b\r\n', 'x.csv');
    vi.advanceTimersByTime(REVOKE_AFTER_MS - 1);
    expect(revokeObjectURL).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:x');
  });
});

describe('downloadGuestExport', () => {
  it('throws instead of saving an empty file when the body is not CSV text', async () => {
    api.routes.set(EXPORT, () => json({ unexpected: true }));
    await expect(downloadGuestExport(WEDDING_ID, 'UTC')).rejects.toThrow(TypeError);
    expect(createObjectURL).not.toHaveBeenCalled();
  });
});
