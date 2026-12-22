// The public RSVP page (`/rsvp#<token>`, UX.md §6.15, §6.17, flow §10.4; RSVP-1…10). Mobile-first:
// one column, 44 px targets, `font.size.lg` body. No account, no portal chrome.
import { useEffect, useRef, useState, type ReactNode } from 'react';
import type { RsvpPage, RsvpWedding } from '../api/generated/model';
import { ApiProblemError } from '../api/http/problem';
import { formatLocalDate } from '../i18n/format';
import { getRsvp } from './api';
import { RSVP_LOCALE_LABELS, RSVP_LOCALES, RsvpI18nProvider, useRsvpI18n } from './i18n';
import { DEFAULT_RETRY_SECONDS, Message, RateLimited, useDeadline } from './parts';
import { RsvpForm } from './RsvpForm';
import type { RsvpToken } from './token';
import { linkButton, primaryAction, secondaryAction } from './styles';
import { CalendarIcon, RingsMark } from '../shell/icons';

type Load =
  | { kind: 'loading' }
  | { kind: 'page'; page: RsvpPage }
  /** 404 `invalid-invitation` (every cause identical, RSVP-7), or a malformed fragment (no request). */
  | { kind: 'invalid' }
  /** No token in this page's memory: a reload, or `/rsvp` opened without a link. */
  | { kind: 'noToken' }
  /** 429 (P1–P4): wait out `Retry-After`. */
  | { kind: 'rateLimited'; seconds: number }
  /** Network error or 5xx: "Try again". */
  | { kind: 'failed' };

function failure(error: unknown): Load {
  if (error instanceof ApiProblemError && error.status === 404) return { kind: 'invalid' };
  if (error instanceof ApiProblemError && error.status === 429) return { kind: 'rateLimited', seconds: error.retryAfterSeconds ?? DEFAULT_RETRY_SECONDS };
  return { kind: 'failed' };
}

function initialLoad(token: RsvpToken): Load {
  if (token.kind === 'token') return { kind: 'loading' };
  return token.kind === 'malformed' ? { kind: 'invalid' } : { kind: 'noToken' };
}

export function RsvpApp({ token }: { token: RsvpToken }) {
  const [load, setLoad] = useState<Load>(() => initialLoad(token));
  const [attempt, setAttempt] = useState(0);
  // One GET per attempt (StrictMode runs effects twice in development; each GET counts toward P3).
  const fetched = useRef(-1);
  const [revealed, setRevealed] = useState(false);

  useEffect(() => {
    if (token.kind !== 'token' || fetched.current === attempt) return;
    fetched.current = attempt;
    getRsvp(token.token).then(
      (page) => {
        setLoad({ kind: 'page', page });
      },
      (error: unknown) => {
        setLoad(failure(error));
      },
    );
  }, [token, attempt]);

  const retry = () => {
    setLoad({ kind: 'loading' });
    setAttempt((n) => n + 1);
  };

  const weddingLocale = load.kind === 'page' ? load.page.wedding.locale : undefined;
  return (
    <RsvpI18nProvider weddingLocale={weddingLocale}>
      {({ ready, settled }) =>
        // Until the page is first shown, wait for the wedding's own language (no flash of another
        // one). Afterwards a language switch keeps the current text until the new catalog arrives.
        !ready || (!settled && !revealed) ? (
          <div aria-busy="true" className="min-h-dvh bg-app" />
        ) : (
          <RsvpShell
            load={load}
            token={token.kind === 'token' ? token.token : ''}
            onLoad={setLoad}
            onRetry={retry}
            onShown={() => {
              setRevealed(true);
            }}
          />
        )
      }
    </RsvpI18nProvider>
  );
}

/** "Dana & Alex" (or one name). */
function useCoupleNames(wedding: RsvpWedding | undefined): string | undefined {
  const { t } = useRsvpI18n();
  if (wedding === undefined) return undefined;
  return wedding.partner2Name === null || wedding.partner2Name === ''
    ? wedding.partner1Name
    : t('rsvp.couple', { partner1: wedding.partner1Name, partner2: wedding.partner2Name });
}

