import { useId, useState, useSyncExternalStore } from 'react';
import { Button, Menu, MenuItem, MenuTrigger, Popover } from 'react-aria-components';
import type { SeatingPlan, TagRef } from '../../api/generated/model';
import { secondaryButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { RadioChoice } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { menuItem, popover } from './GuestChip';
import type { SeatingHistory, StepLabel } from './history';
import { usePollingPause } from './seatingContext';

/** The reset dialogs the toolbar opens (D-110). */
export type ResetDialog = 'all' | 'tag' | 'session';

/** Re-renders when the history's stacks or `busy` change. */
export function useHistoryState(history: SeatingHistory) {
  useSyncExternalStore(history.subscribe, history.snapshot);
  return { busy: history.busy, undo: history.nextUndo, redo: history.nextRedo, count: history.undoCount };
}

/**
 * Back, Forward and "Reset…" (UX.md §6.10, D-110), above every view of the seating page. The
 * buttons name the step they would take ("Undo: seat Dana at Table 4"), or say that there is
 * nothing to take; a hidden hint lists the keyboard shortcuts.
 */
export function HistoryToolbar({
  history,
  describe,
  onUndo,
  onRedo,
  onReset,
}: {
  history: SeatingHistory;
  describe: (label: StepLabel) => string;
  onUndo: () => void;
  onRedo: () => void;
  onReset: (dialog: ResetDialog) => void;
}) {
  const { t, direction } = useI18n();
  const state = useHistoryState(history);
  const [menuOpen, setMenuOpen] = useState(false);
  usePollingPause(menuOpen);
  const hintId = useId();
  const undoLabel = state.undo === undefined ? t('seating.history.undoNone') : t('seating.history.undoLabel', { step: describe(state.undo.label) });
  const redoLabel = state.redo === undefined ? t('seating.history.redoNone') : t('seating.history.redoLabel', { step: describe(state.redo.label) });
  // The arrows point back and forward in the reading direction.
  const back = direction === 'rtl' ? '→' : '←';
  const forward = direction === 'rtl' ? '←' : '→';
  return (
    <div role="toolbar" aria-label={t('seating.history.toolbar')} aria-describedby={hintId} className="flex flex-wrap items-center gap-2">
      <Button
        aria-label={undoLabel}
        aria-keyshortcuts="Control+Z Meta+Z"
        isDisabled={state.undo === undefined || state.busy}
        onPress={onUndo}
        className={secondaryButton}
      >
        <span aria-hidden="true">{back}</span>
        {t('seating.history.undo')}
      </Button>
      <Button
        aria-label={redoLabel}
        aria-keyshortcuts="Control+Shift+Z Meta+Shift+Z Control+Y"
        isDisabled={state.redo === undefined || state.busy}
        onPress={onRedo}
        className={secondaryButton}
      >
        {t('seating.history.redo')}
        <span aria-hidden="true">{forward}</span>
      </Button>
      <MenuTrigger isOpen={menuOpen} onOpenChange={setMenuOpen}>
        <Button isDisabled={state.busy} className={secondaryButton}>
          {t('seating.reset.menu')}
        </Button>
        <Popover placement="bottom start" className={popover}>
          <Menu
            className="outline-none"
            aria-label={t('seating.reset.menuLabel')}
            disabledKeys={state.count === 0 ? ['session'] : []}
            onAction={(key) => {
              if (key === 'all' || key === 'tag' || key === 'session') onReset(key);
            }}
          >
            <MenuItem id="all" className={menuItem}>
              {t('seating.reset.all')}
            </MenuItem>
            <MenuItem id="tag" className={menuItem}>
              {t('seating.reset.byTag')}
            </MenuItem>
            <MenuItem id="session" className={`${menuItem} data-disabled:opacity-60`}>
              {t('seating.reset.session')}
            </MenuItem>
          </Menu>
        </Popover>
      </MenuTrigger>
      <p id={hintId} className="sr-only">
        {t('seating.history.shortcuts')}
      </p>
    </div>
  );
}

/** "Reset all…": unseat everyone, or unseat everyone and delete every table (D-110). Counts from the loaded plan. */
export function ResetAllDialog({
  plan,
  pending,
  onClose,
  onConfirm,
}: {
  plan: SeatingPlan;
  pending: boolean;
  onClose: () => void;
  onConfirm: (deleteTables: boolean) => void;
}) {
  const { t } = useI18n();
  const id = useId();
  const [choice, setChoice] = useState<'unseat' | 'delete'>('unseat');
  const seated = plan.guests.filter((guest) => guest.tableId !== null).length;
  const tables = plan.tables.length;
  return (
    <ConfirmDialog
      isOpen
      onOpenChange={(open) => {
        if (!open && !pending) onClose();
      }}
      title={t('seating.reset.allTitle')}
      confirmLabel={t('seating.reset.confirm')}
      pending={pending}
      onConfirm={() => {
        onConfirm(choice === 'delete');
      }}
    >
      <RadioChoice
        id={id}
        label={t('seating.reset.choice')}
        value={choice}
        onChange={(value) => {
          setChoice(value === 'delete' ? 'delete' : 'unseat');
        }}
        choices={[
          { id: 'unseat', label: t('seating.reset.unseatAll') },
          { id: 'delete', label: t('seating.reset.deleteAll') },
        ]}
      />
      <p>{choice === 'delete' ? t('seating.reset.deleteAllHelp', { count: seated, tables }) : t('seating.reset.unseatAllHelp', { count: seated })}</p>
      <p className="text-sm text-fg-muted">{t('seating.reset.venueStays')}</p>
    </ConfirmDialog>
  );
}

/** The tags of the seated guests, by name, with how many seated guests have each. */
export function seatedTags(plan: SeatingPlan, locale: string): { tag: TagRef; seated: number }[] {
  const counts = new Map<string, { tag: TagRef; seated: number }>();
  for (const guest of plan.guests) {
    if (guest.tableId === null) continue;
    for (const tag of guest.tags) {
      const entry = counts.get(tag.id) ?? { tag, seated: 0 };
      entry.seated += 1;
      counts.set(tag.id, entry);
    }
  }
  const collator = new Intl.Collator(locale, { sensitivity: 'base', numeric: true });
  return [...counts.values()].sort((a, b) => collator.compare(a.tag.name, b.tag.name));
}

/** "Reset by tag…": only the tag's seated guests become unseated; tables stay (D-110). */
export function ResetByTagDialog({
  plan,
  pending,
  onClose,
  onConfirm,
}: {
  plan: SeatingPlan;
  pending: boolean;
  onClose: () => void;
  onConfirm: (tag: TagRef) => void;
}) {
  const { t, locale } = useI18n();
  const id = useId();
  const tags = seatedTags(plan, locale);
  const [selected, setSelected] = useState(tags[0]?.tag.id);
  const entry = tags.find((candidate) => candidate.tag.id === selected);
  return (
    <ConfirmDialog
      isOpen
      onOpenChange={(open) => {
        if (!open && !pending) onClose();
      }}
      title={t('seating.reset.tagTitle')}
      {...(entry === undefined
        ? {}
        : {
            confirmLabel: t('seating.reset.confirm'),
            onConfirm: () => {
              onConfirm(entry.tag);
            },
          })}
      pending={pending}
    >
      {tags.length === 0 ? (
        <p>{t('seating.reset.tagNone')}</p>
      ) : (
        <>
          <RadioChoice
            id={id}
            label={t('seating.reset.tagLabel')}
            value={selected ?? ''}
            onChange={setSelected}
            help={t('seating.reset.tagHelp')}
            choices={tags.map(({ tag }) => ({ id: tag.id, label: tag.name }))}
          />
          <p>{t('seating.reset.tagCount', { count: entry?.seated ?? 0 })}</p>
        </>
      )}
    </ConfirmDialog>
  );
}

/** "Undo this session's changes…": every step of the history, newest first (D-110). */
export function UndoSessionDialog({ count, pending, onClose, onConfirm }: { count: number; pending: boolean; onClose: () => void; onConfirm: () => void }) {
  const { t } = useI18n();
  return (
    <ConfirmDialog
      isOpen
      onOpenChange={(open) => {
        if (!open && !pending) onClose();
      }}
      title={t('seating.reset.sessionTitle')}
      confirmLabel={t('seating.reset.sessionConfirm', { count })}
      pending={pending}
      onConfirm={onConfirm}
    >
      <p>{t('seating.reset.sessionBody', { count })}</p>
    </ConfirmDialog>
  );
}
