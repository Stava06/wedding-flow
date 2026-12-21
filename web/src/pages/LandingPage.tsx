import { memo, useEffect, useLayoutEffect, type CSSProperties } from 'react';
import { useMe } from '../api/me';
import { APP_ENTRY_PATH, LOGIN_PATH, topLevelNavigation } from '../api/session';

/**
 * `/`, the public landing page (UX.md §6.1; plan and deal: docs/ux/landing/PLAN.md, D-105).
 *
 * Built with the tasteskill kit: its files are copied unchanged into `public/landing/assets` and loaded
 * as plain files, never bundled. `public/landing/boot.js` (a classic script in index.html's head) adds
 * the kit's stylesheets on `/` before the first paint; this component adds the kit's scripts once the
 * page is in the DOM, because they read it once on start. The page is English only (UX.md §6.1).
 *
 * Signed-in users go to `/app` (UX.md §2.2) by a full navigation, so the kit's global CSS and scripts
 * never leak into the portal. Sign-in and "Start planning" are top-level links to the BFF login start
 * (API.md §A1); Keycloak's login page links to its registration form.
 */
export function LandingPage() {
  const signedIn = useMe({ retry: false }).isSuccess;
  useEffect(() => {
    if (signedIn) topLevelNavigation.replace(APP_ENTRY_PATH);
  }, [signedIn]);

  // main.tsx applies the reader's locale to <html>; this page is written in English (lang and dir).
  useLayoutEffect(() => {
    document.documentElement.lang = 'en';
    document.documentElement.dir = 'ltr';
  }, []);

  useEffect(loadKitScripts, []);

  return (
    <>
      <title>WeddingFlow: wedding planning app for couples</title>
      <meta
        name="description"
        content="Keep the guest list, email invitations, RSVPs and a numbered seating chart in one place, with every household answering from its own private link."
      />
      <meta name="page-type" content="software" />
      <meta name="site-kind" content="software" />
      <meta name="theme-color" content="#f3f1ec" />
      <meta property="og:type" content="website" />
      <meta property="og:title" content="WeddingFlow: wedding planning app for couples" />
      <meta property="og:description" content="Guest list, invitations, RSVPs and seating for couples, from one list." />
      <meta property="og:image" content="/landing/share.jpg" />
      <meta name="twitter:card" content="summary_large_image" />
      <link rel="icon" href="/landing/favicon.svg" type="image/svg+xml" />
      {/* <link rel="canonical" href="https://<the product's domain>/"> once the domain exists (Q-01) */}
      <LandingMarkup />
    </>
  );
}

const KIT = '/landing/assets/';
const KIT_SCRIPTS = ['system.js', 'motion/motion.js', 'layout/layout.js'];

/** The kit's modules, in the starter's order (system, motion, layout), once per document. */
function loadKitScripts() {
  if (document.querySelector('script[data-landing-kit]') !== null) return;
  for (const file of KIT_SCRIPTS) {
    const script = document.createElement('script');
    script.type = 'module';
    script.src = `${KIT}${file}`;
    script.async = false;
    script.dataset.landingKit = '';
    document.body.append(script);
  }
}

/** Custom properties the kit reads (`--h`, the collage's piece boxes); set through the CSSOM, which the CSP allows. */
function vars(values: Record<string, string>): CSSProperties {
  return values as CSSProperties;
}

function box(left: number, top: number, width: number, height?: number): CSSProperties {
  return {
    left: `${String(left)}%`,
    top: `${String(top)}%`,
    width: `${String(width)}%`,
    ...(height === undefined ? {} : { height: `${String(height)}%` }),
  };
}

function Arrow() {
  return (
    <svg className="m-arrow" viewBox="0 0 12 12" aria-hidden="true">
      <path className="m-arrow__stem" d="M1 6h8" />
      <path className="m-arrow__head" d="M4.5 2.5 8 6l-3.5 3.5" />
    </svg>
  );
}

function Logo() {
  return (
    <a className="nav__logo" href="#top">
      <span className="mark" data-mark="ring" aria-hidden="true" />
      WeddingFlow
    </a>
  );
}

