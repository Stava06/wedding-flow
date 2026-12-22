import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterEach, beforeEach, expect, vi } from 'vitest';
import { topLevelNavigation } from '../api/session';
import { intlErrorsInTests } from '../i18n/I18nProvider';
import { forgetPresets } from '../pages/guests/groupPreset';
import { resetSeatingHistories } from '../pages/seating/historyStore';
import { api, installMockApi } from './api';

beforeEach(() => {
  installMockApi();
  // jsdom doesn't implement navigation; tests assert on this spy instead.
  vi.spyOn(topLevelNavigation, 'assign').mockImplementation(() => undefined);
});

afterEach(() => {
  cleanup();
  // The seating undo history lives across pages (historyStore.ts); a test never sees another's steps.
  resetSeatingHistories();
  // D-119: the "Add them to…" preset lives in module memory for the session; tests start without one.
  forgetPresets();
  localStorage.clear();
  sessionStorage.clear();
  document.documentElement.removeAttribute('data-theme');
  // react-intl shows the raw ICU source for these; they must never happen (I18nProvider).
  const intlErrors = intlErrorsInTests.splice(0);
  expect(intlErrors, 'react-intl formatting errors').toEqual([]);
  expect(api.unexpected, 'requests with no mocked route (src/test/api.ts)').toEqual([]);
});
