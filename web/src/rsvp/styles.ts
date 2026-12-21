// The RSVP page's controls: native elements (no React Aria in this entry, D-63), 44 px targets
// (DESIGN_TOKENS `size.target.comfortable`), states from native pseudo-classes. They match the
// portal's buttons (components/buttons.ts, D-117): `wf-press` scales a pointer press, hover colours
// apply only for a fine pointer (Tailwind's `hover:`).
const base =
  'wf-press inline-flex min-h-target select-none items-center justify-center gap-2 rounded-md px-5 font-medium disabled:opacity-55 aria-disabled:opacity-55';

export const primaryAction = `${base} bg-accent text-on-accent shadow-1 hover:bg-accent-hover`;
export const secondaryAction = `${base} border border-line bg-canvas text-fg shadow-1 hover:border-line-strong hover:bg-surface`;
export const linkButton = 'min-h-target rounded-sm text-fg-accent underline decoration-fg-accent/40 underline-offset-[0.2em] hover:decoration-fg-accent';
export const textInput =
  'min-h-target w-full rounded-md border border-line-strong bg-canvas px-3 text-fg shadow-1 placeholder:text-fg-muted hover:border-fg-muted focus:border-accent aria-[invalid=true]:border-danger';
