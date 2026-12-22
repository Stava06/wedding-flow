import { useEffect, useId, useRef, type ReactNode } from 'react';
import { useI18n } from '../../../i18n/I18nProvider';
import { CheckIcon } from '../../../shell/icons';

/** A `focusKey` for a step the flow isn't at. */
export const AWAY = 'away';

export type StepState = 'current' | 'done' | 'upcoming';

/**
 * One numbered step of the AI seating assistant (UX.md §6.10a): an `<li>` of the page's ordered
 * steps, `aria-current="step"` on the current one, a number badge (a check mark once done, with
 * "done" for screen readers), and the step's `<h2>`. The current step has the accent border, so it
 * isn't marked by colour alone. When `focusKey` changes, focus goes to the heading, unless someone
 * is typing in a field, is in a dialog, or is working in step 1.
 */
export function StepSection({
  number,
  title,
  state,
  optional = false,
  aside,
  focusKey,
  children,
}: {
  number: 1 | 2 | 3;
  title: string;
  state: StepState;
  optional?: boolean;
  /** Next to the heading: a summary or the step's toggle. */
  aside?: ReactNode;
  /**
   * Focus moves to the heading when this changes from one string to another (not on the first
   * render). `AWAY`: the flow left this step; `null`: still loading. Neither moves focus, and a
   * change from `null` doesn't either.
   */
  focusKey?: string | null;
  children?: ReactNode;
}) {
  const { t } = useI18n();
  const headingId = useId();
  const heading = useRef<HTMLHeadingElement>(null);
  const lastKey = useRef(focusKey);
  useEffect(() => {
    if (focusKey === lastKey.current) return;
    const before = lastKey.current;
    lastKey.current = focusKey;
    if (before === null || focusKey === null || focusKey === AWAY) return;
    const active = document.activeElement;
    const busy =
      active instanceof HTMLInputElement || active instanceof HTMLTextAreaElement || (active?.closest('[role="dialog"], [role="alertdialog"], [data-step="1"]') ?? null) !== null;
    if (!busy) heading.current?.focus();
  }, [focusKey]);
  const current = state === 'current';
  return (
    <li
      aria-current={current ? 'step' : undefined}
      data-step={number}
      data-state={state}
      className={`flex min-w-0 flex-col gap-3 rounded-lg border bg-canvas p-4 sm:gap-4 sm:p-6 ${current ? 'border-accent shadow-2' : 'border-line-subtle shadow-1'}`}
    >
      <section aria-labelledby={headingId} className="flex min-w-0 flex-col gap-3 sm:gap-4">
        <div className="flex flex-wrap items-center gap-3">
          <span
            aria-hidden="true"
            className={`inline-flex size-8 shrink-0 items-center justify-center rounded-full text-sm font-semibold ${
              current ? 'bg-accent text-on-accent' : state === 'done' ? 'bg-success-subtle text-success-fg' : 'border border-line-strong text-fg-muted'
            }`}
          >
            {state === 'done' ? <CheckIcon /> : number}
          </span>
          <h2 ref={heading} id={headingId} tabIndex={-1} className="min-w-0 flex-1 text-lg font-semibold">
            <span className="sr-only">{t('seatingAi.step.number', { number })} </span>
            {title}
            {optional && <span className="ms-2 text-sm font-medium text-fg-muted">{t('seatingAi.step.optional')}</span>}
            {state === 'done' && <span className="sr-only"> {t('seatingAi.step.done')}</span>}
          </h2>
          {aside}
        </div>
        {children}
      </section>
    </li>
  );
}
