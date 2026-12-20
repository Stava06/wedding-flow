// A versioned edit form's state (UX.md §8.1): base (as loaded), mine (the inputs), and after a
// 409 `stale-version` the merge with theirs, field conflicts and the banner. Used by the household
// details and the guest panel; the wedding details keep their own copy (slice 7.2).
import { useCallback, useState, type ReactNode } from 'react';
import { Button } from 'react-aria-components';
import { rowButton } from '../../components/buttons';
import { useI18n } from '../../i18n/I18nProvider';
import { changedFields, mergeValues } from './guestForms';

export type Banner = 'merged' | 'conflicts' | 'deleted' | undefined;

export function useVersionedForm<F extends string>(fields: readonly F[], initial: Record<F, string>, initialVersion: number) {
  const [base, setBase] = useState(initial);
  const [values, setValues] = useState(initial);
  const [version, setVersion] = useState(initialVersion);
  const [conflicts, setConflicts] = useState<Partial<Record<F, string>>>({});
  const [banner, setBanner] = useState<Banner>();

  const dirty = changedFields(fields, base, values).length > 0;

  /** After a successful save, or when the record changed on the server while the form was clean. */
  const reset = useCallback((next: Record<F, string>, nextVersion: number) => {
    setBase(next);
    setValues(next);
    setVersion(nextVersion);
    setConflicts({});
    setBanner(undefined);
  }, []);

  /** The 409 merge: theirs becomes the base and its version the form's (§8.1 step 4). */
  const merge = useCallback(
    (theirs: Record<F, string>, theirVersion: number) => {
      const merged = mergeValues(fields, base, values, theirs);
      setBase(theirs);
      setVersion(theirVersion);
      setValues(merged.values);
      setConflicts(Object.fromEntries(merged.conflicts.map((field) => [field, theirs[field]])) as Partial<Record<F, string>>);
      setBanner(merged.conflicts.length > 0 ? 'conflicts' : 'merged');
    },
    [fields, base, values],
  );

  const resolve = (field: F, useTheirs: boolean) => {
    const theirs = conflicts[field];
    if (useTheirs && theirs !== undefined) setValues((current) => ({ ...current, [field]: theirs }));
    const remaining = Object.fromEntries(Object.entries(conflicts).filter(([candidate]) => candidate !== field)) as Partial<Record<F, string>>;
    setConflicts(remaining);
    if (Object.keys(remaining).length === 0) setBanner('merged');
  };

  const setField = (field: F, value: string) => {
    setValues((current) => ({ ...current, [field]: value }));
  };

  return { base, values, setValues, setField, version, dirty, conflicts, banner, setBanner, reset, merge, resolve };
}

/** "Their value: …" with "Use theirs" / "Keep mine" under a conflicted field (§8.1 step 3). */
export function ConflictNote({ theirs, onResolve }: { theirs: string | undefined; onResolve: (useTheirs: boolean) => void }) {
  const { t, rich } = useI18n();
  if (theirs === undefined) return null;
  return (
    <div className="flex flex-wrap items-center gap-2 rounded-md border border-warning-fg bg-warning-subtle p-2 text-sm">
      <p className="text-warning-fg">{rich('conflict.theirValue', { value: theirs === '' ? t('form.notSet') : theirs })}</p>
      <Button
        onPress={() => {
          onResolve(true);
        }}
        className={rowButton}
      >
        {t('conflict.useTheirs')}
      </Button>
      <Button
        onPress={() => {
          onResolve(false);
        }}
        className={rowButton}
      >
        {t('conflict.keepMine')}
      </Button>
    </div>
  );
}

/** The 409 banner (`role="alert"`, focused by the caller). */
export function ConflictBanner({ banner, texts, children }: { banner: Banner; texts: Record<'merged' | 'conflicts' | 'deleted', string>; children?: ReactNode }) {
  if (banner === undefined) return null;
  return (
    <div tabIndex={-1} role="alert" className="flex flex-col gap-2 rounded-md border border-warning-fg bg-warning-subtle p-4 text-warning-fg">
      <p>{texts[banner]}</p>
      {children}
    </div>
  );
}
