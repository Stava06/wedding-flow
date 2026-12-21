// The public landing page's head line (UX.md §6.1, docs/ux/landing/). index.html loads this classic
// script in <head> for every SPA route; it does something only on `/`.
//
// The landing page is built with the tasteskill kit (web/public/landing/assets, copied unchanged). Its
// stylesheets must block the first paint, so they are added here, before <body> is parsed, with
// blocking="render" (a script-made stylesheet is not render-blocking otherwise). The kit's scripts
// run later, from LandingPage once React has rendered the page (they read the DOM once).
//
// It also does what the kit's starter page does with two inline scripts, which the CSP
// (script-src 'self', API.md §A12) does not allow: html.m-enter (the hero's entrance waits for the
// motion layer, 700 ms at most) and html.mo-js (the moments' guard, 2.5 s at most).
(function () {
  if (window.location.pathname !== '/') return;
  var html = document.documentElement;
  // The dealt look (docs/ux/landing/PLAN.md line 2): page type, radius, button look, lit ground, motion layer.
  html.lang = 'en';
  html.dir = 'ltr';
  html.setAttribute('data-type', 'software');
  html.setAttribute('data-radius', 'round');
  html.setAttribute('data-buttons', 'arrow');
  html.setAttribute('data-ground', 'sand');
  html.setAttribute('data-motion', '');
  html.setAttribute('data-landing', '');

  var head = document.head;
  var base = '/landing/assets/';
  [
    'system.css',
    'ui/cards.css',
    'motion/motion.css',
    'backgrounds/backgrounds.css',
    'layout/layout.css',
    'icons/icon.css',
    'ui/base.css',
    'ui/window/fragment.css',
    'ui/stat/fragment.css',
    'ui/notify/fragment.css',
    'ui/checklist/fragment.css',
  ]
    .map(function (file) {
      return base + file;
    })
    .concat(['/landing/landing.css'])
    .forEach(function (href) {
      var link = document.createElement('link');
      link.rel = 'stylesheet';
      link.href = href;
      link.setAttribute('blocking', 'render');
      head.appendChild(link);
    });

  // The grounds' page tokens before the first paint (backgrounds.md: plain, not deferred).
  var grounds = document.createElement('script');
  grounds.src = base + 'backgrounds/backgrounds.js';
  grounds.async = false;
  grounds.setAttribute('blocking', 'render');
  head.appendChild(grounds);

  html.classList.add('m-enter');
  setTimeout(function () {
    html.classList.add('m-enter-done');
  }, 700);
  html.classList.add('mo-js');
  setTimeout(function () {
    html.classList.add('mo-safe');
  }, 2500);
})();
