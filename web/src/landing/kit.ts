import { useLayoutEffect } from 'react';

/**
 * The design kit's plain files (design-taste-frontend 2.5.1), copied unchanged into `public/kit/` and
 * loaded only by the public product site: the hover layer (`motion/motion.css`) and the moments
 * loader with its one dealt moment (`moments/`). Same origin, so the CSP (`style-src 'self'`,
 * `script-src 'self'`) allows them; nothing is inlined.
 */
export const KIT = `${import.meta.env.BASE_URL}kit/`;

export interface DocumentMarks {
  description: string;
  title: string;
}

/**
 * The page's marks on `<html>` and in `<head>` while the landing page is mounted, removed again when
 * it unmounts, so the app's pages never see them:
 * - `data-type`, `data-radius`, `data-buttons` and `data-motion` (the kit's names: a software page,
 *   soft radius, solid buttons, the hover layer on). An existing `data-motion="off"` (the e2e tests'
 *   switch, tokens.css) is kept.
 * - `m-enter`: the hero enters once on load (styles/landing.css runs the entrance itself, so the
 *   kit's own hold never applies: the hero carries `is-entered`).
 * - the page-kind, description and share metas, and the kit's hover layer stylesheet.
 */
export function useDocumentMarks({ description, title }: DocumentMarks) {
  useLayoutEffect(() => {
    const html = document.documentElement;
    const attrs: Record<string, string> = { 'data-type': 'software', 'data-radius': 'soft', 'data-buttons': 'solid' };
    if (!html.hasAttribute('data-motion')) attrs['data-motion'] = '';
    for (const [name, value] of Object.entries(attrs)) html.setAttribute(name, value);
    html.classList.add('m-enter');

    const added: Element[] = [];
    const meta = (key: 'name' | 'property', name: string, content: string) => {
      const element = document.createElement('meta');
      element.setAttribute(key, name);
      element.setAttribute('content', content);
      document.head.append(element);
      added.push(element);
    };
    meta('name', 'page-type', 'software');
    meta('name', 'site-kind', 'software');
    meta('name', 'description', description);
    meta('property', 'og:type', 'website');
    meta('property', 'og:title', title);
    meta('property', 'og:description', description);
    meta('property', 'og:image', `${import.meta.env.BASE_URL}share.jpg`);
    meta('name', 'twitter:card', 'summary_large_image');
    const link = document.createElement('link');
    link.rel = 'stylesheet';
    link.href = `${KIT}motion/motion.css`;
    document.head.append(link);
    added.push(link);

    return () => {
      for (const name of Object.keys(attrs)) html.removeAttribute(name);
      html.classList.remove('m-enter');
      for (const element of added) element.remove();
    };
  }, [description, title]);
}

interface MomentHost extends HTMLElement {
  __moment?: { destroy?: () => void };
  __momentP?: Promise<unknown>;
}

interface MomentsModule {
  mount: (element: HTMLElement) => Promise<unknown>;
}

declare global {
  interface Window {
    __momentsManual?: boolean;
  }
}

/**
 * Mounts the kit's moment on `element` with the kit's own loader (`moments/moments.js`, which links the
 * moment's CSS and imports its module), and destroys it on unmount. `__momentsManual` stops the loader
 * from scanning the whole document on import: React owns the page, so the landing page mounts its one
 * moment itself. `onMounted` runs once it is live.
 */
export function mountMoment(element: HTMLElement, onMounted: () => void): () => void {
  const state = { cancelled: false };
  window.__momentsManual = true;
  const url = `${KIT}moments/moments.js`;
  (import(/* @vite-ignore */ url) as Promise<MomentsModule>)
    .then(async (moments) => {
      if (state.cancelled) return;
      await moments.mount(element);
      onMounted();
    })
    .catch(() => {
      // The words stand as a wrapped row without the moment (styles/landing.css).
    });
  return () => {
    state.cancelled = true;
    const host = element as MomentHost;
    try {
      host.__moment?.destroy?.();
    } catch {
      // already gone
    }
    delete host.__moment;
    delete host.__momentP;
    host.removeAttribute('data-moment-mounted');
    host.removeAttribute('data-moment-still');
  };
}
