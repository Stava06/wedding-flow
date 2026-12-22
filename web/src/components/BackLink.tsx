import type { ReactNode } from 'react';
import { Link } from 'react-router';
import { ChevronStartIcon } from '../shell/icons';

/**
 * The quiet way back above a page title (design part B; UX.md §3): a start-pointing chevron and the
 * link text, muted until hovered. The chevron mirrors in RTL; the accessible name is the text alone.
 */
export const backLinkClass =
  'inline-flex min-h-target-min items-center gap-1 self-start rounded-sm text-sm font-medium text-fg-muted hover:text-fg';

export function BackLink({ to, children }: { to: string; children: ReactNode }) {
  return (
    <Link to={to} className={backLinkClass}>
      <ChevronStartIcon />
      {children}
    </Link>
  );
}

/** The breadcrumb trail's classes, shared by the guests and settings breadcrumbs. */
export const breadcrumbListClass = 'flex flex-wrap items-center gap-x-2 gap-y-1 text-sm text-fg-muted';
export const breadcrumbLinkClass = 'rounded-sm font-medium text-fg-muted underline decoration-transparent underline-offset-[0.2em] hover:text-fg hover:decoration-fg-muted';
