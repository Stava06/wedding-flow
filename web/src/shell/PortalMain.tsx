import type { ReactNode } from 'react';
import { MAIN_ID } from './SkipLink';

export function PortalMain({ children }: { children: ReactNode }) {
  return (
    <main id={MAIN_ID} tabIndex={-1} className="mx-auto w-full max-w-content flex-1 p-4 lg:p-8">
      {children}
    </main>
  );
}
