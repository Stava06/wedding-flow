import { render } from '@testing-library/react';
import { createMemoryRouter } from 'react-router';
import { createQueryClient } from '../api/queryClient';
import { App } from '../app/App';
import { routes } from '../app/routes';

/** Renders the real route table and providers at `path`. Read retries keep their count, without the delay. */
export function renderApp(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  const queryClient = createQueryClient();
  const defaults = queryClient.getDefaultOptions();
  queryClient.setDefaultOptions({ ...defaults, queries: { ...defaults.queries, retryDelay: 0 } });
  return { router, queryClient, ...render(<App router={router} queryClient={queryClient} />) };
}
