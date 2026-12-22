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
