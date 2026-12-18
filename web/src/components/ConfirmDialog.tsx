import type { ReactNode } from 'react';
import { Button, Dialog, Heading, Modal, ModalOverlay } from 'react-aria-components';
import { useI18n } from '../i18n/I18nProvider';
import { dangerButton, primaryButton, secondaryButton } from './buttons';

/**
 * A confirmation (ACCESSIBILITY_AND_I18N §2.5): `alertdialog` for destructive actions, focus on the
 * least destructive button (Cancel, first in the DOM), Escape closes, focus returns to the trigger.
 * With no `onConfirm` it only explains (a "Close" button), e.g. why the last owner can't leave.
 */
export function ConfirmDialog({
  isOpen,
  onOpenChange,
  title,
  children,
  confirmLabel,
  onConfirm,
  destructive = true,
  pending = false,
  error,
}: {
  isOpen: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  children: ReactNode;
  confirmLabel?: string;
  onConfirm?: () => void;
  destructive?: boolean;
  pending?: boolean;
  /** An error from the last attempt, shown inside the dialog. */
  error?: string | undefined;
}) {
  const { t } = useI18n();
  return (
    <ModalOverlay
      isOpen={isOpen}
      onOpenChange={onOpenChange}
      isDismissable={!pending}
      className="fixed inset-0 z-(--wf-z-dialog) flex items-center justify-center bg-sunken/80 p-4"
    >
      <Modal className="w-full max-w-narrow rounded-lg bg-canvas p-6 shadow-3">
        <Dialog role={onConfirm === undefined ? 'dialog' : 'alertdialog'} className="flex flex-col gap-4 outline-none">
          <Heading slot="title" className="text-xl font-semibold">
            {title}
          </Heading>
          <div className="flex flex-col gap-2">{children}</div>
          {error !== undefined && (
            <p role="alert" className="text-danger-fg">
              {error}
            </p>
          )}
          <div className="flex flex-wrap justify-end gap-2">
            <Button slot="close" autoFocus isDisabled={pending} className={secondaryButton}>
              {onConfirm === undefined ? t('dialog.close') : t('dialog.cancel')}
            </Button>
            {onConfirm !== undefined && confirmLabel !== undefined && (
              <Button onPress={onConfirm} isPending={pending} className={destructive ? dangerButton : primaryButton}>
                {pending ? t('form.working') : confirmLabel}
              </Button>
            )}
          </div>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
}
