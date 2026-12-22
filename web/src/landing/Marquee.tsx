import { useEffect, useRef } from 'react';
import { useI18n } from '../i18n/I18nProvider';
import { mountMoment } from './kit';

/**
 * The page's dealt moment (design-taste-frontend `marquee-row`): one row of the words the guest list
 * holds moves slowly sideways, fades at both edges, pauses under the pointer and has a pause button.
 * The kit's module runs it; under reduced motion, on a phone and without script the words stand in a
 * wrapped row. The row reads left to right in Hebrew too (`dir="ltr"`: the kit moves it leftwards),
 * while each word keeps its own direction.
 *
 * The kit labels its pause button in English; the labels are replaced with the page's own after it
 * mounts and after every press.
 */
export function Marquee({ label, words }: { label: string; words: string[] }) {
  const { t } = useI18n();
  const host = useRef<HTMLDivElement>(null);
  const pauseLabel = t('landing.marquee.pause');
  const playLabel = t('landing.marquee.play');

  useEffect(() => {
    const element = host.current;
    if (element === null) return;
    const relabel = () => {
      const button = element.querySelector('.mo-mq__pause');
      button?.setAttribute('aria-label', element.classList.contains('is-paused') ? playLabel : pauseLabel);
    };
    element.addEventListener('click', relabel);
    const unmount = mountMoment(element, relabel);
    return () => {
      element.removeEventListener('click', relabel);
      unmount();
    };
  }, [pauseLabel, playLabel]);

  return (
    <div ref={host} className="marquee" data-moment="marquee-row" data-moment-opts='{"speed": 32, "gap": 56}' dir="ltr">
      <ul className="mo-mq__track" aria-label={label}>
        {words.map((word) => (
          <li key={word} dir="auto">
            {word}
          </li>
        ))}
      </ul>
    </div>
  );
}
