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

/** A member's or plus-one's card: a raised warm-white panel on the linen page; its legend sits inside (`float`). */
export const answerCard = 'flex min-w-0 flex-col gap-4 rounded-lg border border-line-subtle bg-canvas p-5 shadow-1';
export const answerLegend = 'float-start mb-1 w-full font-display text-xl font-medium tracking-tight';
/** A choice tile around a native radio (Yes / No, a meal): the whole tile is the target. */
export const choiceTile =
  'wf-press flex min-h-target flex-1 cursor-pointer select-none items-center gap-3 rounded-md border border-line bg-canvas px-4 shadow-1 hover:border-line-strong has-checked:border-accent has-checked:bg-selected has-checked:font-medium has-checked:text-fg-accent';
