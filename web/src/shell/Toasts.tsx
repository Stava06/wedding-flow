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
}

interface ToastContextValue {
  show: (kind: ToastKind, text: string, options?: { traceId?: string | undefined }) => void;
}

const DURATION_MS: Record<ToastKind, number | undefined> = { success: 6000, info: 8000, error: undefined };
const MAX_VISIBLE = 3;
const MERGE_WINDOW_MS = 5000;

const ToastContext = createContext<ToastContextValue | null>(null);

function ToastItem({ toast, onClose }: { toast: Toast; onClose: (id: number) => void }) {
  const { t, rich } = useI18n();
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

  const tone =
    toast.kind === 'error'
      ? 'border-danger-fg bg-danger-subtle text-danger-fg'
      : toast.kind === 'success'
        ? 'border-success-fg bg-success-subtle text-fg'
        : 'border-info-fg bg-info-subtle text-fg';

  return (
    <li
      className={`pointer-events-auto flex items-start gap-3 rounded-md border p-3 shadow-2 ${tone}`}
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
      <div className="flex min-w-0 flex-1 flex-col gap-1">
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
        className="inline-flex size-control shrink-0 items-center justify-center rounded-md text-fg data-hovered:bg-surface"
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
    setToasts((current) => current.filter((toast) => toast.id !== id));
  }, []);

  const show = useCallback<ToastContextValue['show']>(
    (kind, text, options = {}) => {
      const now = Date.now();
      announce(text, kind === 'error' ? 'assertive' : 'polite');
      setToasts((current) => {
        const duplicate = current.find((toast) => toast.kind === kind && toast.text === text && now - toast.createdAt < MERGE_WINDOW_MS);
        if (duplicate !== undefined) {
          return current.map((toast) => (toast === duplicate ? { ...toast, count: toast.count + 1, createdAt: now } : toast));
        }
        const toast: Toast = { id: nextId.current++, kind, text, traceId: options.traceId, count: 1, createdAt: now };
        return [...current, toast].slice(-MAX_VISIBLE);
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
            <ToastItem key={toast.id} toast={toast} onClose={close} />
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