function RsvpShell({
  load,
  token,
  onLoad,
  onRetry,
  onShown,
}: {
  load: Load;
  token: string;
  onLoad: (load: Load) => void;
  onRetry: () => void;
  onShown: () => void;
}) {
  const { t } = useRsvpI18n();
  const wedding = load.kind === 'page' ? load.page.wedding : undefined;
  const couple = useCoupleNames(wedding);

  useEffect(() => {
    if (load.kind !== 'loading') onShown();
  }, [load.kind, onShown]);

  // ACCESSIBILITY_AND_I18N §1: the RSVP page's title is the wedding name only.
  useEffect(() => {
    document.title = wedding?.displayName ?? t('rsvp.title');
  }, [wedding?.displayName, t]);

  let body: ReactNode;
  switch (load.kind) {
    case 'loading':
      body = (
        <p aria-busy="true" className="text-fg-muted">
          {t('rsvp.loading')}
        </p>
      );
      break;
    case 'invalid':
      body = <InvalidLink />;
      break;
    case 'noToken':
      body = (
        <Message title={t('rsvp.noToken.title')}>
          <p>{t('rsvp.noToken.body')}</p>
        </Message>
      );
      break;
    case 'rateLimited':
      body = <RateLimited seconds={load.seconds} onRetry={onRetry} />;
      break;
    case 'failed':
      body = (
        <Message title={t('rsvp.failed.title')}>
          <p>{t('rsvp.failed.body')}</p>
          <div>
            <button type="button" className={primaryAction} onClick={onRetry}>
              {t('rsvp.tryAgain')}
            </button>
          </div>
        </Message>
      );
      break;
    case 'page':
      body = (
        <>
          <EventDetails page={load.page} />
          <RsvpForm
            page={load.page}
            token={token}
            onPage={(page) => {
              onLoad({ kind: 'page', page });
            }}
            onInvalid={() => {
              onLoad({ kind: 'invalid' });
            }}
          />
        </>
      );
      break;
  }

  return (
    <div className="flex min-h-dvh flex-col bg-app text-lg text-fg">
      <a
        href="#rsvp-main"
        className="sr-only focus:not-sr-only focus:absolute focus:start-2 focus:top-2 focus:z-50 focus:rounded-md focus:bg-canvas focus:p-2"
      >
        {t('rsvp.skipToContent')}
      </a>
      <header className="px-4 pb-2 pt-[max(0.75rem,env(safe-area-inset-top))]">
        <div className="mx-auto flex max-w-narrow flex-wrap items-center justify-between gap-3">
          <p className="flex min-w-0 items-center gap-2 font-display text-lg font-medium tracking-tight">
            <span aria-hidden="true" className="inline-flex text-fg-accent">
              <RingsMark />
            </span>
            {couple === undefined ? t('rsvp.appName') : <bdi className="truncate">{couple}</bdi>}
          </p>
          <LanguageToggle />
        </div>
      </header>
      <main id="rsvp-main" tabIndex={-1} className="wf-enter mx-auto flex w-full max-w-narrow flex-1 flex-col gap-6 px-4 pb-6 pt-2 outline-none">
        {body}
      </main>
      {couple !== undefined && <Footer couple={couple} />}
    </div>
  );
}

/** UX.md §6.17: one text for every cause; no wedding name, no retry (it charges P2), no traceId. */
function InvalidLink() {
  const { t } = useRsvpI18n();
  return (
    <Message title={t('rsvp.invalid.title')}>
      <p>{t('rsvp.invalid.body')}</p>
    </Message>
  );
}

/** The guest's language toggle (RSVP-10): each language in its own language, with its `lang`. */
function LanguageToggle() {
  const { t, locale, setOverride } = useRsvpI18n();
  return (
    <div role="group" aria-label={t('rsvp.language')} className="flex gap-1 rounded-md bg-sunken p-1">
      {RSVP_LOCALES.map((option) => (
        <button
          key={option}
          type="button"
          lang={option}
          aria-pressed={locale === option}
          className="wf-press min-h-target-row rounded-sm px-3 text-md text-fg-muted hover:text-fg aria-pressed:bg-canvas aria-pressed:font-medium aria-pressed:text-fg aria-pressed:shadow-1"
          onClick={() => {
            setOverride(option);
          }}
        >
          {RSVP_LOCALE_LABELS[option]}
        </button>
      ))}
    </div>
  );
}

/** A `HH:mm` wedding-local time, formatted for the locale without any zone conversion (§4.4). */
function formatLocalTime(locale: string, value: string): string {
  const [hours = 0, minutes = 0] = value.split(':').map(Number);
  return new Intl.DateTimeFormat(locale, { hour: 'numeric', minute: '2-digit', timeZone: 'UTC' }).format(new Date(Date.UTC(2000, 0, 1, hours, minutes)));
}

/** The zone's localized generic name ("Western European Time"), only when it isn't the viewer's own. */
function zoneLabel(locale: string, timeZone: string): string | undefined {
  try {
    if (Intl.DateTimeFormat().resolvedOptions().timeZone === timeZone) return undefined;
    return new Intl.DateTimeFormat(locale, { timeZone, timeZoneName: 'longGeneric' })
      .formatToParts(new Date())
      .find((part) => part.type === 'timeZoneName')?.value;
  } catch {
    return undefined;
  }
}

