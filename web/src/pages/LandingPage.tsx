import { useEffect, useRef, type ReactNode } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { useMe } from '../api/me';
import { APP_ENTRY_PATH, LOGIN_PATH } from '../api/session';
import dashboardEn from '../assets/landing/dashboard-en.jpg';
import dashboardHe from '../assets/landing/dashboard-he.jpg';
import rsvpEn from '../assets/landing/rsvp-en.jpg';
import rsvpHe from '../assets/landing/rsvp-he.jpg';
import { primaryLink, secondaryLink } from '../components/buttons';
import { cardClass } from '../components/surfaces';
import { useI18n } from '../i18n/I18nProvider';
import type { MessageKey } from '../i18n/locale';
import { useAnnounce } from '../shell/LiveRegions';
import { useIsInitialLocation } from '../shell/navigation';
import { EnvelopeIcon, GuestsIcon, TableIcon } from '../shell/icons';

/** The product screenshots, in the reader's language (synthetic data, D-117). */
const SHOTS = {
  en: { dashboard: dashboardEn, rsvp: rsvpEn },
  he: { dashboard: dashboardHe, rsvp: rsvpHe },
} as const;

const FEATURES: { icon: ReactNode; title: MessageKey; body: MessageKey }[] = [
  { icon: <GuestsIcon />, title: 'landing.guests.title', body: 'landing.guests.body' },
  { icon: <EnvelopeIcon />, title: 'landing.rsvp.title', body: 'landing.rsvp.body' },
  { icon: <TableIcon />, title: 'landing.seating.title', body: 'landing.seating.body' },
];

const QUESTIONS: [MessageKey, MessageKey][] = [
  ['landing.faq.q1', 'landing.faq.a1'],
  ['landing.faq.q2', 'landing.faq.a2'],
  ['landing.faq.q3', 'landing.faq.a3'],
];

/**
 * `/` (UX.md §6.1, D-105, D-117). Sign-in links are plain anchors: the BFF login start must be a
 * top-level navigation (API.md §A1), not a client-side route. A `getMe` probe sends signed-in users
 * to `/app` (UX.md §2.2); for everyone else it answers 401, which is expected here (no retry, no redirect).
 *
 * A light page on the app's own tokens and fonts: a hero with real product screenshots, three
 * features, three questions and a closing call to action. Only the hero rises in, once (`wf-enter`);
 * the rest of the page is still. No script, font or image comes from another origin.
 */
export function LandingPage() {
  const { t, locale } = useI18n();
  const signedIn = useMe({ retry: false }).isSuccess;
  const navigate = useNavigate();
  useEffect(() => {
    if (signedIn) void navigate(APP_ENTRY_PATH, { replace: true });
  }, [signedIn, navigate]);
  usePageTitle(t('landing.title'));
  const shots = locale.startsWith('he') ? SHOTS.he : SHOTS.en;

  return (
    <div className="flex flex-col gap-16 pb-8 sm:gap-[6rem]">
      <section aria-labelledby="landing-title" className="grid items-center gap-10 lg:grid-cols-[minmax(0,5fr)_minmax(0,7fr)] lg:gap-12">
        <div className="wf-enter flex flex-col items-start gap-5">
          <p className="rounded-full bg-selected px-3 py-1 text-sm font-medium text-fg-accent">{t('landing.eyebrow')}</p>
          <LandingTitle />
          <p className="max-w-measure text-lg text-fg-muted text-pretty">{t('landing.lead')}</p>
          <div className="flex flex-wrap gap-3 pt-1">
            <a href={LOGIN_PATH} className={`${primaryLink} min-h-target px-5`}>
              {t('landing.signIn')}
            </a>
            <a href={LOGIN_PATH} className={`${secondaryLink} min-h-target px-5`}>
              {t('landing.createAccount')}
            </a>
          </div>
        </div>
        {/* The product, as it is: the couple's dashboard, with a guest's RSVP page on a phone in front. */}
        <div className="wf-enter relative pb-10 sm:pe-10">
          <figure className="overflow-hidden rounded-lg border border-line-subtle bg-canvas shadow-3">
            <img src={shots.dashboard} width={1280} height={800} alt={t('landing.shot.dashboard')} decoding="async" className="block h-auto w-full" />
          </figure>
          <figure className="absolute bottom-0 end-0 w-[34%] max-w-[13rem] overflow-hidden rounded-[1.25rem] border-4 border-fg bg-canvas shadow-3 sm:w-[30%]">
            <img src={shots.rsvp} width={390} height={800} alt={t('landing.shot.rsvp')} decoding="async" className="block h-auto w-full" />
          </figure>
        </div>
      </section>

      <section aria-labelledby="landing-features">
        <h2 id="landing-features" className="sr-only">
          {t('landing.features')}
        </h2>
        <ul className="grid gap-4 md:grid-cols-3">
          {FEATURES.map((feature) => (
            <li key={feature.title} className={`${cardClass} flex flex-col gap-3 p-6`}>
              <span aria-hidden="true" className="inline-flex size-10 items-center justify-center rounded-full bg-selected text-fg-accent">
                {feature.icon}
              </span>
              <h3 className="font-display text-xl font-medium tracking-tight text-balance">{t(feature.title)}</h3>
              <p className="text-fg-muted text-pretty">{t(feature.body)}</p>
            </li>
          ))}
        </ul>
      </section>

      <section aria-labelledby="landing-faq" className="grid gap-6 lg:grid-cols-[minmax(0,1fr)_minmax(0,2fr)]">
        <h2 id="landing-faq" className="font-display text-2xl font-medium tracking-tight">
          {t('landing.faq.title')}
        </h2>
        <dl className="flex flex-col">
          {QUESTIONS.map(([question, answer]) => (
            <div key={question} className="flex flex-col gap-1 border-t border-line py-4 first:border-t-0 first:pt-0">
              <dt className="font-medium">{t(question)}</dt>
              <dd className="text-fg-muted text-pretty">{t(answer)}</dd>
            </div>
          ))}
        </dl>
      </section>

      <section aria-labelledby="landing-closing" className="flex flex-col items-center gap-4 rounded-lg bg-selected px-6 py-12 text-center">
        <h2 id="landing-closing" className="font-display text-2xl font-medium tracking-tight text-balance">
          {t('landing.closing.title')}
        </h2>
        <p className="max-w-measure text-fg-muted text-pretty">{t('landing.closing.body')}</p>
        <a href={LOGIN_PATH} className={`${primaryLink} min-h-target px-5`}>
          {t('landing.createAccount')}
        </a>
      </section>
    </div>
  );
}

/** The page's `<h1>`: takes focus and is announced after a client-side navigation, like `Page`'s. */
function LandingTitle() {
  const { t } = useI18n();
  const heading = useRef<HTMLHeadingElement>(null);
  const announce = useAnnounce();
  const isInitial = useIsInitialLocation();
  const { pathname } = useLocation();
  useEffect(() => {
    if (isInitial) return;
    heading.current?.focus();
    announce(t('landing.title'));
    // Only a path change is a navigation.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pathname]);
  return (
    <h1 id="landing-title" ref={heading} tabIndex={-1} className="font-display text-[2.5rem]/[1.1] font-medium tracking-tight text-balance sm:text-[3.25rem]/[1.05]">
      {t('landing.title')}
    </h1>
  );
}

/** `document.title` (2.4.2), as `Page` sets it. */
function usePageTitle(title: string) {
  const { t } = useI18n();
  useEffect(() => {
    document.title = t('document.title', { page: title });
  }, [t, title]);
}
