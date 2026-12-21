import type { ReactNode } from 'react';
import { MAIN_ID } from './SkipLink';

export function PortalMain({ children }: { children: ReactNode }) {
  return (
    <main id={MAIN_ID} tabIndex={-1} className="mx-auto w-full max-w-content min-w-0 flex-1 px-4 py-6 lg:px-10 lg:py-10">
      {children}
    </main>
  );
}
