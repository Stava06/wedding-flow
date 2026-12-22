import { useI18n } from '../i18n/I18nProvider';

export const MAIN_ID = 'main';

/** First focusable element; visible on focus (2.4.1). */
export function SkipLink() {
  const { t } = useI18n();
  return (
    <a
      href={`#${MAIN_ID}`}
      className="sr-only focus:not-sr-only focus:fixed focus:start-2 focus:top-2 focus:z-(--wf-z-skip-link) focus:rounded-md focus:bg-canvas focus:p-3 focus:font-medium focus:shadow-2"
    >
      {t('shell.skipToContent')}
    </a>
  );
}
