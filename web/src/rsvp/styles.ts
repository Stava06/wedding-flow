// The RSVP page's controls: native elements (no React Aria in this entry, D-63), 44 px targets
// (DESIGN_TOKENS `size.target.comfortable`), states from native pseudo-classes.
const base =
  'inline-flex min-h-target items-center justify-center gap-2 rounded-md px-5 font-medium disabled:opacity-60 aria-disabled:opacity-60';

export const primaryAction = `${base} bg-accent text-on-accent hover:bg-accent-hover`;
export const secondaryAction = `${base} border border-line-strong bg-canvas text-fg hover:bg-surface`;
export const linkButton = 'min-h-target rounded-sm text-fg-accent underline';
export const textInput = 'min-h-target w-full rounded-md border border-line-strong bg-canvas px-3 text-fg aria-[invalid=true]:border-danger';
