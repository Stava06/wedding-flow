import { createContext, useContext } from 'react';

/** True while the app shows the location it was loaded with (no client-side navigation yet). */
export const InitialLocationContext = createContext(true);

export function useIsInitialLocation(): boolean {
  return useContext(InitialLocationContext);
}
