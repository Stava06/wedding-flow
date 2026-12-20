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
          <div aria-busy="true" className="min-h-dvh bg-canvas" />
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
    <div className="flex min-h-dvh flex-col bg-canvas text-lg text-fg">
      <a
        href="#rsvp-main"
        className="sr-only focus:not-sr-only focus:absolute focus:start-2 focus:top-2 focus:z-50 focus:rounded-md focus:bg-canvas focus:p-2"
      >
        {t('rsvp.skipToContent')}
      </a>
      <header className="border-b border-line-subtle px-4 py-3">
        <div className="mx-auto flex max-w-narrow flex-wrap items-center justify-between gap-3">
          <p className="text-xl font-semibold">{couple === undefined ? t('rsvp.appName') : <bdi>{couple}</bdi>}</p>
          <LanguageToggle />
        </div>
      </header>
      <main id="rsvp-main" tabIndex={-1} className="mx-auto flex w-full max-w-narrow flex-1 flex-col gap-6 p-4 outline-none">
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
    <div role="group" aria-label={t('rsvp.language')} className="flex gap-1">
      {RSVP_LOCALES.map((option) => (
        <button
          key={option}
          type="button"
          lang={option}
          aria-pressed={locale === option}
          className="min-h-target rounded-md border border-line-strong px-3 text-base aria-pressed:bg-selected aria-pressed:font-semibold"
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
    <section aria-labelledby="rsvp-event" className="flex flex-col gap-3">
      <h1 id="rsvp-event" className="text-3xl font-semibold">
        <bdi>{wedding.displayName}</bdi>
      </h1>
      <p>
        {time === undefined
          ? date
          : zone === undefined
            ? t('rsvp.event.dateTime', { date, time })
            : t('rsvp.event.dateTimeZone', { date, time, zone })}
      </p>
      {(wedding.venueName !== null || wedding.venueAddress !== null) && (
        <div className="flex flex-col gap-1">
          {wedding.venueName !== null && <p className="font-medium" dir="auto">{wedding.venueName}</p>}
          {wedding.venueAddress !== null && (
            <>
              <p className="whitespace-pre-line" dir="auto">
                {wedding.venueAddress}
              </p>
              <div className="flex flex-wrap items-center gap-3">
                <button
                  type="button"
                  className={secondaryAction}
                  onClick={() => {
                    void copyAddress(wedding.venueAddress ?? '');
                  }}
                >
                  {t('rsvp.event.copyAddress')}
                </button>
                <span role="status" className="text-base text-fg-muted">
                  {copied === 'copied' ? t('rsvp.event.addressCopied') : copied === 'failed' ? t('rsvp.event.copyFailed') : ''}
                </span>
              </div>
            </>
          )}
        </div>
      )}
      {wedding.invitationMessage !== null && wedding.invitationMessage !== '' && (
        // Escaped plain text (React text node), line breaks kept (UX.md §6.15; TM-I6).
        <p className="whitespace-pre-line rounded-lg bg-surface p-4" dir="auto">
          {wedding.invitationMessage}
        </p>
      )}
      {deadline !== undefined && !page.closed && <p className="font-semibold">{t('rsvp.deadline', { date: deadline })}</p>}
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
    <footer className="border-t border-line-subtle px-4 py-4">
      <div className="mx-auto flex max-w-narrow flex-col items-start gap-2 text-base">
        <p>{rich('rsvp.footer.questions', { couple })}</p>
        <button type="button" className={linkButton} onClick={open}>
          {t('rsvp.privacy.link')}
        </button>
      </div>
      <dialog
        ref={dialog}
        aria-labelledby="rsvp-privacy-title"
        className="m-auto max-w-narrow rounded-lg bg-canvas p-6 text-fg shadow-3 backdrop:bg-sunken/80"
      >
        <div className="flex flex-col gap-4">
          <h2 id="rsvp-privacy-title" className="text-xl font-semibold">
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
