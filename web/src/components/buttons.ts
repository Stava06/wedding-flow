// Button styles on the design tokens (DESIGN_TOKENS §1.2, D-117). React Aria marks state with data-*
// attributes; `aria-disabled` buttons stay focusable (ACCESSIBILITY_AND_I18N §2.1).
// `wf-press` (styles/motion.css) scales a pointer press to 0.97; a key press doesn't animate.
// Hover colours change instantly and only for a fine pointer (React Aria's `data-hovered` and
// Tailwind's `hover:` both ignore touch).
const base =
  'wf-press inline-flex min-h-control select-none items-center justify-center gap-2 rounded-md px-4 font-medium data-disabled:opacity-55 aria-disabled:opacity-55';

/** The one main action of a view. */
export const primaryButton = `${base} bg-accent text-on-accent shadow-1 data-hovered:bg-accent-hover data-pressed:bg-accent-hover`;
/** Every other action: a quiet raised surface; the text, not the border, identifies it. */
export const secondaryButton = `${base} border border-line bg-canvas text-fg shadow-1 data-hovered:border-line-strong data-hovered:bg-surface data-pressed:bg-surface`;
export const dangerButton = `${base} bg-danger text-on-danger shadow-1`;
/** Toolbar and icon actions without a surface of their own. */
export const ghostButton = `${base} text-fg data-hovered:bg-surface data-pressed:bg-sunken`;
/** A square icon-only button (the accessible name comes from `aria-label`). */
export const iconButton =
  'wf-press inline-flex size-control shrink-0 items-center justify-center rounded-md text-fg-muted data-hovered:bg-surface data-hovered:text-fg data-pressed:bg-sunken';
/** Small inline action in a list row. */
export const rowButton =
  'wf-press inline-flex min-h-target-row select-none items-center justify-center gap-1 rounded-md border border-line bg-canvas px-3 text-sm text-fg data-hovered:border-line-strong data-hovered:bg-surface data-pressed:bg-surface data-disabled:opacity-55';
export const linkClass =
  'rounded-sm text-fg-accent underline decoration-fg-accent/40 underline-offset-[0.2em] hover:decoration-fg-accent';
export const primaryLink = `${base} bg-accent text-on-accent shadow-1 hover:bg-accent-hover`;
export const secondaryLink = `${base} border border-line bg-canvas text-fg-accent shadow-1 hover:border-line-strong hover:bg-surface`;

/** A segmented control (React Aria ToggleButtonGroup with ToggleButtons): one track, the selected segment raised. */
export const segmentedGroup = 'inline-flex gap-1 rounded-md bg-sunken p-1';
export const segmentedItem =
  'wf-press inline-flex min-h-target-row select-none items-center justify-center gap-1 rounded-sm px-3 text-sm font-medium text-fg-muted data-hovered:text-fg data-selected:bg-canvas data-selected:text-fg data-selected:shadow-1';

// Design part B: quieter list-toolbar controls.
/** A link that looks like `ghostButton` (a list's data action, e.g. Import CSV). */
export const ghostLink = `${base} text-fg hover:bg-surface`;
/** A small pill for a quick filter or a toggle in a toolbar (a "Seated but not answered" shortcut). */
export const chipButton =
  'wf-press inline-flex min-h-control select-none items-center justify-center gap-1 rounded-full border border-line bg-canvas px-4 text-sm text-fg data-hovered:border-line-strong data-hovered:bg-surface data-pressed:bg-surface data-disabled:opacity-55';
