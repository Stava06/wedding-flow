/**
 * Skeleton loading (UX.md §4): grey blocks in the shape of the content that is coming, hidden from
 * assistive technology (the caller sets `aria-busy` and says "Loading…" in text). The pulse is
 * slow and stops under reduced motion (styles/motion.css).
 */
export function Skeleton({ lines = 3 }: { lines?: number }) {
  return (
    <div aria-hidden="true" className="flex flex-col gap-3">
      <div className="wf-skeleton h-8 w-1/3" />
      {Array.from({ length: lines }, (_, index) => (
        <div key={index} className={`wf-skeleton h-5 ${index === lines - 1 ? 'w-2/3' : 'w-full'}`} />
      ))}
    </div>
  );
}

/**
 * A table's skeleton (design part B): a header bar and `rows` rows at the real row height, so the
 * table that replaces it doesn't move the page. Same rules as `Skeleton`: hidden from assistive
 * technology, the caller says "Loading…" in text.
 */
export function TableSkeleton({ rows = 5 }: { rows?: number }) {
  return (
    <div aria-hidden="true" className="flex flex-col overflow-hidden rounded-lg border border-line-subtle bg-canvas shadow-1">
      <div className="flex h-10 items-center gap-6 border-b border-line px-4">
        <div className="wf-skeleton h-3 w-1/5" />
        <div className="wf-skeleton h-3 w-1/6" />
        <div className="wf-skeleton h-3 w-1/12" />
      </div>
      {Array.from({ length: rows }, (_, index) => (
        <div key={index} className="flex h-12 items-center gap-6 border-b border-line-subtle px-4 last:border-b-0">
          <div className={`wf-skeleton h-4 ${index % 3 === 0 ? 'w-1/4' : index % 3 === 1 ? 'w-1/5' : 'w-1/3'}`} />
          <div className="wf-skeleton h-4 w-1/6" />
          <div className="wf-skeleton h-4 w-1/12" />
        </div>
      ))}
    </div>
  );
}
