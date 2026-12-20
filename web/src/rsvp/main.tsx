// The public RSVP page's own entry (D-63, UX.md §6.15): no React Router, TanStack Query or React
// Aria, so the guest downloads only what this page needs.
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { applyDocumentLocale } from '../i18n/core';
import '../styles/index.css';
import { applyTheme, readThemePreference } from '../theme/theme';
import { initialRsvpLocale } from './i18n';
import { RsvpApp } from './RsvpApp';
import { captureRsvpToken } from './token';

// The token leaves the address bar first, before React or any request (D-22, D-71's rule for /invite).
const token = captureRsvpToken();

applyTheme(readThemePreference());
// The sticky "Send answers" bar must not cover the focused field (2.4.11, DESIGN_TOKENS §7).
document.documentElement.classList.add('scroll-pb-24');
applyDocumentLocale(initialRsvpLocale());

const container = document.getElementById('root');
if (container === null) throw new Error('#root is missing from rsvp.html');

createRoot(container).render(
  <StrictMode>
    <RsvpApp token={token} />
  </StrictMode>,
);
