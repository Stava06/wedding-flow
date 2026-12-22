import type { ReactNode } from 'react';
import { Button, Dialog, Form, Heading, Modal, ModalOverlay } from 'react-aria-components';
import { useI18n } from '../i18n/I18nProvider';
import { dangerButton, primaryButton, secondaryButton } from './buttons';
import { modalClass, overlayClass } from './surfaces';

/**
 * A modal with a small form (bulk tag, move; ACCESSIBILITY_AND_I18N §2.5): a labelled `dialog`,
 * focus moves in and returns to the trigger, Escape closes (not while a request runs). The submit
 * button sits last; Cancel first, so it's the least destructive default.
 */
export function FormDialog({
  isOpen,
  onOpenChange,
  title,
  children,
  submitLabel,
  onSubmit,
  pending = false,
  error,
  destructive = false,
  wide = false,
}: {
  isOpen: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  children: ReactNode;
  submitLabel: string;
  onSubmit: () => void;
  pending?: boolean;
  error?: string | undefined;
  destructive?: boolean;
  wide?: boolean;
}) {
  const { t } = useI18n();
  return (
    <ModalOverlay
      isOpen={isOpen}
      onOpenChange={onOpenChange}
      isDismissable={!pending}
      isKeyboardDismissDisabled={pending}
      className={overlayClass}
    >
      <Modal className={`${modalClass} ${wide ? 'max-w-content' : 'max-w-narrow'}`}>
        <Dialog className="outline-none">
          <Form
            validationBehavior="aria"
            className="flex flex-col gap-4"
            onSubmit={(event) => {
              event.preventDefault();
              onSubmit();
            }}
          >
            <Heading slot="title" className="text-xl font-semibold tracking-tight text-balance">
              {title}
            </Heading>
            <div className="flex flex-col gap-3">{children}</div>
            {error !== undefined && (
              <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
                {error}
              </p>
            )}
            <div className="flex flex-wrap justify-end gap-2 pt-2">
              <Button slot="close" isDisabled={pending} className={secondaryButton}>
                {t('dialog.cancel')}
              </Button>
              <Button type="submit" isPending={pending} className={destructive ? dangerButton : primaryButton}>
                {pending ? t('form.working') : submitLabel}
              </Button>
            </div>
          </Form>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
}

/** A native checkbox with a visible label and a 44 px target (ACCESSIBILITY_AND_I18N §2.1). */
export function CheckboxField({
  label,
  checked,
  onChange,
  disabled = false,
}: {
  label: ReactNode;
  checked: boolean;
  onChange: (checked: boolean) => void;
  disabled?: boolean;
}) {
  return (
    <label className="flex min-h-target-min cursor-default items-center gap-2">
      <input
        type="checkbox"
        className="size-4 shrink-0 accent-accent"
        checked={checked}
        disabled={disabled}
        onChange={(event) => {
          onChange(event.target.checked);
        }}
      />
      <span>{label}</span>
    </label>
  );
}
