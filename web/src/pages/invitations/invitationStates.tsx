import type { ReactNode } from 'react';
import type { DISPLAY_STATES } from '../../api/invitations';
import { badgeClass } from '../../components/surfaces';
import { AlertIcon, BanIcon, CheckIcon, CircleIcon, EyeIcon, SendIcon } from '../../shell/icons';

type DisplayState = (typeof DISPLAY_STATES)[number];

/**
 * How each invitation display state (INV-3) looks (D-117): a badge tone and an icon, so the state is
 * never told by colour alone (1.4.1); the badge's text names it. The swatch is the dashboard bar's
 * segment colour, matched by the legend next to it.
 */
export const STATE_LOOK: Record<DisplayState, { badge: string; icon: ReactNode }> = {
  NOT_SENT: { badge: badgeClass.neutral, icon: <CircleIcon /> },
  SENDING: { badge: badgeClass.info, icon: <SendIcon /> },
  SENT: { badge: badgeClass.info, icon: <SendIcon /> },
  OPENED: { badge: badgeClass.accent, icon: <EyeIcon /> },
  RESPONDED: { badge: badgeClass.success, icon: <CheckIcon /> },
  FAILED: { badge: badgeClass.warning, icon: <AlertIcon /> },
  REVOKED: { badge: badgeClass.neutral, icon: <BanIcon /> },
};

export const STATE_SWATCH: Record<DisplayState, string> = {
  NOT_SENT: 'bg-line-strong',
  SENDING: 'bg-info-fg/50',
  SENT: 'bg-info-fg',
  OPENED: 'bg-accent',
  RESPONDED: 'bg-success-fg',
  FAILED: 'bg-warning-fg',
  REVOKED: 'bg-fg-muted',
};
