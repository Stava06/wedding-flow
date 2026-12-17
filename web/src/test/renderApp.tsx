import { render } from '@testing-library/react';
import { createMemoryRouter } from 'react-router';
import { createQueryClient } from '../api/queryClient';
import { App } from '../app/App';
import { routes } from '../app/routes';

/** Renders the real route table and providers at `path`. */
export function renderApp(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  return { router, ...render(<App router={router} queryClient={createQueryClient()} />) };
}
