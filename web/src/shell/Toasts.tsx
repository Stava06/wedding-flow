// Toasts (UX.md §9, ACCESSIBILITY_AND_I18N §2.6): success 6 s and info 8 s, paused while hovered or
// focused; errors stay until dismissed. At most three, newest last, in a labelled "Notifications"
// region at the bottom-end corner (mirrors in RTL). Each is also announced through the app-level
// live regions (polite, or assertive for errors), which exist from the first render.
// Toasts never carry tokens; names appear only when the user typed them in this action (§9).
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Button } from 'react-aria-components';
import { useI18n } from '../i18n/I18nProvider';
import { CloseIcon } from './icons';
import { useAnnounce } from './LiveRegions';

export type ToastKind = 'success' | 'info' | 'error';

interface Toast {
  id: number;
  kind: ToastKind;
  text: string;
  traceId: string | undefined;
  count: number;
  createdAt: number;
  /** Closing: the exit transition runs, then the toast is removed (motion.css `.wf-toast`). */
  leaving: boolean;
}

interface ToastContextValue {
  show: (kind: ToastKind, text: string, options?: { traceId?: string | undefined }) => void;
}

const DURATION_MS: Record<ToastKind, number | undefined> = { success: 6000, info: 8000, error: undefined };
const MAX_VISIBLE = 3;
const MERGE_WINDOW_MS = 5000;

const ToastContext = createContext<ToastContextValue | null>(null);

/** Longest exit we wait for; a toast is removed by then even if `transitionend` never fires. */
const EXIT_FALLBACK_MS = 400;

function hasExitTransition(element: HTMLElement | null): boolean {
  if (element === null || typeof getComputedStyle !== 'function') return false;
  return getComputedStyle(element)
    .transitionDuration.split(',')
    .some((duration) => Number.parseFloat(duration) > 0);
}

function ToastItem({ toast, onClose, onRemove }: { toast: Toast; onClose: (id: number) => void; onRemove: (id: number) => void }) {
  const { t, rich } = useI18n();
  const element = useRef<HTMLLIElement>(null);
  const [paused, setPaused] = useState(false);
  const duration = DURATION_MS[toast.kind];

  useEffect(() => {
    if (duration === undefined || paused) return;
    const timer = setTimeout(() => {
      onClose(toast.id);
    }, duration);
    return () => {
      clearTimeout(timer);
    };
    // A merged duplicate (count) restarts the timer.
  }, [duration, paused, onClose, toast.id, toast.count]);

  // Leaving: remove once the exit transition ends (at once without one: reduced to zero, or jsdom).
  useEffect(() => {
    if (!toast.leaving) return;
    if (!hasExitTransition(element.current)) {
      onRemove(toast.id);
      return;
    }
    const timer = setTimeout(() => {
      onRemove(toast.id);
    }, EXIT_FALLBACK_MS);
    return () => {
      clearTimeout(timer);
    };
  }, [toast.leaving, toast.id, onRemove]);

  // A calm card with a coloured status mark at the start; the text stays primary, except errors.
  const mark = toast.kind === 'error' ? 'bg-danger-fg' : toast.kind === 'success' ? 'bg-success-fg' : 'bg-info-fg';

  return (
    <li
      ref={element}
      data-kind={toast.kind}
      data-leaving={toast.leaving || undefined}
      inert={toast.leaving}
      onTransitionEnd={(event) => {
        if (toast.leaving && event.target === event.currentTarget && event.propertyName === 'opacity') onRemove(toast.id);
      }}
      className={`wf-toast pointer-events-auto flex items-start gap-3 rounded-lg border border-line-subtle bg-canvas py-3 ps-4 pe-2 shadow-3 ${
        toast.kind === 'error' ? 'text-danger-fg' : 'text-fg'
      }`}
      onMouseEnter={() => {
        setPaused(true);
      }}
      onMouseLeave={() => {
        setPaused(false);
      }}
      onFocus={() => {
        setPaused(true);
      }}
      onBlur={() => {
        setPaused(false);
      }}
    >
      <span aria-hidden="true" className={`mt-2 size-2 shrink-0 rounded-full ${mark}`} />
      <div className="flex min-w-0 flex-1 flex-col gap-1 pt-1">
        <p>{toast.count > 1 ? t('toast.repeated', { text: toast.text, count: toast.count }) : toast.text}</p>
        {toast.traceId !== undefined && (
          <p className="font-mono text-xs text-fg-muted">{rich('error.reference', { traceId: toast.traceId })}</p>
        )}
      </div>
      <Button
        aria-label={t('toast.close')}
        onPress={() => {
          onClose(toast.id);
        }}
        className="wf-press inline-flex size-control shrink-0 items-center justify-center rounded-md text-fg-muted data-hovered:bg-surface data-hovered:text-fg"
      >
        <CloseIcon />
      </Button>
    </li>
  );
}

export function ToastProvider({ children }: { children: ReactNode }) {
  const { t } = useI18n();
  const announce = useAnnounce();
  const [toasts, setToasts] = useState<Toast[]>([]);
  const nextId = useRef(1);

  const close = useCallback((id: number) => {
    setToasts((current) => current.map((toast) => (toast.id === id ? { ...toast, leaving: true } : toast)));
  }, []);

  const remove = useCallback((id: number) => {
    setToasts((current) => current.filter((toast) => toast.id !== id));
  }, []);

  const show = useCallback<ToastContextValue['show']>(
    (kind, text, options = {}) => {
      const now = Date.now();
      announce(text, kind === 'error' ? 'assertive' : 'polite');
      setToasts((current) => {
        const duplicate = current.find(
          (toast) => !toast.leaving && toast.kind === kind && toast.text === text && now - toast.createdAt < MERGE_WINDOW_MS,
        );
        if (duplicate !== undefined) {
          return current.map((toast) => (toast === duplicate ? { ...toast, count: toast.count + 1, createdAt: now } : toast));
        }
        const toast: Toast = { id: nextId.current++, kind, text, traceId: options.traceId, count: 1, createdAt: now, leaving: false };
        return [...current.filter((item) => !item.leaving), toast].slice(-MAX_VISIBLE);
      });
    },
    [announce],
  );

  const value = useMemo(() => ({ show }), [show]);

  return (
    <ToastContext value={value}>
      {children}
      <section aria-label={t('shell.notifications')} className="pointer-events-none fixed bottom-4 end-0 z-(--wf-z-toast) w-full max-w-narrow px-4">
        {/* The live regions announce; the list itself isn't live, so nothing is read twice. */}
        <ol className="flex flex-col gap-2">
          {toasts.map((toast) => (
            <ToastItem key={toast.id} toast={toast} onClose={close} onRemove={remove} />
          ))}
        </ol>
      </section>
    </ToastContext>
  );
}

export function useToast(): ToastContextValue['show'] {
  const context = useContext(ToastContext);
  if (context === null) throw new Error('useToast must be used inside <ToastProvider>');
  return context.show;
}
