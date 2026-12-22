import { useEffect, useState, type ReactNode } from 'react';
import { useI18n } from '../i18n/I18nProvider';
import { useMediaQuery } from '../shell/useMediaQuery';

/**
 * The hero's collage (the triptych hero): three sets of three pieces of the app, real screenshots and
 * small cards drawn as live HTML, one set at a time. The sets fade from one to the next every 2.8 s
 * with a pause button (it moves for longer than 5 s, WCAG 2.2.2). It holds the first set still under
 * reduced motion, on a phone (under 640px) and with the app's `data-motion="off"`.
 *
 * The collage is one picture to a screen reader (`role="img"` with one label naming every screen in
 * it); its pieces are presentation.
 */
export function Collage({ label, sets }: { label: string; sets: ReactNode[] }) {
  const { t } = useI18n();
  const [on, setOn] = useState(0);
  const [paused, setPaused] = useState(false);
  const reduced = useMediaQuery('(prefers-reduced-motion: reduce)', false);
  const phone = useMediaQuery('(max-width: 639px)', false);
  const motionOff = typeof document !== 'undefined' && document.documentElement.dataset.motion === 'off';
  const still = reduced || phone || motionOff;

  useEffect(() => {
    if (still || paused) return;
    const timer = window.setInterval(() => {
      setOn((index) => (index + 1) % sets.length);
    }, 2800);
    return () => {
      window.clearInterval(timer);
    };
  }, [still, paused, sets.length]);

  const shown = still ? 0 : on;
  return (
    <div className="collage">
      <div role="img" aria-label={label} className="collage__frame">
        {sets.map((set, index) => (
          <div key={index} className={`collage__set${index === shown ? ' is-on' : ''}`} aria-hidden="true">
            {set}
          </div>
        ))}
      </div>
      {!still && (
        <button
          type="button"
          className="loop-pause"
          aria-label={paused ? t('landing.collage.play') : t('landing.collage.pause')}
          onClick={() => {
            setPaused((value) => !value);
          }}
        >
          <svg viewBox="0 0 14 14" aria-hidden="true">
            {paused ? <path d="M4 2l8 5-8 5z" /> : <path d="M3 2h3v10H3zM8 2h3v10H8z" />}
          </svg>
        </button>
      )}
    </div>
  );
}