const CHECK = (
  <span className="ui-check__box">
    <svg viewBox="0 0 16 16">
      <path d="m4.5 8.2 2.3 2.3 4.7-5" />
    </svg>
  </span>
);

/*
 * The page itself. It never re-renders (memo, no props): the kit's scripts change parts of it in
 * place (the menu button's icon, the counter's digits), and React must not reconcile those.
 */
const LandingMarkup = memo(function LandingMarkup() {
  return (
    <>
      {/*
        type: software (page type software, site-kind software)
        deal: hero triptych, palette linen-harbour, type geist, radius round, nav nav-centre, footer footer-columns,
              close close-word, rhythm surface-pairs (#guests on .ground-surface), buttons arrow, mark ring,
              ground sand, CSS grounds bg-mist (#seating) and bg-band (#faq), effect grain-gradient in the one
              [data-visual] frame (#rsvp), card grounds none (no grain-family card ground fits: the lit ground plain)
        moments: counter-rolls, the seating figures under the window in #seating
        The page is a stack of screens: the hero alone on the first, every other section one or two.
      */}
      <header className="nav nav--centre">
        <div className="wrap nav__bar">
          <a className="skip-link" href="#top">
            Skip to content
          </a>
          <Logo />
          <nav className="nav__links" aria-label="Main">
            <div className="nav__item">
              <a className="nav__link" href="#seating">
                Seating
              </a>
            </div>
            <div className="nav__item">
              <a className="nav__link" href="#rsvp">
                RSVP
              </a>
            </div>
            <div className="nav__item">
              <a className="nav__link" href="#guests">
                Guests
              </a>
            </div>
            <div className="nav__item">
              <a className="nav__link" href="#faq">
                Questions
              </a>
            </div>
          </nav>
          <div className="nav__actions">
            <a className="nav__link" href={LOGIN_PATH}>
              Sign in
            </a>
            <a className="btn btn--primary" href={LOGIN_PATH}>
              Start planning
            </a>
          </div>
          <button className="nav__toggle" type="button" aria-expanded="false" aria-label="Menu">
            <svg width="18" height="18" viewBox="0 0 18 18" aria-hidden="true">
              <path d="M2 5h14M2 13h14" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
            </svg>
          </button>
        </div>
      </header>

      <main id="top">
        <Hero />
        <Seating />
        <Rsvp />
        <Guests />
        <Questions />
      </main>

      <footer className="footer closing" id="contact" aria-labelledby="close-h">
        <div className="wrap">
          <div className="closing__cta close--word">
            <div className="section-head--split">
              <div>
                <h2 id="close-h">Set up your wedding in WeddingFlow</h2>
                <p className="t-lead">Create your wedding, then invite your partner as a co-owner.</p>
              </div>
              <a className="btn btn--primary" href={LOGIN_PATH}>
                Start planning
                <Arrow />
              </a>
            </div>
            <p className="close__word" aria-hidden="true">
              WeddingFlow
            </p>
          </div>
          <div className="closing__links">
            <div className="grid">
              <div className="span-4 stack-4">
                <Logo />
                <p className="footer__lede">Guest lists, RSVPs and seating for weddings.</p>
              </div>
              <div className="span-2 start-9 footer__col">
                <h3>Product</h3>
                <ul>
                  <li>
                    <a href="#seating">Seating</a>
                  </li>
                  <li>
                    <a href="#rsvp">RSVP</a>
                  </li>
                  <li>
                    <a href="#guests">Guests</a>
                  </li>
                </ul>
              </div>
              <div className="span-2 footer__col">
                <h3>Help</h3>
                <ul>
                  <li>
                    <a href="#faq">Questions</a>
                  </li>
                  <li>
                    <a href={LOGIN_PATH}>Sign in</a>
                  </li>
                </ul>
              </div>
            </div>
            <div className="footer__legal">
              <span>&copy; 2026 WeddingFlow</span>
              <div className="socials" />
            </div>
          </div>
        </div>
      </footer>
    </>
  );
});

