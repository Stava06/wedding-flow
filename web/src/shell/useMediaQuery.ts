import { useEffect, useState } from 'react';

/**
 * Whether a media query matches, kept up to date when the window crosses it (PR #91 review: a
 * width read once per render didn't follow a resize). `fallback` is the answer where
 * `matchMedia` doesn't exist (tests without it).
 */
export function useMediaQuery(query: string, fallback = true): boolean {
  const get = () => (typeof window.matchMedia === 'function' ? window.matchMedia(query).matches : fallback);
  const [matches, setMatches] = useState(get);
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return;
    const list = window.matchMedia(query);
    const onChange = () => {
      setMatches(list.matches);
    };
    list.addEventListener('change', onChange);
    return () => {
      list.removeEventListener('change', onChange);
    };
  }, [query]);
  return matches;
}
