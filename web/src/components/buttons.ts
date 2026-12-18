// Button styles on the design tokens (DESIGN_TOKENS §1.2). React Aria marks state with data-*
// attributes; `aria-disabled` buttons stay focusable (ACCESSIBILITY_AND_I18N §2.1).
const base =
  'inline-flex min-h-control items-center justify-center gap-2 rounded-md px-4 font-medium data-disabled:opacity-60 aria-disabled:opacity-60';

export const primaryButton = `${base} bg-accent text-on-accent data-hovered:bg-accent-hover data-pressed:bg-accent-hover`;
export const secondaryButton = `${base} border border-line-strong bg-canvas text-fg data-hovered:bg-surface data-pressed:bg-sunken`;
export const dangerButton = `${base} bg-danger text-on-danger`;
/** Small inline action in a list row. */
export const rowButton =
  'inline-flex min-h-target-min items-center justify-center rounded-md border border-line-strong px-3 text-sm text-fg data-hovered:bg-surface data-pressed:bg-sunken data-disabled:opacity-60';
export const linkClass = 'rounded-sm text-fg-accent underline';
export const primaryLink = `${base} bg-accent text-on-accent hover:bg-accent-hover`;
export const secondaryLink = `${base} border border-line-strong text-fg-accent hover:bg-surface`;
