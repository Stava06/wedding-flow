import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterEach } from 'vitest';
import { preemptReactAriaStyleInjection } from '../styles/reactAriaCsp';

// Same as main.tsx, so tests run the app as the browser does.
preemptReactAriaStyleInjection();

afterEach(() => {
  cleanup();
  localStorage.clear();
  sessionStorage.clear();
  document.documentElement.removeAttribute('data-theme');
});
