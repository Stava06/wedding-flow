/**
 * Matches text from `t()`, whose user values are wrapped in Unicode isolates (FSI…PDI, the plain-text
 * form of `<bdi>`, src/i18n/richTags.tsx). Usable as a text matcher and as a role `name`.
 */
export function plain(expected: string) {
  return (text: string) => text.replace(/[\u2068\u2069]/g, '') === expected;
}

/** Matches a paragraph by its whole text, across the `<b>`/`<bdi>` elements of a `rich()` message. */
export function paragraph(expected: string) {
  return (_content: string, element: Element | null) => element?.tagName === 'P' && element.textContent === expected;
}

/** A regex for `text` from `t()`, with or without Unicode isolates around any part (as e2e/fixtures.ts). */
export function isolated(text: string): RegExp {
  const escaped = Array.from(text)
    .map((c) => c.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
    .join('[\\u2068\\u2069]*');
  return new RegExp(`[\\u2068\\u2069]*${escaped}[\\u2068\\u2069]*`);
}
