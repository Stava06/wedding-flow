import { useState } from 'react';
import { RouterProvider } from 'react-aria-components';
import { Outlet, useHref, useLocation, useNavigate, type NavigateOptions } from 'react-router';
import { LiveRegionProvider } from './LiveRegions';
import { InitialLocationContext } from './navigation';
import { SessionExpiredDialog, useSessionExpiry } from './SessionExpiry';
import { ToastProvider } from './Toasts';

declare module 'react-aria-components' {
  interface RouterConfig {
    routerOptions: NavigateOptions;
  }
}

function SessionExpiry() {
  return <SessionExpiredDialog {...useSessionExpiry()} />;
}

/** Root of every route: React Aria links use the router; live regions and 401 handling are global. */
export function RootLayout() {
  const navigate = useNavigate();
  const location = useLocation();
  const [initialKey] = useState(location.key);

  return (
    <RouterProvider
      navigate={(to, options) => {
        void navigate(to, options);
      }}
      useHref={useHref}
    >
      <InitialLocationContext value={location.key === initialKey}>
        <LiveRegionProvider>
          <ToastProvider>
            <Outlet />
            <SessionExpiry />
          </ToastProvider>
        </LiveRegionProvider>
      </InitialLocationContext>
    </RouterProvider>
  );
}
