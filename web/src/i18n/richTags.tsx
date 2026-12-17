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