function Hero() {
  return (
    <section className="hero hero--triptych" data-enter aria-labelledby="hero-h">
      <div className="wrap">
        <div className="hero-text grid hero__grid">
          <div className="span-3">
            <h1 id="hero-h">Wedding planning app for couples</h1>
            <p className="hero__lead">
              One guest list runs your invitations, RSVPs and seating chart. Import up to 2,000 guests from a CSV file;
              each household answers from its own link.
            </p>
          </div>
          <div
            className="ly-collage span-6 start-4"
            role="img"
            aria-label="WeddingFlow screens: a floor map of numbered tables, a guest's RSVP on a phone, and the dashboard's answer counts"
          >
            <div className="ly-collage__set is-on">
              <div className="ly-piece pc pc-map" style={box(4, 6, 56, 56)}>
                <span className="pc__label">Floor map</span>
                <span className="pc-map__floor">Dance floor</span>
                <span className="pc-map__t" style={box(6, 20, 17)}>
                  1<small>12 / 12</small>
                </span>
                <span className="pc-map__t pc-map__t--on" style={box(41, 9, 17)}>
                  2<small>10 / 12</small>
                </span>
                <span className="pc-map__t" style={box(76, 20, 17)}>
                  3<small>12 / 12</small>
                </span>
                <span className="pc-map__t" style={box(6, 66, 17)}>
                  4<small>9 / 10</small>
                </span>
                <span className="pc-map__t" style={box(41, 72, 17)}>
                  5<small>8 / 10</small>
                </span>
                <span className="pc-map__t" style={box(76, 66, 17)}>
                  6<small>10 / 10</small>
                </span>
              </div>
              <div className="ly-piece pc" style={box(64, 6, 32)}>
                <span className="pc__label">Table 2</span>
                <p className="pc__title">Cohen &amp; Levi</p>
                <div className="pc__row">
                  <span>Seated</span>
                  <b>10 of 12</b>
                </div>
                <div className="pc__bar">
                  <i style={vars({ '--k': '83%' })} />
                </div>
              </div>
              <div className="ly-piece pc" style={box(40, 66, 56, 30)}>
                <div className="pc__row">
                  <b>Unseated</b>
                  <span className="pc__chip">6 guests</span>
                </div>
                <div className="pc__row">
                  <span>Ruth Levi</span>
                  <span className="pc__chip pc__chip--on">Seat at table 2</span>
                </div>
                <div className="pc__row pc__more">
                  <span>Dan Levi</span>
                  <span>Levi family</span>
                </div>
              </div>
            </div>
            <div className="ly-collage__set" aria-hidden="true">
              <div className="ly-piece pc-phone" style={box(6, 6, 40, 90)}>
                <div className="pc">
                  <span className="pc__label">Dana &amp; Alex</span>
                  <p className="pc__title">The Levi family</p>
                  <div className="pc__ans">
                    <b>Ruth Levi</b>
                    <span className="pc__chip pc__chip--on">Attending</span>
                    <span>Fish</span>
                  </div>
                  <div className="pc__ans">
                    <b>Dan Levi</b>
                    <span className="pc__chip pc__chip--on">Attending</span>
                    <span>Vegetarian</span>
                  </div>
                  <span className="pc__send">Send answers</span>
                </div>
              </div>
              <div className="ly-piece pc" style={box(52, 8, 44)}>
                <span className="pc__label">Invitation email</span>
                <p className="pc__title">Dana &amp; Alex are getting married</p>
                <span className="pc__more">Please answer by 1 May. Your link is for your household only.</span>
              </div>
              <div className="ly-piece pc" style={box(52, 52, 44, 44)}>
                <span className="pc__label">Invitations</span>
                <div className="pc__row">
                  <span>Levi family</span>
                  <span className="pc__chip pc__chip--on">Responded</span>
                </div>
                <div className="pc__row">
                  <span>Cohen family</span>
                  <span className="pc__chip">Opened</span>
                </div>
                <div className="pc__row pc__more">
                  <span>Mizrahi family</span>
                  <span className="pc__chip">Sent</span>
                </div>
              </div>
            </div>
            <div className="ly-collage__set" aria-hidden="true">
              <div className="ly-piece pc" style={box(4, 6, 54)}>
                <span className="pc__label">Attending</span>
                <span className="pc__num">142</span>
                <div className="pc__row">
                  <span>Declined</span>
                  <b>18</b>
                </div>
                <div className="pc__row">
                  <span>No answer yet</span>
                  <b>20</b>
                </div>
              </div>
              <div className="ly-piece pc" style={box(62, 6, 34)}>
                <span className="pc__label">Meals</span>
                <div className="pc__row">
                  <span>Fish</span>
                  <b>61</b>
                </div>
                <div className="pc__row">
                  <span>Meat</span>
                  <b>44</b>
                </div>
                <div className="pc__row">
                  <span>Vegetarian</span>
                  <b>37</b>
                </div>
              </div>
              <div className="ly-piece pc" style={box(4, 56, 92, 40)}>
                <span className="pc__label">Response rate</span>
                <span className="pc__num">89%</span>
                <div className="pc__bar">
                  <i style={vars({ '--k': '89%' })} />
                </div>
                <span className="pc__more">23 days to the RSVP deadline</span>
              </div>
            </div>
          </div>
          <div className="span-3 start-10 hero__cta">
            <a className="btn btn--primary" href={LOGIN_PATH}>
              Start planning
              <Arrow />
            </a>
          </div>
        </div>
      </div>
    </section>
  );
}

