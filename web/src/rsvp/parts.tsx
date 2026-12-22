// Pieces shared by the RSVP page's states and its form.
import { useEffect, useState, type ReactNode } from 'react';
import type { RsvpPage } from '../api/generated/model';
import { formatLocalDate } from '../i18n/format';
import { useRsvpI18n } from './i18n';
import { primaryAction, secondaryAction } from './styles';

/** 429 without a usable `Retry-After`: "wait a minute" (PROBLEM_TYPES `rate-limited`). */
export const DEFAULT_RETRY_SECONDS = 60;

export function Message({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="flex flex-col gap-4 rounded-lg border border-line-subtle bg-canvas p-5 shadow-2" aria-labelledby="rsvp-message">
      <h1 id="rsvp-message" className="font-display text-2xl font-medium tracking-tight">
        {title}
      </h1>
      {children}
    </section>
  );
}


/** 429: "Too many attempts" with the `Retry-After` countdown, then "Try again". */
export function RateLimited({ seconds, onRetry, inline = false }: { seconds: number; onRetry: () => void; inline?: boolean }) {
  const { t } = useRsvpI18n();
  const left = useCountdown(seconds);
  const content = (
    <>
      <p role="alert">{t('rsvp.rateLimited')}</p>
      {left > 0 ? (
        <p className="text-fg-muted">{t('rsvp.rateLimitedWait', { seconds: left })}</p>
      ) : (
        <div>
          <button type="button" className={inline ? secondaryAction : primaryAction} onClick={onRetry}>
            {t('rsvp.tryAgain')}
          </button>
        </div>
      )}
    </>
  );
  return inline ? <div className="flex flex-col gap-2">{content}</div> : <Message title={t('rsvp.rateLimitedTitle')}>{content}</Message>;
}

function useCountdown(seconds: number): number {
  const [left, setLeft] = useState(seconds);
  useEffect(() => {
    if (left <= 0) return;
    const timer = setTimeout(() => {
      setLeft((value) => value - 1);
    }, 1000);
    return () => {
      clearTimeout(timer);
    };
  }, [left]);
  return left;
}


export function useDeadline(page: RsvpPage): string | undefined {
  const { locale } = useRsvpI18n();
  return page.deadline === null ? undefined : formatLocalDate(locale, page.deadline, 'full');
}