/** The event block: name, when (in the wedding's zone, named), where, the couple's message, the deadline. */
function EventDetails({ page }: { page: RsvpPage }) {
  const { t, locale } = useRsvpI18n();
  const { wedding } = page;
  const date = formatLocalDate(locale, wedding.eventDate, 'full');
  const time = wedding.startTime === null ? undefined : formatLocalTime(locale, wedding.startTime);
  const zone = time === undefined ? undefined : zoneLabel(locale, wedding.timeZone);
  const deadline = useDeadline(page);
  const [copied, setCopied] = useState<'copied' | 'failed'>();

  const copyAddress = async (address: string) => {
    try {
      await navigator.clipboard.writeText(address);
      setCopied('copied');
    } catch {
      setCopied('failed');
    }
  };

  return (
    // The invitation itself: a raised card on the linen page, centred like a printed card, the couple's
    // names in the display face (D-117).
    <section aria-labelledby="rsvp-event" className="flex flex-col items-center gap-4 rounded-lg border border-line-subtle bg-canvas px-5 py-8 text-center shadow-2">
      <span aria-hidden="true" className="inline-flex size-12 items-center justify-center rounded-full bg-selected text-fg-accent">
        <RingsMark />
      </span>
      <h1 id="rsvp-event" className="font-display text-[2.5rem]/[1.15] font-medium tracking-tight text-balance">
        <bdi>{wedding.displayName}</bdi>
      </h1>
      <span aria-hidden="true" className="h-px w-16 bg-line" />
      <p className="text-fg">
        {time === undefined
          ? date
          : zone === undefined
            ? t('rsvp.event.dateTime', { date, time })
            : t('rsvp.event.dateTimeZone', { date, time, zone })}
      </p>
      {(wedding.venueName !== null || wedding.venueAddress !== null) && (
        <div className="flex flex-col items-center gap-1">
          {wedding.venueName !== null && <p className="font-medium" dir="auto">{wedding.venueName}</p>}
          {wedding.venueAddress !== null && (
            <>
              <p className="whitespace-pre-line text-fg-muted" dir="auto">
                {wedding.venueAddress}
              </p>
              <div className="flex flex-col items-center gap-1 pt-2">
                <button
                  type="button"
                  className={secondaryAction}
                  onClick={() => {
                    void copyAddress(wedding.venueAddress ?? '');
                  }}
                >
                  {t('rsvp.event.copyAddress')}
                </button>
                <span role="status" className="text-md text-fg-muted">
                  {copied === 'copied' ? t('rsvp.event.addressCopied') : copied === 'failed' ? t('rsvp.event.copyFailed') : ''}
                </span>
              </div>
            </>
          )}
        </div>
      )}
      {wedding.invitationMessage !== null && wedding.invitationMessage !== '' && (
        // Escaped plain text (React text node), line breaks kept (UX.md §6.15; TM-I6).
        <p className="w-full whitespace-pre-line rounded-md bg-surface px-4 py-3 font-display text-lg" dir="auto">
          {wedding.invitationMessage}
        </p>
      )}
      {deadline !== undefined && !page.closed && (
        <p className="flex items-center gap-2 rounded-md bg-selected px-3 py-2 text-md font-medium text-fg-accent text-balance">
          <CalendarIcon />
          {t('rsvp.deadline', { date: deadline })}
        </p>
      )}
    </section>
  );
}

/** PRV-6 privacy notice and the consistent-help line (3.2.6), the same on every state of the page. */
function Footer({ couple }: { couple: string }) {
  const { t, rich } = useRsvpI18n();
  const dialog = useRef<HTMLDialogElement>(null);
  const open = () => {
    const element = dialog.current;
    if (element === null) return;
    if (typeof element.showModal === 'function') element.showModal();
    else element.setAttribute('open', '');
  };
  const close = () => {
    const element = dialog.current;
    if (element === null) return;
    if (typeof element.close === 'function') element.close();
    else element.removeAttribute('open');
  };
  return (
    <footer className="px-4 pb-[max(1.5rem,env(safe-area-inset-bottom))] pt-4">
      <div className="mx-auto flex max-w-narrow flex-col items-start gap-2 border-t border-line pt-4 text-md text-fg-muted">
        <p>{rich('rsvp.footer.questions', { couple })}</p>
        <button type="button" className={linkButton} onClick={open}>
          {t('rsvp.privacy.link')}
        </button>
      </div>
      <dialog
        ref={dialog}
        aria-labelledby="rsvp-privacy-title"
        className="m-auto max-w-[min(36rem,calc(100vw-2rem))] rounded-lg border border-line-subtle bg-canvas p-6 text-fg shadow-3 backdrop:bg-backdrop"
      >
        <div className="flex flex-col gap-4">
          <h2 id="rsvp-privacy-title" className="font-display text-xl font-medium tracking-tight">
            {t('rsvp.privacy.title')}
          </h2>
          <p>{rich('rsvp.privacy.body', { couple })}</p>
          <p>{t('rsvp.privacy.retention')}</p>
          <div>
            <button type="button" className={secondaryAction} onClick={close}>
              {t('rsvp.close')}
            </button>
          </div>
        </div>
      </dialog>
    </footer>
  );
}