/** One table on the window's floor map, as FloorMap.tsx draws it. */
function MapTable(props: { n: number; name?: string; seats: string; at: [number, number]; on?: boolean; rect?: boolean }) {
  const classes = ['wf-map__t', props.rect === true ? 'wf-map__t--rect' : '', props.on === true ? 'wf-map__t--on' : '']
    .filter(Boolean)
    .join(' ');
  return (
    <span className={classes} style={{ left: `${String(props.at[0])}%`, top: `${String(props.at[1])}%` }}>
      <strong>{props.n}</strong>
      {props.name !== undefined && <em>{props.name}</em>}
      <small>{props.seats}</small>
    </span>
  );
}

function Seating() {
  const tables: { n: number; name: string; table: string; seats: string; tone: string; status: string; state?: 'done' | 'you' }[] = [
    { n: 1, name: 'Dana & Alex', table: 'Couple’s table · rectangle', seats: '12', tone: '2', status: '12 of 12', state: 'done' },
    { n: 2, name: 'Cohen & Levi', table: 'Round · 2 seats free', seats: '12', tone: '1', status: '10 of 12' },
    { n: 3, name: 'School friends 1', table: 'Round · full', seats: '12', tone: '3', status: '12 of 12', state: 'done' },
    { n: 4, name: 'School friends 2', table: 'Round · 1 seat free', seats: '10', tone: '3', status: '9 of 10' },
    { n: 5, name: 'Mizrahi', table: 'Round · guest declined', seats: '10', tone: '4', status: 'Check', state: 'you' },
    { n: 6, name: 'Levi, Cohen +2', table: 'Round · full', seats: '10', tone: '5', status: '10 of 10', state: 'done' },
    { n: 7, name: 'Work, Dana', table: 'Round · 2 seats free', seats: '10', tone: '2', status: '8 of 10' },
    { n: 8, name: 'Work, Alex', table: 'Round · 3 seats free', seats: '10', tone: '4', status: '7 of 10' },
    { n: 9, name: 'Neighbours', table: 'Round · empty', seats: '10', tone: '1', status: '0 of 10' },
    { n: 10, name: 'Cohen family', table: 'Round · full', seats: '12', tone: '5', status: '12 of 12', state: 'done' },
  ];
  return (
    <section className="section bg-mist" id="seating" aria-labelledby="seating-h">
      <div className="wrap">
        <div className="grid">
          <h2 id="seating-h" className="span-5">
            Seating chart on your hall’s map
          </h2>
          <div className="span-6 start-7 stack-4">
            <p className="muted">
              Enter the hall’s tables once, say 25 round tables of 12. WeddingFlow numbers them, names each one after the
              families seated there, and you drag them into place.
            </p>
            <a className="link" href="#faq">
              Read the seating questions
            </a>
          </div>
        </div>
        <div
          className="ui app fill"
          role="img"
          aria-label="The seating screen: the list of numbered tables with their automatic names beside the floor map, where table 2, Cohen & Levi, is selected"
          data-ui-pause-host
        >
          <div className="app__pane app__pane--list">
            <div className="ui ui-panel ui-win" data-ui="window" data-ui-still data-open="Check" data-work="Checking" data-done="Full">
              <div className="ui-win__bar">
                <span className="ui-dots" aria-hidden="true">
                  <i />
                  <i />
                  <i />
                </span>
                <span className="ui-win__crumb">
                  <span className="mark" data-mark="ring" aria-hidden="true" />
                  Seating <i>/</i> <b>Tables</b>
                </span>
                <span className="ui-spacer" />
                <span className="ui-win__search" aria-hidden="true">
                  <svg className="ui-icon" viewBox="0 0 16 16">
                    <circle cx="7" cy="7" r="4.5" />
                    <path d="m10.5 10.5 3 3" />
                  </svg>
                  <span className="ui-win__ph">Search</span>
                </span>
              </div>
              <div className="ui-win__body">
                <nav className="ui-win__side" aria-hidden="true">
                  <span className="ui-win__nav is-on">
                    Tables<em>26</em>
                  </span>
                  <span className="ui-win__nav">
                    Unseated<em>6</em>
                  </span>
                  <span className="ui-win__nav">
                    To check<em>1</em>
                  </span>
                  <span className="ui-win__label">Venue</span>
                  <span className="ui-win__nav">Dance floor</span>
                  <span className="ui-win__nav">Stage</span>
                  <span className="ui-win__nav">Bar</span>
                </nav>
                <div className="ui-win__main">
                  <div className="ui-win__cols" aria-hidden="true">
                    <span>Name</span>
                    <span>Table</span>
                    <span>Seated</span>
                    <span>Seats</span>
                  </div>
                  <ul className="ui-win__rows">
                    {tables.map((table) => (
                      <li className="ui-win__row" data-row key={table.n}>
                        <span className="ui-avatar" data-tone={table.tone}>
                          {table.n}
                        </span>
                        <span className="ui-win__who">{table.name}</span>
                        <span className="ui-win__sub">{table.table}</span>
                        <span
                          className={`ui-win__st${table.state === 'done' ? ' is-done' : table.state === 'you' ? ' is-you' : ''}`}
                          data-st
                        >
                          {table.status}
                        </span>
                        <span className="ui-win__age">{table.seats}</span>
                      </li>
                    ))}
                  </ul>
                </div>
              </div>
            </div>
          </div>
          <div className="app__pane app__pane--open">
            <div className="wf-map">
              <div className="wf-map__bar">
                <b>Floor map</b>
                <span>Drag a table, or select it and use the arrow keys</span>
                <span className="wf-map__btn">Renumber by position</span>
                <span className="wf-map__btn">Print</span>
              </div>
              <div className="wf-map__canvas">
                <span className="wf-map__item" style={box(36, 3, 28, 9)}>
                  Stage
                </span>
                <span className="wf-map__item" style={box(33, 38, 34, 26)}>
                  Dance floor
                </span>
                <span className="wf-map__item" style={box(88, 30, 9, 30)}>
                  Bar
                </span>
                <span className="wf-map__item" style={box(42, 90, 16, 6)}>
                  Entrance
                </span>
                <MapTable n={1} name="Dana & Alex" seats="♥ 12 / 12" at={[37, 17]} rect />
                <MapTable n={2} name="Cohen & Levi" seats="10 / 12" at={[6, 8]} on />
                <MapTable n={3} name="School friends 1" seats="12 / 12" at={[6, 36]} />
                <MapTable n={4} name="School friends 2" seats="9 / 10" at={[6, 64]} />
                <MapTable n={5} name="Mizrahi" seats="9 / 10" at={[72, 8]} />
                <MapTable n={6} name="Levi, Cohen +2" seats="10 / 10" at={[70, 64]} />
                <MapTable n={7} name="Work, Dana" seats="8 / 10" at={[22, 72]} />
                <MapTable n={8} name="Work, Alex" seats="7 / 10" at={[56, 72]} />
              </div>
            </div>
          </div>
        </div>
        <div className="grid figures" data-moment="counter-rolls">
          <div className="span-4">
            <p className="t-stat">150</p>
            <p className="t-small muted">tables in one plan</p>
          </div>
          <div className="span-4">
            <p className="t-stat">30</p>
            <p className="t-small muted">seats at one table, at most</p>
          </div>
          <div className="span-4">
            <p className="t-stat">4</p>
            <p className="t-small muted">kinds of venue item to place</p>
          </div>
        </div>
      </div>
    </section>
  );
}

