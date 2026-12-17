import type { ReactNode } from 'react';

/** Argument values of plain-text messages. */
export type MessageValues = Record<string, string | number | Date>;
/** Argument values of rich messages: primitives or React nodes. */
export type RichValues = Record<string, string | number | Date | ReactNode | ((chunks: ReactNode[]) => ReactNode)>;

/**
 * Rich-text tags every message may use (ACCESSIBILITY_AND_I18N §3.4, §4.2): user values are wrapped
 * in `<bdi>{name}</bdi>` in the catalog, so translators never handle bidi isolation by hand.
 */
export const RICH_TAGS = {
  bdi: (chunks: ReactNode[]) => <bdi>{chunks}</bdi>,
  b: (chunks: ReactNode[]) => <b>{chunks}</b>,
};

/** Unicode FIRST STRONG ISOLATE / POP DIRECTIONAL ISOLATE: the plain-text form of `<bdi>` (UAX #9). */
const FSI = '\u2068';
const PDI = '\u2069';

/**
 * The same tags for plain-text messages (`t()`: titles, `aria-label`s). react-intl falls back to the
 * raw ICU source when a message has a tag without a value, so `t()` always passes these: `<bdi>`
 * becomes a Unicode isolate and `<b>` plain text, and the result stays a string.
 */
export const PLAIN_TAGS = {
  bdi: (chunks: string[]) => `${FSI}${chunks.join('')}${PDI}`,
  b: (chunks: string[]) => chunks.join(''),
};
