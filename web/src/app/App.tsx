import { QueryClientProvider, type QueryClient } from '@tanstack/react-query';
import type { ComponentProps, ReactNode } from 'react';
import { RouterProvider } from 'react-router';
import { useMe } from '../api/me';
import { I18nProvider } from '../i18n/I18nProvider';

type Router = ComponentProps<typeof RouterProvider>['router'];

/** The account's locale (D-55) from getMe once the portal has loaded it; this only reads the cache. */
function AccountI18nProvider({ children }: { children: ReactNode }) {
  const accountLocale = useMe({ enabled: false }).data?.user.locale;
  return <I18nProvider accountLocale={accountLocale}>{children}</I18nProvider>;
}

export function App({ router, queryClient }: { router: Router; queryClient: QueryClient }) {
  return (
    <QueryClientProvider client={queryClient}>
      <AccountI18nProvider>
        <RouterProvider router={router} />
      </AccountI18nProvider>
    </QueryClientProvider>
  );
}
