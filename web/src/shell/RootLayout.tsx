import { useState } from 'react';
import { RouterProvider } from 'react-aria-components';
import { Outlet, useHref, useLocation, useNavigate, type NavigateOptions } from 'react-router';
import { LiveRegionProvider } from './LiveRegions';
import { InitialLocationContext } from './navigation';
import { SessionExpiredDialog, useSessionExpiry } from './SessionExpiry';

declare module 'react-aria-components' {
  interface RouterConfig {
    routerOptions: NavigateOptions;
  }
}

function SessionExpiry() {
  const { expired } = useSessionExpiry();
  return <SessionExpiredDialog isOpen={expired} />;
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
          <Outlet />
          <SessionExpiry />
        </LiveRegionProvider>
      </InitialLocationContext>
    </RouterProvider>
  );
}
