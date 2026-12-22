import { describe, expect, it } from 'vitest';
import tokens from './tokens.css?raw';

/** Declarations of the first rule whose selector matches, as a name → value map. */
function declarations(body: string): Map<string, string> {
  const map = new Map<string, string>();
  for (const declaration of body.split(';')) {
    const separator = declaration.indexOf(':');
    if (separator < 0) continue;
    map.set(declaration.slice(0, separator).trim(), declaration.slice(separator + 1).trim());
  }
  return map;
}

function darkBlocks(css: string): Map<string, string>[] {
  return [...css.matchAll(/\/\* dark-theme:begin[^*]*\*\/\s*[^{]+\{([^}]*)\}/g)].map((match) => declarations(match[1] ?? ''));
}

function lightBlock(css: string): Map<string, string> {
  const match = /^:root\s*\{([^}]*)\}/m.exec(css.replace(/\/\*[\s\S]*?\*\//g, ''));
  return declarations(match?.[1] ?? '');
}

const THEMED = /^--wf-(color|elevation)-/;
const themedNames = (block: Map<string, string>) => [...block.keys()].filter((name) => THEMED.test(name)).sort();

describe('tokens.css', () => {
  it('declares identical values for the explicit dark theme and the OS dark preference', () => {
    const [explicit, system] = darkBlocks(tokens);
    expect(explicit?.size).toBeGreaterThan(25);
    expect(system && Object.fromEntries(system)).toEqual(explicit && Object.fromEntries(explicit));
  });

  it('gives every light color and elevation token a dark value (except elevation.0 = none)', () => {
    const light = themedNames(lightBlock(tokens)).filter((name) => name !== '--wf-elevation-0');
    const [explicit] = darkBlocks(tokens);
    expect(light.length).toBeGreaterThan(25);
    expect(themedNames(explicit ?? new Map<string, string>())).toEqual(light);
  });
});

/** WCAG 2.2 relative luminance of a `#rrggbb` color. */
function luminance(hex: string): number {
  const channels = [1, 3, 5].map((start) => Number.parseInt(hex.slice(start, start + 2), 16) / 255);
  const [r = 0, g = 0, b = 0] = channels.map((c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4));
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast(a: string, b: string): number {
  const [high, low] = [luminance(a), luminance(b)].sort((x, y) => y - x) as [number, number];
  return (high + 0.05) / (low + 0.05);
}

const BACKGROUNDS = ['bg-app', 'bg-canvas', 'bg-surface', 'bg-sunken', 'bg-selected'];
const STATUS = ['success', 'warning', 'danger', 'info'];
const GROUPS = [...Array.from({ length: 10 }, (_, index) => `group-${String(index + 1)}`), 'group-none'];

/** DESIGN_TOKENS §1.3: every pair a screen uses, with its WCAG threshold (text 4.5, non-text 3). */
type Pair = readonly [foreground: string, background: string, needed: number];
const PAIRS: Pair[] = [
  ...BACKGROUNDS.flatMap((bg): Pair[] => [
    ['text-primary', bg, 4.5],
    ['text-secondary', bg, 4.5],
    ['text-accent', bg, 4.5],
    // Every background a control can sit on is paired with the control boundary and the focus ring.
    ['border-strong', bg, 3],
    ['focus-ring', bg, 3],
  ]),
  ['text-on-accent', 'action-primary', 4.5],
  ['text-on-accent', 'action-primary-hover', 4.5],
  ['text-on-danger', 'action-danger', 4.5],
  ['readonly-banner-text', 'readonly-banner-bg', 4.5],
  ['text-primary', 'readonly-banner-bg', 4.5],
  ...STATUS.flatMap((status): Pair[] => [
    [`status-${status}-text`, 'bg-app', 4.5],
    [`status-${status}-text`, 'bg-canvas', 4.5],
    [`status-${status}-text`, 'bg-surface', 4.5],
    [`status-${status}-text`, `status-${status}-subtle`, 4.5],
    ['text-primary', `status-${status}-subtle`, 4.5],
    ['border-strong', `status-${status}-subtle`, 3],
  ]),
  ['action-primary', 'bg-selected', 3],
  // D-121: the relation group dots are non-text marks: 3:1 on every background they sit on.
  ...GROUPS.flatMap((group) => BACKGROUNDS.map((bg): Pair => [group, bg, 3])),
  ['status-warning-text', 'bg-sunken', 3],
];

describe('contrast (WCAG 2.2 AA, DESIGN_TOKENS §1.3)', () => {
  const themes = { light: lightBlock(tokens), dark: darkBlocks(tokens)[0] ?? new Map<string, string>() };
  for (const [theme, block] of Object.entries(themes)) {
    it.each(PAIRS)(`${theme}: %s on %s reaches %d:1`, (foreground, background, needed) => {
      const fg = block.get(`--wf-color-${foreground}`);
      const bg = block.get(`--wf-color-${background}`);
      expect(fg, foreground).toMatch(/^#[0-9a-f]{6}$/);
      expect(bg, background).toMatch(/^#[0-9a-f]{6}$/);
      expect(contrast(fg ?? '', bg ?? '')).toBeGreaterThanOrEqual(needed);
    });
  }
});