function Rsvp() {
  return (
    <section className="section" id="rsvp" aria-labelledby="rsvp-h">
      <div className="wrap">
        <div className="grid fill">
          <div className="span-5 split-col">
            <h2 id="rsvp-h">RSVP from one link per household</h2>
            <p className="t-lead">
              Each household gets a private link by email. Guests open it on their phone, answer for the whole family and
              can change it until your deadline.
            </p>
            <p>No account or app for guests</p>
            <p>English or Hebrew, right to left in Hebrew</p>
            <p>A meal and dietary notes for every guest</p>
            <p className="split-col__end">
              <a className="link" href="#faq">
                Read the RSVP questions
              </a>
            </p>
          </div>
          <div
            className="frame frame--split frame--fill span-6 start-7"
            data-visual
            data-fx="grain-gradient"
            data-fx-seed="7"
            data-fx-palette='{"bg":"#d9ccb7","surface":"#e9e0d2","ink":"#2a2622","accent":"#a8794a"}'
            data-fx-params='{"grainMotion":0}'
          >
            <div className="stage stage--fade-b">
              <div className="at-rise to-edge" style={vars({ '--w': '280px', '--ay': '48px', '--ay-sm': '24px' })}>
                <div
                  className="device"
                  role="img"
                  aria-label="The RSVP page on a guest's phone: the Levi family answering for Ruth and Dan, each attending with a meal"
                >
                  <div className="device__screen">
                    <p className="device__couple">Dana &amp; Alex</p>
                    <p className="device__meta">Saturday 12 June 2027 · Please answer by 1 May</p>
                    <p className="device__household">The Levi family</p>
                    <div className="device__guest">
                      <b>Ruth Levi</b>
                      <div className="device__seg">
                        <span className="is-on">Attending</span>
                        <span>Not attending</span>
                      </div>
                      <div className="device__field">
                        <span>Fish</span>
                        <i>Meal</i>
                      </div>
                    </div>
                    <div className="device__guest">
                      <b>Dan Levi</b>
                      <div className="device__seg">
                        <span className="is-on">Attending</span>
                        <span>Not attending</span>
                      </div>
                      <div className="device__field">
                        <span>Vegetarian</span>
                        <i>Meal</i>
                      </div>
                    </div>
                    <span className="device__send">Send answers</span>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}

function Guests() {
  return (
    <section className="section ground-surface g2" id="guests" aria-labelledby="guests-h">
      <div className="wrap">
        <div className="group">
          <div className="section-head">
            <h2 id="guests-h">
              Guests, invitations and answers. <span className="muted">Two partners can edit at the same time.</span>
            </h2>
          </div>
          <div className="grid">
            <article className="card card--row card--open span-6 m-nolift">
              <h3>Imports your guest list</h3>
              <p>Upload a CSV file and check the preview: row errors and likely duplicates show before anything is saved.</p>
              <div className="panel">
                <div className="stage stage--fade-b">
                  <div
                    className="at-rise fit"
                    style={vars({ '--fit-max': '340px', '--ax': 'max(24px, 50% - 170px)', '--ay': '40px', '--ay-sm': '24px' })}
                    data-ui-loop
                  >
                    <div className="ui ui-panel ui-checks" data-ui="checklist">
                      <div className="ui-checks__head">
                        <div className="ui-title">guests.csv · 186 rows</div>
                        <span className="ui-spacer" />
                        <div className="ui-meta" data-checks-count>
                          2 of 5
                        </div>
                      </div>
                      <div className="ui-checks__bar">
                        <i data-checks-bar style={vars({ '--k': '0.4' })} />
                      </div>
                      <ul className="ui-checks__list">
                        <li className="ui-check is-done">
                          {CHECK}
                          <span className="ui-check__label">Read 186 rows</span>
                        </li>
                        <li className="ui-check is-done">
                          {CHECK}
                          <span className="ui-check__label">Matched 6 columns</span>
                        </li>
                        <li className="ui-check">
                          {CHECK}
                          <span className="ui-check__label">Fix row 41: last name</span>
                        </li>
                        <li className="ui-check">
                          {CHECK}
                          <span className="ui-check__label">Review 2 possible duplicates</span>
                        </li>
                        <li className="ui-check">
                          {CHECK}
                          <span className="ui-check__label">Import 64 households</span>
                        </li>
                      </ul>
                    </div>
                  </div>
                </div>
              </div>
            </article>
            <article className="card card--row card--open span-6 m-nolift">
              <h3>Emails each household its link</h3>
              <p>Select households and send. A retried send never emails anyone twice, and any link can be copied.</p>
              <div className="panel">
                <div className="stage stage--fade-b">
                  <div
                    className="at-rise fit"
                    style={vars({ '--fit-max': '380px', '--ax': '32px', '--ay': 'calc(100% - 180px)', '--ay-sm': 'calc(100% - 180px)' })}
                  >
                    <div className="ui ui-notify" data-ui="notify">
                      <ul className="ui-notify__list" data-notify-list>
                        <li className="ui-note">
                          <span className="ui-agent ui-note__av" aria-hidden="true" />
                          <span className="ui-note__text">
                            <span className="ui-note__title">
                              The Levi family answered<time>now</time>
                            </span>
                            <span className="ui-note__body">2 attending, both with a meal</span>
                          </span>
                          <span className="ui-btn ui-btn--sm ui-note__btn">Open</span>
                        </li>
                        <li className="ui-note">
                          <span className="ui-avatar ui-note__av" data-tone="5">
                            CF
                          </span>
                          <span className="ui-note__text">
                            <span className="ui-note__title">
                              The Cohen family opened it<time>4m</time>
                            </span>
                            <span className="ui-note__body">Invitation sent yesterday at 19:02</span>
                          </span>
                        </li>
                        <li className="ui-note">
                          <span className="ui-note__ico">
                            <svg className="ui-icon" viewBox="0 0 16 16">
                              <path d="m3.5 8.4 2.8 2.8 6.2-6.4" />
                            </svg>
                          </span>
                          <span className="ui-note__text">
                            <span className="ui-note__title">
                              48 invitations sent<time>1d</time>
                            </span>
                            <span className="ui-note__body">None failed, none sent twice</span>
                          </span>
                        </li>
                      </ul>
                    </div>
                  </div>
                </div>
              </div>
            </article>
          </div>
        </div>
        <div className="grid">
          <article className="card card--row card--open span-6 m-nolift">
            <h3>Counts every answer</h3>
            <p>Attending, declined, meal totals and the response rate update with each answer, beside the days to your deadline.</p>
            <div className="panel">
              <div className="stage stage--fade-b">
                <div
                  className="at-rise fit"
                  style={vars({ '--fit-max': '440px', '--ax': 'max(24px, 50% - 220px)', '--ay': 'max(24px, 50% - 136px)', '--ay-sm': '24px' })}
                >
                  <div
                    className="ui ui-panel ui-stat"
                    data-ui="stat"
                    data-from="72"
                    data-to="89"
                    data-suffix="%"
                    data-values="18,24,31,36,40,47,52,58,63,69,74,80,85,89"
                    data-prev="9,13,18,22,27,31,36,40,45,50,54,58,63,72"
                  >
                    <div className="ui-stat__head">
                      <div className="ui-stat__top">
                        <span className="ui-stat__label">Response rate</span>
                        <span className="ui-stat__range">Last 14 days</span>
                      </div>
                      <div className="ui-stat__line">
                        <span className="ui-stat__num" data-stat-num>
                          89%
                        </span>
                        <span className="ui-chip ui-chip--plain ui-stat__delta">17 pts</span>
                        <span className="ui-stat__sub">23 days to the RSVP deadline</span>
                      </div>
                    </div>
                    <div className="ui-stat__chart">
                      <svg className="ui-stat__svg" viewBox="0 0 400 120" preserveAspectRatio="none" aria-hidden="true">
                        <path className="ui-stat__grid" d="M0 30.5H400M0 60.5H400M0 90.5H400" />
                        <path className="ui-stat__cover" fillRule="evenodd" d="" />
                        <g className="ui-stat__bars" />
                      </svg>
                      <div className="ui-stat__axis" aria-hidden="true">
                        <span>Apr 4</span>
                        <span>Apr 11</span>
                        <span>Today</span>
                      </div>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </article>
          <article className="card card--row card--open span-6 m-nolift">
            <h3>Prints the seating chart</h3>
            <p>One landscape page with every table’s number and name, and the dance floor and bar where you put them.</p>
            <div className="panel">
              <div className="stage stage--fade-b">
                <div className="at-rise fit" style={vars({ '--fit-max': '480px', '--ax': 'max(24px, 50% - 240px)', '--ay': 'max(24px, 50% - 170px)', '--ay-sm': '24px' })}>
                  <div className="wf-print" role="img" aria-label="The printed seating chart: numbered tables with their names around the dance floor">
                    <div className="wf-print__head">
                      <span>Dana &amp; Alex · Seating</span>
                      <span>12 June 2027</span>
                    </div>
                    <div className="wf-print__map">
                      <span className="wf-print__floor" style={box(35, 28, 30)}>
                        Dance floor
                      </span>
                      <span className="wf-print__floor" style={box(38, 80, 24, 14)}>
                        Bar
                      </span>
                      <span style={box(6, 4, 13)}>
                        2<small>Cohen &amp; Levi</small>
                      </span>
                      <span style={box(43, 0, 13)}>
                        1<small>Dana &amp; Alex</small>
                      </span>
                      <span style={box(80, 4, 13)}>
                        5<small>Mizrahi</small>
                      </span>
                      <span style={box(6, 58, 13)}>
                        3<small>School 1</small>
                      </span>
                      <span style={box(80, 58, 13)}>
                        6<small>Levi +2</small>
                      </span>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </article>
        </div>
      </div>
    </section>
  );
}

function Questions() {
  const questions: [string, string][] = [
    [
      'Do our guests need an account?',
      'No. Each household gets a private link by email that opens its RSVP page on any phone.',
    ],
    [
      'Can we both edit at the same time?',
      'Yes, as two owners of one wedding. If you both change one household, the second save asks you to reload first.',
    ],
    [
      'What if a seated guest cancels?',
      'Their seat stays, marked as needing attention, until you move someone in or they say yes again.',
    ],
    [
      'Can invitations go by text message?',
      'Not yet. Invitations go by email, and you can copy any household’s link to send it yourself.',
    ],
    [
      'Who can see our guest list?',
      'Only the people you add to your wedding. A guest’s link shows just their own household.',
    ],
  ];
  return (
    <section className="section bg-band" id="faq" aria-labelledby="faq-h">
      <div className="wrap">
        <div className="grid">
          <div className="span-4">
            <h2 id="faq-h">Questions</h2>
            <p className="muted">About guests, seating and your data.</p>
          </div>
          <div className="faq span-7 start-6">
            {questions.map(([question, answer]) => (
              <div className="faq__item" key={question}>
                <h3>{question}</h3>
                <p>{answer}</p>
              </div>
            ))}
          </div>
        </div>
      </div>
    </section>
  );
}
