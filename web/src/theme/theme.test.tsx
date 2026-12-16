import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderApp } from '../test/renderApp';
import { applyTheme, readThemePreference, THEME_STORAGE_KEY } from './theme';

async function chooseTheme(label: string) {
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Account menu' }));
  const menu = await screen.findByRole('menu');
  await user.click(within(menu).getByRole('menuitemradio', { name: label }));
}

describe('theme switching (D-56)', () => {
  it('applies and stores the dark theme chosen in the account menu', async () => {
    renderApp('/weddings');

    await chooseTheme('Dark');

    expect(document.documentElement).toHaveAttribute('data-theme', 'dark');
    expect(localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark');
  });

  it('returns to the OS preference when System is chosen', async () => {
    localStorage.setItem(THEME_STORAGE_KEY, 'light');
    applyTheme(readThemePreference());
    renderApp('/weddings');
    expect(document.documentElement).toHaveAttribute('data-theme', 'light');

    await chooseTheme('System');

    expect(document.documentElement).not.toHaveAttribute('data-theme');
    expect(localStorage.getItem(THEME_STORAGE_KEY)).toBeNull();
  });

  it('marks the current preference as checked', async () => {
    localStorage.setItem(THEME_STORAGE_KEY, 'dark');
    renderApp('/weddings');
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'Account menu' }));

    expect(within(await screen.findByRole('menu')).getByRole('menuitemradio', { name: 'Dark' })).toHaveAttribute('aria-checked', 'true');
  });

  it('ignores an unknown stored value', () => {
    localStorage.setItem(THEME_STORAGE_KEY, 'neon');
    expect(readThemePreference()).toBe('system');
  });
});
