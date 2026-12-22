// The toast exit path with motion on (PR #107 review follow-up). jsdom reports no transitions, so the
// other tests only reach the "remove at once" branch; here `getComputedStyle` reports a 200 ms exit,
// as the browser does with motion.css, and fake timers drive the auto-dismiss and the fallback.
import { act, fireEvent, render, screen } from '@testing-library/react';
import { useEffect } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { I18nProvider } from '../i18n/I18nProvider';
import { LiveRegionProvider } from './LiveRegions';
import { ToastProvider, useToast, type ToastKind } from './Toasts';

const SUCCESS_MS = 6000;
const EXIT_FALLBACK_MS = 400;

let show: (kind: ToastKind, text: string) => void = () => undefined;

function Capture() {
  const toast = useToast();
  useEffect(() => {
    show = toast;
  }, [toast]);
  return null;
}

function renderToasts() {
  render(
    <I18nProvider>
      <LiveRegionProvider>
        <ToastProvider>
          <Capture />
        </ToastProvider>
      </LiveRegionProvider>
    </I18nProvider>,
  );
}

/** The toast's list item, found by its text (the live regions repeat the text, so scope to the list). */
function toast(text: string): HTMLElement | null {
  const region = screen.getByRole('region', { name: 'Notifications' });
  return Array.from(region.querySelectorAll('li')).find((item) => item.textContent.includes(text)) ?? null;
}

beforeEach(() => {
  vi.useFakeTimers();
  const real = window.getComputedStyle.bind(window);
  // A toast's exit transition, as motion.css gives it outside reduced motion and the E2E motion-off hook.
  vi.spyOn(window, 'getComputedStyle').mockImplementation((element, pseudo) => {
    const style = real(element, pseudo);
    if (!(element instanceof HTMLElement) || !element.classList.contains('wf-toast')) return style;
    return new Proxy(style, {
      get: (target, property) => (property === 'transitionDuration' ? '0.2s, 0.2s' : Reflect.get(target, property, target) as unknown),
    });
  });
  renderToasts();
});

afterEach(() => {
  vi.useRealTimers();
  // The getComputedStyle spy must not leak into the next test file's run in this worker.
  vi.restoreAllMocks();
});

describe('toast exit with motion on (motion.css `.wf-toast[data-leaving]`)', () => {
  it('stays inert and marked leaving while it fades, then goes after the fallback', () => {
    act(() => {
      show('success', 'Saved');
    });
    act(() => {
      vi.advanceTimersByTime(SUCCESS_MS);
    });
    const leaving = toast('Saved');
    expect(leaving).not.toBeNull();
    expect(leaving).toHaveAttribute('data-leaving');
    expect(leaving).toHaveAttribute('inert');

    act(() => {
      vi.advanceTimersByTime(EXIT_FALLBACK_MS - 1);
    });
    expect(toast('Saved')).not.toBeNull();
    act(() => {
      vi.advanceTimersByTime(1);
    });
    expect(toast('Saved')).toBeNull();
  });

  it('goes as soon as its opacity transition ends, not on another property', () => {
    act(() => {
      show('success', 'Saved');
    });
    act(() => {
      vi.advanceTimersByTime(SUCCESS_MS);
    });
    const leaving = toast('Saved');
    if (leaving === null) throw new Error('no leaving toast');
    fireEvent.transitionEnd(leaving, { propertyName: 'transform' });
    expect(toast('Saved')).not.toBeNull();
    fireEvent.transitionEnd(leaving, { propertyName: 'opacity' });
    expect(toast('Saved')).toBeNull();
  });

  it('a new toast drops the one that is leaving at once', () => {
    act(() => {
      show('success', 'Saved');
    });
    act(() => {
      vi.advanceTimersByTime(SUCCESS_MS);
    });
    expect(toast('Saved')).toHaveAttribute('data-leaving');
    act(() => {
      show('info', 'Copied');
    });
    expect(toast('Saved')).toBeNull();
    expect(toast('Copied')).not.toHaveAttribute('data-leaving');
  });
});
