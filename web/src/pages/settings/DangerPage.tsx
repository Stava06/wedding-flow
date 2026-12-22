import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Button, CheckboxButton, CheckboxField, Form } from 'react-aria-components';
import { useNavigate } from 'react-router';
import { getGetWeddingQueryKey, useCancelWedding, useDeleteWedding } from '../../api/generated/endpoints/wedding/wedding';
import { ApiProblemError } from '../../api/http/problem';
import { mapFieldErrors } from '../../api/problemMessages';
import { useRefresh } from '../../api/weddings';
import { dangerButton, rowButton } from '../../components/buttons';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { SettingsBreadcrumb, SettingsNav } from './SettingsNav';

const cardClass = 'flex max-w-narrow flex-col gap-4 rounded-lg border border-danger-fg/40 bg-canvas p-5 shadow-1';

/** Cancel (UX.md §6.13, flow §10.8): `PLANNING` only, irreversible; a ticked box enables the button. */
function CancelCard() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const cancel = useCancelWedding();
  const [understood, setUnderstood] = useState(false);
  const [message, setMessage] = useState<string>();

  if (!permissions.canCancel) {
    return (
      <section aria-labelledby="cancel-heading" className={cardClass}>
        <h2 id="cancel-heading" className="text-lg font-medium">
          {t('danger.cancel.heading')}
        </h2>
        <p>{wedding.status === 'CANCELLED' ? t('danger.cancel.alreadyCancelled') : t('danger.cancel.notPlanning')}</p>
      </section>
    );
  }

  return (
    <section aria-labelledby="cancel-heading" className={cardClass}>
      <h2 id="cancel-heading" className="text-lg font-medium">
        {t('danger.cancel.heading')}
      </h2>
      <ul className="flex list-disc flex-col gap-1 ps-6">
        <li>{t('danger.cancel.irreversible')}</li>
        <li>{t('danger.cancel.links')}</li>
        <li>{t('danger.cancel.invites')}</li>
        <li>{t('danger.cancel.readOnly')}</li>
        <li>{t('danger.cancel.anonymized')}</li>
      </ul>
      <CheckboxField isSelected={understood} onChange={setUnderstood}>
        <CheckboxButton className="group flex min-h-target-min items-center gap-2">
        <span
          aria-hidden="true"
          className="inline-flex size-4 items-center justify-center rounded-sm border border-line-strong group-data-selected:border-accent group-data-selected:bg-accent"
        >
          {understood && <span className="text-xs text-on-accent">✓</span>}
        </span>
          {t('danger.cancel.understand')}
        </CheckboxButton>
      </CheckboxField>
      {message !== undefined && (
        <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
          {message}
        </p>
      )}
      <div>
        <Button
          className={dangerButton}
          // aria-disabled, not disabled: still focusable, with the reason next to it (§2.1).
          aria-disabled={!understood || undefined}
          aria-describedby={understood ? undefined : 'cancel-reason'}
          isPending={cancel.isPending}
          onPress={() => {
            if (!understood) return;
            setMessage(undefined);
            cancel.mutate(
              { weddingId: wedding.id, data: { version: wedding.version } },
              {
                onSuccess: (cancelled) => {
                  queryClient.setQueryData(getGetWeddingQueryKey(cancelled.id), cancelled);
                  void refresh.wedding(wedding.id);
                  void refresh.me();
                  setUnderstood(false);
                  toast('success', t('danger.cancel.done', { name: cancelled.displayName }));
                },
                onError: (error) => {
                  setUnderstood(false);
                  if (error instanceof ApiProblemError && error.code === 'STALE_VERSION') {
                    setMessage(t('danger.cancel.stale'));
                    void refresh.wedding(wedding.id);
                    return;
                  }
                  if (error instanceof ApiProblemError && error.code === 'WEDDING_NOT_PLANNING') {
                    setMessage(t('danger.cancel.notPlanning'));
                    void refresh.wedding(wedding.id);
                    return;
                  }
                  onActionError(error);
                },
              },
            );
          }}
        >
          {cancel.isPending ? t('form.working') : t('danger.cancel.button')}
        </Button>
        {!understood && (
          <p id="cancel-reason" className="mt-1 text-sm text-fg-muted">
            {t('danger.cancel.tickFirst')}
          </p>
        )}
      </div>
    </section>
  );
}

/**
 * Delete (§6.13): typed confirmation of the display name with a copy button (§2.5). The client
 * compares first (trimmed, case-sensitive, the API's rule); the server's CONFIRMATION_MISMATCH maps
 * to the same field. On 204 → `/app` with a toast.
 */
function DeleteCard() {
  const { t, rich } = useI18n();
  const { wedding } = useCurrentWedding();
  const navigate = useNavigate();
  const refresh = useRefresh();
  const toast = useToast();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const remove = useDeleteWedding();
  const [typed, setTyped] = useState('');
  const [error, setError] = useState<string>();

  const submit = () => {
    if (typed.trim() !== wedding.displayName.trim()) {
      setError(t('danger.delete.mismatch'));
      return;
    }
    remove.mutate(
      { weddingId: wedding.id, data: { confirmName: typed.trim() } },
      {
        onSuccess: () => {
          toast('success', t('danger.delete.done', { name: wedding.displayName }));
          void navigate('/app', { replace: true });
          refresh.forget(wedding.id);
          void refresh.me();
        },
        onError: (failure) => {
          const code = mapFieldErrors(failure, ['confirmName'] as const).fields.confirmName;
          if (code === 'CONFIRMATION_MISMATCH') setError(t('danger.delete.mismatch'));
          else onActionError(failure);
        },
      },
    );
  };

  return (
    <section aria-labelledby="delete-heading" className={cardClass}>
      <h2 id="delete-heading" className="text-lg font-medium">
        {t('danger.delete.heading')}
      </h2>
      <p>{t('danger.delete.body')}</p>
      <p>{t('danger.delete.audit')}</p>
      <Form
        validationBehavior="aria"
        className="flex flex-col gap-3"
        onSubmit={(event) => {
          event.preventDefault();
          submit();
        }}
      >
        <div className="flex flex-wrap items-center gap-2">
          <p>{rich('danger.delete.instruction', { name: wedding.displayName })}</p>
          <Button
            className={rowButton}
            aria-label={t('danger.delete.copyName')}
            onPress={() => {
              void navigator.clipboard.writeText(wedding.displayName).then(() => {
                announce(t('session.expired.copied'));
              });
            }}
          >
            {t('danger.delete.copy')}
          </Button>
        </div>
        <TextInput
          id="delete-confirm"
          label={t('danger.delete.label')}
          value={typed}
          onChange={(value) => {
            setTyped(value);
            setError(undefined);
          }}
          error={error}
          required
        />
        <div>
          <Button type="submit" isPending={remove.isPending} className={dangerButton}>
            {remove.isPending ? t('form.working') : t('danger.delete.button')}
          </Button>
        </div>
      </Form>
    </section>
  );
}

/** `/weddings/:wid/settings/danger` (UX.md §6.13), owners only; others get "no access". */
export function DangerPage() {
  const { t } = useI18n();
  const { permissions } = useCurrentWedding();
  return (
    <Page titleKey="danger.title" back={<SettingsBreadcrumb current="danger.title" />}>
      <SettingsNav />
      {permissions.canSeeDanger ? (
        <>
          <CancelCard />
          <DeleteCard />
        </>
      ) : (
        <p>{t('error.noAccessPage')}</p>
      )}
    </Page>
  );
}
