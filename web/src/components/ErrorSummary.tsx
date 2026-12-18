import { forwardRef } from 'react';
import { useI18n } from '../i18n/I18nProvider';

export interface SummaryItem {
  /** The field's input id; undefined for errors that match no field. */
  fieldId: string | undefined;
  label: string | undefined;
  message: string;
}

/**
 * The error summary at the top of a form after a failed submit (ACCESSIBILITY_AND_I18N §2.2):
 * an alert container with links to each field; the caller moves focus to its heading.
 */
export const ErrorSummary = forwardRef<HTMLHeadingElement, { items: readonly SummaryItem[]; onSelect?: (fieldId: string) => void }>(
  function ErrorSummary({ items, onSelect }, ref) {
    const { t } = useI18n();
    if (items.length === 0) return null;
    return (
      <div role="alert" className="flex flex-col gap-2 rounded-md border border-danger-fg bg-danger-subtle p-4 text-danger-fg">
        <h2 ref={ref} tabIndex={-1} className="font-semibold">
          {t('form.summary.title', { count: items.length })}
        </h2>
        <ul className="flex list-disc flex-col gap-1 ps-6">
          {items.map((item, index) => (
            <li key={`${item.fieldId ?? 'form'}-${String(index)}`}>
              {item.fieldId === undefined ? (
                item.message
              ) : (
                <a
                  href={`#${item.fieldId}`}
                  className="underline"
                  onClick={(event) => {
                    event.preventDefault();
                    const target = item.fieldId;
                    if (target === undefined) return;
                    onSelect?.(target);
                    // The id is on the React Aria field; focus its input (or the first radio).
                    const element = document.getElementById(target);
                    const input = element?.matches('input, textarea') ? element : element?.querySelector('input, textarea');
                    if (input instanceof HTMLElement) input.focus();
                  }}
                >
                  {item.label === undefined ? item.message : t('form.summary.item', { field: item.label, message: item.message })}
                </a>
              )}
            </li>
          ))}
        </ul>
      </div>
    );
  },
);
