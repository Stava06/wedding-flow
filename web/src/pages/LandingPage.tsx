import { useEffect, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { useMe } from '../api/me';
import { APP_ENTRY_PATH, LOGIN_PATH } from '../api/session';
import assistantEn from '../assets/landing/assistant-en.jpg';
import assistantHe from '../assets/landing/assistant-he.jpg';
import dashboardEn from '../assets/landing/dashboard-en.jpg';
import dashboardHe from '../assets/landing/dashboard-he.jpg';
import floormapEn from '../assets/landing/floormap-en.jpg';
import floormapHe from '../assets/landing/floormap-he.jpg';
import guestsEn from '../assets/landing/guests-en.jpg';
import guestsHe from '../assets/landing/guests-he.jpg';
import invitationsEn from '../assets/landing/invitations-en.jpg';
import invitationsHe from '../assets/landing/invitations-he.jpg';
import rsvpMealEn from '../assets/landing/rsvp-meal-en.jpg';
import rsvpMealHe from '../assets/landing/rsvp-meal-he.jpg';
import rsvpEn from '../assets/landing/rsvp-en.jpg';
import rsvpHe from '../assets/landing/rsvp-he.jpg';
import seatingEn from '../assets/landing/seating-en.jpg';
import seatingHe from '../assets/landing/seating-he.jpg';
import assistantEnSmall from '../assets/landing/assistant-en-720.jpg';
import assistantHeSmall from '../assets/landing/assistant-he-720.jpg';
import floormapEnSmall from '../assets/landing/floormap-en-720.jpg';
import floormapHeSmall from '../assets/landing/floormap-he-720.jpg';
import guestsEnSmall from '../assets/landing/guests-en-720.jpg';
import guestsHeSmall from '../assets/landing/guests-he-720.jpg';
import dashboardEnSmall from '../assets/landing/dashboard-en-720.jpg';
import dashboardHeSmall from '../assets/landing/dashboard-he-720.jpg';
import seatingEnSmall from '../assets/landing/seating-en-720.jpg';
import seatingHeSmall from '../assets/landing/seating-he-720.jpg';
import invitationsEnSmall from '../assets/landing/invitations-en-720.jpg';
import invitationsHeSmall from '../assets/landing/invitations-he-720.jpg';
import rsvpEnSmall from '../assets/landing/rsvp-en-240.jpg';
import rsvpHeSmall from '../assets/landing/rsvp-he-240.jpg';
import { useI18n } from '../i18n/I18nProvider';
import type { MessageKey } from '../i18n/locale';
import { Collage } from '../landing/Collage';
import { useDocumentMarks } from '../landing/kit';
import { Marquee } from '../landing/Marquee';
import { useAnnounce } from '../shell/LiveRegions';
import { useMediaQuery } from '../shell/useMediaQuery';
import { useIsInitialLocation } from '../shell/navigation';
import { RingsMark } from '../shell/icons';
import { MAIN_ID, SkipLink } from '../shell/SkipLink';
// The page's own styles (all scoped to `.lp`). This module is a lazy route (app/routes.tsx), so the
// build emits them as the landing chunk's own stylesheet: Vite links it (a same-origin <link>, allowed
// by `style-src 'self'`) and waits for it before the page renders, and the app's pages never load it.
// Under Vitest the import becomes a <style> element, but only in tests that render `/`; csp.test.tsx
// renders a wedding page and never loads this module.
import '../styles/landing.css';

/**
 * The product screenshots, in the reader's language: the app itself with synthetic data (D-117),
 * taken from the built SPA against the e2e fake BFF.
 */
const SHOTS = {
  en: {
    dashboard: dashboardEn,
    rsvp: rsvpEn,
    rsvpMeal: rsvpMealEn,
    rsvpOther: rsvpHe,
    seating: seatingEn,
    invitations: invitationsEn,
    guests: guestsEn,
    floormap: floormapEn,
    assistant: assistantEn,
    guestsSmall: guestsEnSmall,
    floormapSmall: floormapEnSmall,
    assistantSmall: assistantEnSmall,
    dashboardSmall: dashboardEnSmall,
    seatingSmall: seatingEnSmall,
    invitationsSmall: invitationsEnSmall,
    rsvpSmall: rsvpEnSmall,
  },
  he: {
    dashboard: dashboardHe,
    rsvp: rsvpHe,
    rsvpMeal: rsvpMealHe,
    rsvpOther: rsvpEn,
    seating: seatingHe,
    invitations: invitationsHe,
    guests: guestsHe,
    floormap: floormapHe,
    assistant: assistantHe,
    guestsSmall: guestsHeSmall,
    floormapSmall: floormapHeSmall,
    assistantSmall: assistantHeSmall,
    dashboardSmall: dashboardHeSmall,
    seatingSmall: seatingHeSmall,
    invitationsSmall: invitationsHeSmall,
    rsvpSmall: rsvpHeSmall,
  },
} as const;
type Shots = (typeof SHOTS)['en'];

const NAV: { href: string; label: MessageKey }[] = [
  { href: '#guests', label: 'landing.nav.guests' },
  { href: '#invitations', label: 'landing.nav.invitations' },
  { href: '#seating', label: 'landing.nav.seating' },
  { href: '#questions', label: 'landing.nav.questions' },
];

const MARQUEE: MessageKey[] = [
  'landing.marquee.households',
  'landing.marquee.plusOnes',
  'landing.marquee.children',
  'landing.marquee.meals',
  'landing.marquee.dietary',
  'landing.marquee.tags',
  'landing.marquee.relations',
  'landing.marquee.csv',
  'landing.marquee.contacts',
  'landing.marquee.deadline',
  'landing.marquee.english',
  'landing.marquee.hebrew',
];

const RSVP_ROWS: MessageKey[] = ['landing.rsvp.row1', 'landing.rsvp.row2', 'landing.rsvp.row3'];

const QUESTIONS: [MessageKey, MessageKey][] = [
  ['landing.faq.q1', 'landing.faq.a1'],
  ['landing.faq.q2', 'landing.faq.a2'],
  ['landing.faq.q3', 'landing.faq.a3'],
  ['landing.faq.q4', 'landing.faq.a4'],
  ['landing.faq.q5', 'landing.faq.a5'],
];

/**
 * `/` (UX.md §6.1, D-105, D-117): the public product site. Sign-in links are plain anchors: the BFF
 * login start must be a top-level navigation (API.md §A1), not a client-side route. A `getMe` probe
 * sends signed-in users to `/app` (UX.md §2.2); for everyone else it answers 401, which is expected
 * here (no retry, no redirect).
 *
 * Built to the design-taste-frontend skill (a software page, the dealt triptych hero, one section per
 * screen on one 12-column wrap, a dark band, the marquee moment, a closing statement) on the app's
 * own palette and fonts (D-117). The page draws its own header and footer (PublicLayout renders only
 * the outlet at `/`). No script, font or image comes from another origin (CSP).
 */
export function LandingPage() {
  const { t, locale } = useI18n();
  const signedIn = useMe({ retry: false }).isSuccess;
  const navigate = useNavigate();
  useEffect(() => {
    if (signedIn) void navigate(APP_ENTRY_PATH, { replace: true });
  }, [signedIn, navigate]);
  usePageTitle(t('landing.title'));
  useDocumentMarks({
    title: t('landing.meta.title'),
    description: t('landing.meta.description'),
  });
  const shots: Shots = locale.startsWith('he') ? SHOTS.he : SHOTS.en;

  return (
    <div className="lp">
      <LandingNav />
      <main id={MAIN_ID} tabIndex={-1}>
        <section className="hero is-entered" data-enter="" aria-labelledby="landing-title">
          <div className="wrap">
            <div className="grid hero__grid hero-text">
              <div className="hero__text">
                <LandingTitle />
                <p className="hero__lead">{t('landing.lead')}</p>
              </div>
              <Collage label={t('landing.collage.label')} sets={collageSets(shots, t)} />
              <div className="hero__cta">
                <a className="btn btn--primary" href={LOGIN_PATH}>
                  {t('landing.create')}
                </a>
                <a className="hero__signin uline" href={LOGIN_PATH}>
                  {t('landing.signIn')}
                </a>
              </div>
            </div>
          </div>
        </section>

        <section id="guests" aria-labelledby="guests-title">
          <div className="wrap group">
            <div className="head">
              <h2 id="guests-title">{t('landing.guests.title')}</h2>
              <p className="lead">{t('landing.guests.body')}</p>
            </div>
            <figure className="app-frame app-frame--fill app-frame--table">
              <picture>
                <source media="(max-width: 639px)" srcSet={shots.guestsSmall} />
                <img
                  src={shots.guests}
                  width={1280}
                  height={800}
                  alt={t('landing.guests.shot')}
                  loading="lazy"
                  decoding="async"
                />
              </picture>
            </figure>
            <Marquee label={t('landing.marquee.label')} words={MARQUEE.map((key) => t(key))} />
          </div>
        </section>

        <section id="invitations" aria-labelledby="invitations-title">
          <div className="wrap group">
            <div className="head">
              <h2 id="invitations-title">{t('landing.rsvp.title')}</h2>
            </div>
            <div className="grid">
              <div className="split__text">
                <p className="lead">{t('landing.rsvp.body')}</p>
                <ul className="rows">
                  {RSVP_ROWS.map((key) => (
                    <li key={key}>{t(key)}</li>
                  ))}
                </ul>
              </div>
              <div className="split__visual">
                <div className="panel">
                  <div className="phone">
                    <img
                      src={shots.rsvpMeal}
                      width={390}
                      height={800}
                      alt={t('landing.rsvp.shot')}
                      loading="lazy"
                      decoding="async"
                    />
                  </div>
                </div>
              </div>
            </div>
          </div>
        </section>

        <section id="seating" className="band" aria-labelledby="seating-title">
          <div className="wrap g2">
            <div className="group">
              <div className="head">
                <h2 id="seating-title">{t('landing.seating.title')}</h2>
                <p className="lead">{t('landing.seating.body')}</p>
              </div>
              <figure className="app-frame app-frame--fill app-frame--top">
                <picture>
                  <source media="(max-width: 639px)" srcSet={shots.floormapSmall} />
                  <img
                    src={shots.floormap}
                    width={1280}
                    height={800}
                    alt={t('landing.seating.shot')}
                    loading="lazy"
                    decoding="async"
                  />
                </picture>
              </figure>
            </div>
            <div className="group">
              <div className="head">
                <h3>{t('landing.ai.title')}</h3>
                <p className="lead">{t('landing.ai.body')}</p>
              </div>
              <figure className="app-frame app-frame--fill app-frame--top">
                <picture>
                  <source media="(max-width: 639px)" srcSet={shots.assistantSmall} />
                  <img
                    src={shots.assistant}
                    width={1280}
                    height={800}
                    alt={t('landing.ai.shot')}
                    loading="lazy"
                    decoding="async"
                  />
                </picture>
              </figure>
            </div>
          </div>
        </section>

        <section id="questions" aria-labelledby="questions-title">
          <div className="wrap faq">
            <div className="head">
              <h2 id="questions-title">{t('landing.faq.title')}</h2>
            </div>
            <div className="faq__visual panel">
              <div className="phone">
                <img
                  src={shots.rsvpOther}
                  width={390}
                  height={800}
                  alt={t('landing.faq.shot')}
                  loading="lazy"
                  decoding="async"
                />
              </div>
            </div>
            <dl>
              {QUESTIONS.map(([question, answer]) => (
                <div key={question}>
                  <dt>{t(question)}</dt>
                  <dd>{t(answer)}</dd>
                </div>
              ))}
            </dl>
          </div>
        </section>
      </main>

      <footer className="closing" aria-labelledby="closing-title">
        <div className="wrap">
          <div>
            <div className="close__head">
              <div>
                <h2 id="closing-title">{t('landing.closing.title')}</h2>
                <p className="lead">{t('landing.closing.body')}</p>
              </div>
              <a className="btn btn--primary btn--xl" href={LOGIN_PATH}>
                {t('landing.create')}
              </a>
            </div>
            <span className="close__name" aria-hidden="true">
              {t('app.name')}
            </span>
          </div>
          <div className="close__links">
            <nav aria-labelledby="footer-product">
              <h3 id="footer-product">{t('landing.footer.product')}</h3>
              <ul>
                {NAV.map((item) => (
                  <li key={item.href}>
                    <a className="uline" href={item.href}>
                      {t(item.label)}
                    </a>
                  </li>
                ))}
              </ul>
            </nav>
            <nav aria-labelledby="footer-account">
              <h3 id="footer-account">{t('landing.footer.account')}</h3>
              <ul>
                <li>
                  <a className="uline" href={LOGIN_PATH}>
                    {t('landing.signIn')}
                  </a>
                </li>
              </ul>
            </nav>
            <p className="close__legal">{t('landing.footer.legal', { year: new Date().getFullYear() })}</p>
          </div>
        </div>
      </footer>
    </div>
  );
}

/** The three sets of the hero's collage: a screenshot each, with a phone or two small cards of the app. */
function collageSets(shots: Shots, t: ReturnType<typeof useI18n>['t']) {
  return [
    <>
      <div className="piece piece--main-narrow">
        <picture>
          <source media="(max-width: 639px)" srcSet={shots.dashboardSmall} />
          <img src={shots.dashboard} width={1280} height={800} alt="" decoding="async" fetchPriority="high" />
        </picture>
      </div>
      <div className="piece piece--low-wide ui">
        <div className="ui__label">{t('landing.piece.answer.label')}</div>
        <div className="ui__value">{t('landing.piece.answer.value')}</div>
        <div className="ui__chips">
          <span className="ui__chip ui__chip--state">{t('landing.piece.answer.detail')}</span>
        </div>
      </div>
      <div className="piece piece--phone">
        <picture>
          <source media="(max-width: 639px)" srcSet={shots.rsvpSmall} />
          <img src={shots.rsvp} width={390} height={800} alt="" decoding="async" />
        </picture>
      </div>
    </>,
    <>
      <div className="piece piece--main">
        <picture>
          <source media="(max-width: 639px)" srcSet={shots.seatingSmall} />
          <img src={shots.seating} width={1280} height={800} alt="" decoding="async" />
        </picture>
      </div>
      <div className="piece piece--low ui">
        <div className="ui__row-head">
          <span className="ui__title">{t('landing.piece.table.title')}</span>
          <span className="muted">{t('landing.piece.table.seats')}</span>
        </div>
        <ul className="ui__rows">
          <li>
            <span className="ui__dot ui__dot--1" />
            Shira Mizrahi
          </li>
          <li>
            <span className="ui__dot ui__dot--1" />
            Eitan Mizrahi
          </li>
          <li>
            <span className="ui__dot ui__dot--2" />
            Maya Friedman
          </li>
        </ul>
      </div>
      <div className="piece piece--corner ui">
        <div className="ui__label">{t('landing.piece.legend.label')}</div>
        <div className="ui__chips">
          <span className="ui__chip">
            <span className="ui__dot ui__dot--1" />
            {t('landing.piece.legend.family')}
          </span>
          <span className="ui__chip">
            <span className="ui__dot ui__dot--2" />
            {t('landing.piece.legend.friends')}
          </span>
          <span className="ui__chip">
            <span className="ui__dot ui__dot--3" />
            {t('landing.piece.legend.work')}
          </span>
        </div>
      </div>
    </>,
    <>
      <div className="piece piece--main">
        <picture>
          <source media="(max-width: 639px)" srcSet={shots.invitationsSmall} />
          <img src={shots.invitations} width={1280} height={800} alt="" decoding="async" />
        </picture>
      </div>
      <div className="piece piece--low ui">
        <div className="ui__row-head">
          <span className="ui__title">{t('landing.piece.link.title')}</span>
          <span className="ui__chip ui__chip--state">{t('landing.piece.link.state')}</span>
        </div>
        <div className="muted">{t('landing.piece.link.detail')}</div>
      </div>
      <div className="piece piece--corner ui">
        <div className="ui__label">{t('landing.piece.deadline.label')}</div>
        <div className="ui__title">{t('landing.piece.deadline.date')}</div>
        <div className="muted">{t('landing.piece.deadline.detail')}</div>
      </div>
    </>,
  ];
}

/**
 * The fixed header: the name on the left line, four section words in the middle, Sign in and the main
 * action on the right line. Under 1024px a menu button opens a full-screen sheet (any tap on a row
 * closes it); under 640px the main action moves into the sheet. While the sheet is open, the page
 * behind it is `inert` (Tab stays in the header and the sheet), and Escape closes it and puts focus
 * back on the menu button.
 */
function LandingNav() {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  // At 1024px and up the toggle and the sheet are hidden (landing.css): a menu left open by a
  // rotation or a wider window closes, so the page behind it isn't left inert.
  const wide = useMediaQuery('(min-width: 1024px)', false);
  if (open && wide) setOpen(false);
  const header = useRef<HTMLElement>(null);
  const toggle = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!open) return;
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      setOpen(false);
      toggle.current?.focus();
    };
    window.addEventListener('keydown', onKey);
    // The content the full-screen sheet covers: the header's siblings that aren't inert already.
    const behind = Array.from(header.current?.parentElement?.children ?? []).filter(
      (element): element is HTMLElement => element instanceof HTMLElement && element !== header.current && !element.inert,
    );
    for (const element of behind) element.inert = true;
    return () => {
      window.removeEventListener('keydown', onKey);
      for (const element of behind) element.inert = false;
    };
  }, [open]);
  const close = () => {
    setOpen(false);
  };

  return (
    <header ref={header} className="nav">
      <div className="wrap">
        <SkipLink />
        <a className="nav__brand" href={`#${MAIN_ID}`}>
          <RingsMark />
          {t('app.name')}
        </a>
        <nav aria-label={t('landing.nav.label')}>
          <ul className="nav__words">
            {NAV.map((item) => (
              <li key={item.href}>
                <a className="uline" href={item.href}>
                  {t(item.label)}
                </a>
              </li>
            ))}
          </ul>
        </nav>
        <div className="nav__end">
          <a className="nav__signin uline" href={LOGIN_PATH}>
            {t('landing.signIn')}
          </a>
          <a className="btn btn--primary" href={LOGIN_PATH}>
            {t('landing.create')}
          </a>
          <button
            ref={toggle}
            type="button"
            className="nav__toggle"
            aria-expanded={open}
            aria-controls="landing-menu"
            onClick={() => {
              setOpen((value) => !value);
            }}
          >
            <span className="sr-only">{t('landing.menu')}</span>
            <svg aria-hidden="true" width="20" height="20" viewBox="0 0 20 20" fill="none">
              {open ? (
                <path
                  d="M5 5l10 10M15 5L5 15"
                  stroke="currentColor"
                  strokeWidth="1.5"
                  strokeLinecap="round"
                />
              ) : (
                <path
                  d="M3 6h14M3 10h14M3 14h14"
                  stroke="currentColor"
                  strokeWidth="1.5"
                  strokeLinecap="round"
                />
              )}
            </svg>
          </button>
        </div>
      </div>
      <div id="landing-menu" className={`nav__sheet${open ? ' is-open' : ''}`} hidden={!open}>
        <ul>
          {NAV.map((item) => (
            <li key={item.href}>
              <a href={item.href} onClick={close}>
                {t(item.label)}
              </a>
            </li>
          ))}
          <li>
            <a href={LOGIN_PATH}>{t('landing.signIn')}</a>
          </li>
        </ul>
        <a className="btn btn--primary" href={LOGIN_PATH}>
          {t('landing.create')}
        </a>
      </div>
    </header>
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
    <h1 id="landing-title" ref={heading} tabIndex={-1}>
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
