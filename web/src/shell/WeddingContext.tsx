import { createContext, useContext } from 'react';
import type { Wedding } from '../api/generated/model';
import type { WeddingPermissions } from '../api/weddingAccess';

export interface CurrentWedding {
  wedding: Wedding;
  permissions: WeddingPermissions;
}

/** Routes under `/weddings/:wid` share the wedding loaded by WeddingLayout (UX.md §2.2). */
export const WeddingContext = createContext<CurrentWedding | null>(null);

export function useCurrentWedding(): CurrentWedding {
  const value = useContext(WeddingContext);
  if (value === null) throw new Error('useCurrentWedding must be used inside WeddingLayout');
  return value;
}
