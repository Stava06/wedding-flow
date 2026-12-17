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
