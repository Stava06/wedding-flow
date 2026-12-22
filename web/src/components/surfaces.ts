// Shared surface styles on the design tokens (DESIGN_TOKENS §4–§5, D-117), so every page draws
// cards, overlays, menus, badges and tabs the same way. Motion for the overlays and menus comes
// from styles/motion.css (React Aria's data-entering / data-exiting), not from these classes.

/** The dimmed layer behind a modal dialog. */
export const overlayClass = 'wf-overlay fixed inset-0 z-(--wf-z-dialog) flex items-center justify-center bg-backdrop p-4';
/** The modal dialog's panel; add a max width (`max-w-narrow` or `max-w-content`). */
export const modalClass = 'max-h-[90dvh] w-full overflow-auto rounded-lg border border-line-subtle bg-canvas p-6 shadow-3 outline-none';

/** A popover or menu panel; it grows from its trigger (motion.css). */
export const popoverClass = 'z-(--wf-z-popover) min-w-sidebar max-w-[calc(100vw-2rem)] rounded-lg border border-line-subtle bg-canvas p-1 shadow-2 outline-none';
/** A menu or list box item: hover and keyboard focus share one quiet highlight. */
export const menuItemClass =
  'group flex min-h-target-min cursor-default items-center gap-2 rounded-sm px-3 py-2 text-sm text-fg outline-none data-focused:bg-surface data-focus-visible:outline-2 data-focus-visible:outline-solid data-focus-visible:-outline-offset-2 data-focus-visible:outline-focus data-selected:font-medium data-selected:text-fg-accent data-disabled:opacity-55';
/** The check mark at the end of a selected menu item (the item needs `menuItemClass`, which is a `group`). */
export const menuCheckClass = 'ms-auto hidden text-fg-accent group-data-selected:inline-flex';
export const menuHeaderClass = 'px-3 pb-1 pt-2 text-xs font-medium text-fg-muted';
export const menuSeparatorClass = 'mx-2 my-1 border-t border-line-subtle';

/** A card: a raised white panel on the linen page. */
export const cardClass = 'rounded-lg border border-line-subtle bg-canvas shadow-1';
/** A quieter panel inside a page or card (filters, side panels). */
export const panelClass = 'rounded-lg bg-surface';

/** Badges: text and an icon, never colour alone (WCAG 1.4.1). */
const badgeBase = 'inline-flex items-center gap-1 rounded-full px-2 text-xs/[1.5rem] font-medium whitespace-nowrap';
export const badgeClass = {
  neutral: `${badgeBase} bg-surface text-fg-muted`,
  accent: `${badgeBase} bg-selected text-fg-accent`,
  success: `${badgeBase} bg-success-subtle text-success-fg`,
  warning: `${badgeBase} bg-warning-subtle text-warning-fg`,
  danger: `${badgeBase} bg-danger-subtle text-danger-fg`,
  info: `${badgeBase} bg-info-subtle text-info-fg`,
  readonly: `${badgeBase} bg-readonly-bg text-readonly-fg`,
} as const;

/** A chip: a removable or selectable token (a tag, a filter). */
export const chipClass =
  'inline-flex min-h-target-min items-center gap-1 rounded-full border border-line bg-canvas px-3 text-sm text-fg data-selected:border-accent data-selected:bg-selected data-selected:text-fg-accent';

/** Tabs (React Aria Tabs): an underline that marks the selected tab. */
export const tabListClass = 'flex gap-1 overflow-x-auto border-b border-line-subtle';
export const tabClass =
  '-mb-px min-h-target cursor-default rounded-t-sm border-b-2 border-transparent px-4 py-2 font-medium text-fg-muted data-focus-visible:-outline-offset-2 data-hovered:text-fg data-selected:border-accent data-selected:text-fg';

// Design part B: page sections, toolbars and data tables, so every signed-in page draws them the same way.

/** A titled section of a page, on its own card (a household's details, members, invitation). */
export const sectionCardClass = `${cardClass} flex flex-col gap-4 p-4 sm:p-6`;
/** The `<h2>` of a page section. */
export const sectionTitleClass = 'text-lg font-semibold text-balance';
/** The one-line description under a section title. */
export const sectionHelpClass = 'max-w-measure text-sm text-fg-muted text-pretty';

/** A toolbar row above a list: search and filters at the start, list actions at the end. */
export const toolbarClass = 'flex flex-wrap items-center gap-2';

/** A data table inside a card: quiet header, hairline rows, comfortable cells. */
export const tableWrapClass = `${cardClass} relative overflow-x-auto`;
export const tableClass = 'w-full border-collapse text-start';
export const tableHeadRowClass = 'border-b border-line text-start text-xs font-medium text-fg-muted';
export const tableHeadCellClass = 'h-10 px-3 text-start align-middle font-medium whitespace-nowrap first:ps-4 last:pe-4';
export const tableCellClass = 'px-3 py-2 align-middle first:ps-4 last:pe-4';

/**
 * A page's main form on its own card, at a readable width (add guest, add a family, import). On a phone
 * the card falls away and the form uses the full width: nested panels would otherwise squeeze the fields.
 */
export const formCardClass = `${cardClass} flex w-full max-w-[42rem] flex-col gap-6 p-6 max-sm:border-0 max-sm:bg-transparent max-sm:p-0 max-sm:shadow-none`;
