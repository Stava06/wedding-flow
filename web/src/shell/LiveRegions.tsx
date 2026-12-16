// The two app-level live regions (ACCESSIBILITY_AND_I18N §2.6). They exist from the first render,
// because screen readers ignore regions that appear together with their content.
import { createContext, useCallback, useContext, useMemo, useState, type ReactNode } from 'react';

type Politeness = 'polite' | 'assertive';

interface LiveRegionContextValue {
  announce: (message: string, politeness?: Politeness) => void;
}

const LiveRegionContext = createContext<LiveRegionContextValue | null>(null);

export function LiveRegionProvider({ children }: { children: ReactNode }) {
  const [polite, setPolite] = useState('');
  const [assertive, setAssertive] = useState('');

  const announce = useCallback((message: string, politeness: Politeness = 'polite') => {
    const set = politeness === 'polite' ? setPolite : setAssertive;
    // Clear first so repeating the same message is announced again.
    set('');
    requestAnimationFrame(() => {
      set(message);
    });
  }, []);

  const value = useMemo(() => ({ announce }), [announce]);

  return (
    <LiveRegionContext value={value}>
      {children}
      <div className="sr-only" role="status" aria-live="polite" aria-atomic="true">
        {polite}
      </div>
      <div className="sr-only" role="alert" aria-live="assertive" aria-atomic="true">
        {assertive}
      </div>
    </LiveRegionContext>
  );
}

export function useAnnounce(): LiveRegionContextValue['announce'] {
  const context = useContext(LiveRegionContext);
  if (context === null) throw new Error('useAnnounce must be used inside <LiveRegionProvider>');
  return context.announce;
}
