import { describe, expect, it } from 'vitest';
import tokens from './tokens.css?raw';

function darkBlocks(css: string): string[] {
  const blocks = [...css.matchAll(/\/\* dark-theme:begin[^*]*\*\/\s*[^{]+\{([^}]*)\}/g)].map((match) => match[1] ?? '');
  return blocks.map((body) =>
    body
      .split(';')
      .map((declaration) => declaration.trim())
      .filter(Boolean)
      .sort()
      .join(';'),
  );
}

describe('tokens.css', () => {
  it('declares identical values for the explicit dark theme and the OS dark preference', () => {
    const [explicit, system] = darkBlocks(tokens);
    expect(explicit).toBeDefined();
    expect(explicit?.length).toBeGreaterThan(100);
    expect(system).toBe(explicit);
  });
});
