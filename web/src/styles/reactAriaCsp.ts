// React Aria's usePress injects `<style id="react-aria-pressable-style">` on first use, unless an
// element with that id already exists (react-aria 3.54 `usePress`). An injected <style> violates
// CSP `style-src 'self'` (API.md §A12), and Caddy serves static files, so there is no nonce.
// We ship the same rule in index.css and claim the id with a marker before React renders.
// `pnpm check:csp:browser` loads the build under the production CSP and fails if this regresses.
export const REACT_ARIA_PRESSABLE_STYLE_ID = 'react-aria-pressable-style';

export function preemptReactAriaStyleInjection(doc: Document = document): void {
  if (doc.getElementById(REACT_ARIA_PRESSABLE_STYLE_ID) !== null) return;
  const marker = doc.createElement('meta');
  marker.id = REACT_ARIA_PRESSABLE_STYLE_ID;
  marker.name = 'wf-static-style';
  marker.content = 'react-aria-pressable rules are in the bundled stylesheet';
  doc.head.append(marker);
}
