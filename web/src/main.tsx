import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter } from 'react-router';
import { captureInviteFragment } from './api/invite';
import { createQueryClient } from './api/queryClient';
import { App } from './app/App';
import { routes } from './app/routes';
import { applyDocumentLocale, resolveLocale } from './i18n/locale';
import './styles/index.css';
// The landing page's own styles (all scoped to `.lp`): linked here, not from LandingPage.tsx, so the
// guests' RSVP entry never carries them and tests render without a runtime <style> (CSP test).
import './styles/landing.css';
import { applyTheme, readThemePreference } from './theme/theme';

// Theme and locale are applied before React renders (DESIGN_TOKENS §9, ACCESSIBILITY_AND_I18N §3.1)
// by this external module: no inline script, so CSP `script-src 'self'` holds.
// A co-owner invite token leaves the address bar first, before React, the router or any request
// (API.md §B2 step 1, UX.md §12). InvitePage calls it again (idempotent) for in-app navigations.
if (window.location.pathname === '/invite') captureInviteFragment();

applyTheme(readThemePreference());
applyDocumentLocale(resolveLocale());

const container = document.getElementById('root');
if (container === null) throw new Error('#root is missing from index.html');

createRoot(container).render(
  <StrictMode>
    <App router={createBrowserRouter(routes)} queryClient={createQueryClient()} />
  </StrictMode>,
);
