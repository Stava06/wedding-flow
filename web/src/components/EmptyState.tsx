import type { ReactNode } from 'react';

/**
 * The empty-state pattern (UX.md §4): a quiet icon, one line that says what's missing, one that says
 * what to do, and the action that does it. Not a live region: the page heading already announced it.
 */
export function EmptyState({ icon, title, children, action }: { icon?: ReactNode; title: string; children?: ReactNode; action?: ReactNode }) {
  return (
    <div className="flex flex-col items-center gap-3 rounded-lg border border-dashed border-line px-6 py-10 text-center">
      {icon !== undefined && (
        <span aria-hidden="true" className="inline-flex size-12 items-center justify-center rounded-full bg-selected text-fg-accent">
          {icon}
        </span>
      )}
      <p className="text-lg font-medium text-balance">{title}</p>
      {children !== undefined && <div className="max-w-measure text-fg-muted text-pretty">{children}</div>}
      {action !== undefined && <div className="pt-1">{action}</div>}
    </div>
  );
}
