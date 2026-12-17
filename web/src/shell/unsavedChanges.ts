import { useEffect, useRef } from 'react';

/**
 * Dirty forms register a function that renders their current values as plain text (UX.md §8.3).
 * On a 401 the session-expired dialog offers "Copy my changes", which copies that text to the
 * clipboard. Nothing is written to browser storage (D-53: no drafts; they contain guest PII).
 */
type UnsavedChangesSource = () => string | undefined;

const sources = new Set<UnsavedChangesSource>();

export function registerUnsavedChanges(source: UnsavedChangesSource): () => void {
  sources.add(source);
  return () => {
    sources.delete(source);
  };
}

/** The unsaved changes of every dirty form on the page, as plain text, or undefined if there are none. */
export function collectUnsavedChanges(): string | undefined {
  const parts = [...sources].map((source) => source()?.trim()).filter((text): text is string => !!text);
  return parts.length > 0 ? parts.join('\n\n') : undefined;
}

/**
 * For forms: `describe` returns the form's values as plain text while it's dirty, else undefined.
 * Always reads the latest `describe`, so callers can pass an inline function.
 */
export function useUnsavedChanges(describe: UnsavedChangesSource): void {
  const latest = useRef(describe);
  useEffect(() => {
    latest.current = describe;
  });
  useEffect(() => registerUnsavedChanges(() => latest.current()), []);
}
