import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter } from 'react-router';
import { createQueryClient } from './api/queryClient';
import { App } from './app/App';
import { routes } from './app/routes';
import { applyDocumentLocale, resolveLocale } from './i18n/locale';
import { preemptReactAriaStyleInjection } from './styles/reactAriaCsp';
import './styles/index.css';
import { applyTheme, readThemePreference } from './theme/theme';

// Theme and locale are applied before React renders (DESIGN_TOKENS §9, ACCESSIBILITY_AND_I18N §3.1)
// by this external module: no inline script, so CSP `script-src 'self'` holds.
applyTheme(readThemePreference());
applyDocumentLocale(resolveLocale());
preemptReactAriaStyleInjection();

const container = document.getElementById('root');
if (container === null) throw new Error('#root is missing from index.html');

createRoot(container).render(
  <StrictMode>
    <App router={createBrowserRouter(routes)} queryClient={createQueryClient()} />
  </StrictMode>,
);
