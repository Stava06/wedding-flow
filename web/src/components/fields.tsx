// Form fields (ACCESSIBILITY_AND_I18N §2.2): a visible label above the field, "(required)" in the
// label text, help and error text linked by aria-describedby (React Aria), aria-invalid on error.
// `validationBehavior="aria"`: the browser's own validation bubbles never block a submit; the
// form validates first and shows the catalog's texts (UX.md §7 rule 1).
import { type ClipboardEvent, type KeyboardEvent, type ReactNode, useRef } from 'react';
import {
  Button,
  ComboBox,
  FieldError,
  Input,
  Label,
  ListBox,
  ListBoxItem,
  Popover,
  RadioButton,
  RadioField,
  RadioGroup,
  Select,
  SelectValue,
  Text,
  TextArea,
  TextField,
} from 'react-aria-components';
import { useI18n } from '../i18n/I18nProvider';
import { CheckIcon, ChevronDownIcon, SearchIcon } from '../shell/icons';
import { useAnnounce } from '../shell/LiveRegions';

export const fieldId = (form: string, name: string) => `${form}-${name}`;

// Calm fields: the boundary is `border.strong` (3:1, 1.4.11); hover darkens it, focus adds the ring.
export const inputClass =
  'min-h-control w-full rounded-md border border-line-strong bg-canvas px-3 text-fg shadow-1 placeholder:text-fg-muted data-hovered:border-fg-muted data-focused:border-accent data-invalid:border-danger-fg data-disabled:opacity-55';
const labelClass = 'text-sm font-medium';
const helpClass = 'text-sm text-fg-muted';
const errorClass = 'text-sm text-danger-fg';

function FieldLabel({ label, required }: { label: string; required: boolean | undefined }) {
  const { t } = useI18n();
  return (
    <Label className={labelClass}>
      {label}
      {required === true && <span className="text-fg-muted"> {t('form.required')}</span>}
    </Label>
  );
}

interface CommonProps {
  id: string;
  label: string;
  value: string;
  onChange: (value: string) => void;
  error?: string | undefined;
  help?: ReactNode;
  required?: boolean;
  maxLength?: number;
  /** Not editable but still focusable and read out (e.g. while a save is in flight). */
  readOnly?: boolean;
}

export function TextInput({
  id,
  label,
  value,
  onChange,
  error,
  help,
  required,
  maxLength,
  type = 'text',
  dir = 'auto',
  inputMode,
  autoComplete = 'off',
  onBlur,
  onKeyDown,
  onPaste,
  readOnly = false,
}: CommonProps & {
  type?: 'text' | 'email' | 'date' | 'time' | 'number';
  dir?: 'auto' | 'ltr';
  inputMode?: 'text' | 'email' | 'numeric' | 'tel';
  autoComplete?: string;
  onBlur?: () => void;
  /** For list editors: Enter in the last row adds a row. */
  onKeyDown?: (event: KeyboardEvent<HTMLInputElement>) => void;
  /** For list editors: pasting several lines fills several rows. */
  onPaste?: (event: ClipboardEvent<HTMLInputElement>) => void;
}) {
  return (
    <TextField
      id={id}
      value={value}
      onChange={onChange}
      isInvalid={error !== undefined}
      isRequired={required ?? false}
      validationBehavior="aria"
      type={type}
      isReadOnly={readOnly}
      {...(onBlur === undefined ? {} : { onBlur })}
      {...(inputMode === undefined ? {} : { inputMode })}
      autoComplete={autoComplete}
      className="flex flex-col gap-1"
    >
      <FieldLabel label={label} required={required} />
      <Input
        dir={dir}
        className={inputClass}
        {...(maxLength === undefined ? {} : { maxLength })}
        {...(onKeyDown === undefined ? {} : { onKeyDown })}
        {...(onPaste === undefined ? {} : { onPaste })}
      />
      {help !== undefined && (
        <Text slot="description" className={helpClass}>
          {help}
        </Text>
      )}
      <FieldError className={errorClass}>{error}</FieldError>
    </TextField>
  );
}

/**
 * A list toolbar's search box (design part B): a magnifier inside the field and the label as the
 * placeholder, so it sits on one line with the filters. The label is still the accessible name (it
 * is visually hidden, not removed), and the help text (e.g. "Type at least 2 letters") shows below.
 * The one documented exception to "a visible label above the field" (ACCESSIBILITY_AND_I18N §2.2):
 * the magnifier and the placeholder say what the field is, the pattern every search box uses.
 */
export function SearchInput({
  id,
  label,
  value,
  onChange,
  help,
  maxLength,
}: {
  id: string;
  label: string;
  value: string;
  onChange: (value: string) => void;
  help?: ReactNode;
  maxLength?: number;
}) {
  return (
    <TextField id={id} value={value} onChange={onChange} className="relative flex min-w-0 flex-col gap-1">
      <Label className="sr-only">{label}</Label>
      <span aria-hidden="true" className="pointer-events-none absolute inset-y-0 start-3 flex h-control items-center text-fg-muted">
        <SearchIcon />
      </span>
      <Input
        dir="auto"
        placeholder={label}
        autoComplete="off"
        className={`${inputClass} ps-[2.25rem]`}
        {...(maxLength === undefined ? {} : { maxLength })}
      />
      {help !== undefined && (
        <Text slot="description" className={helpClass}>
          {help}
        </Text>
      )}
    </TextField>
  );
}

/** Long text with a "123 / 2,000" counter, spoken politely only at 80 %, 100 % and when over (§2.2). */
export function TextAreaInput({
  id,
  label,
  value,
  onChange,
  error,
  help,
  required,
  maxLength,
  readOnly = false,
  placeholder,
}: CommonProps & { placeholder?: string }) {
  const { t } = useI18n();
  const announce = useAnnounce();
  const lastBand = useRef(0);
  const band = (length: number) => {
    if (maxLength === undefined) return 0;
    if (length > maxLength) return 3;
    if (length === maxLength) return 2;
    return length >= maxLength * 0.8 ? 1 : 0;
  };
  return (
    <TextField
      id={id}
      value={value}
      onChange={(next) => {
        onChange(next);
        const nextBand = band(next.length);
        if (nextBand > lastBand.current && maxLength !== undefined) {
          announce(t('form.counter', { count: next.length, max: maxLength }));
        }
        lastBand.current = nextBand;
      }}
      isInvalid={error !== undefined}
      isRequired={required ?? false}
      isReadOnly={readOnly}
      validationBehavior="aria"
      className="flex flex-col gap-1"
    >
      <FieldLabel label={label} required={required} />
      <TextArea dir="auto" rows={5} className={`${inputClass} py-2`} {...(placeholder === undefined ? {} : { placeholder })} />
      <div className="flex flex-wrap justify-between gap-2">
        {help !== undefined && (
          <Text slot="description" className={helpClass}>
            {help}
          </Text>
        )}
        {maxLength !== undefined && (
          <span aria-hidden="true" className={`ms-auto text-sm ${value.length > maxLength ? 'text-danger-fg' : 'text-fg-muted'}`}>
            {t('form.counter', { count: value.length, max: maxLength })}
          </span>
        )}
      </div>
      <FieldError className={errorClass}>{error}</FieldError>
    </TextField>
  );
}

export interface Choice {
  id: string;
  label: string;
  lang?: string;
}

export function RadioChoice({
  id,
  label,
  value,
  onChange,
  choices,
  error,
  help,
  readOnly = false,
}: Omit<CommonProps, 'maxLength' | 'required'> & { choices: readonly Choice[] }) {
  return (
    <RadioGroup
      id={id}
      value={value}
      onChange={onChange}
      isReadOnly={readOnly}
      isInvalid={error !== undefined}
      validationBehavior="aria"
      className="flex flex-col gap-1"
    >
      <Label className={labelClass}>{label}</Label>
      <div className="flex flex-wrap gap-4">
        {choices.map((choice) => (
          <RadioField key={choice.id} value={choice.id}>
            <RadioButton
              {...(choice.lang === undefined ? {} : { lang: choice.lang })}
              className="group flex min-h-target-min cursor-default items-center gap-2"
            >
              <span
                aria-hidden="true"
                className="inline-flex size-5 items-center justify-center rounded-full border border-line-strong bg-canvas group-data-hovered:border-fg-muted group-data-selected:border-accent"
              >
                <span className="hidden size-3 rounded-full bg-accent group-data-selected:inline-block" />
              </span>
              {choice.label}
            </RadioButton>
          </RadioField>
        ))}
      </div>
      {help !== undefined && (
        <Text slot="description" className={helpClass}>
          {help}
        </Text>
      )}
      <FieldError className={errorClass}>{error}</FieldError>
    </RadioGroup>
  );
}

/** A searchable list (time zone, currency; ACCESSIBILITY_AND_I18N §4.4). */
export function SearchableSelect({
  id,
  label,
  value,
  onChange,
  options,
  error,
  help,
  required,
  readOnly = false,
  dir = 'ltr',
}: Omit<CommonProps, 'maxLength'> & { options: readonly Choice[]; dir?: 'auto' | 'ltr' }) {
  const { t } = useI18n();
  return (
    <ComboBox
      id={id}
      value={value === '' ? null : value}
      onChange={(key) => {
        onChange(key === null ? '' : String(key));
      }}
      defaultItems={options}
      isReadOnly={readOnly}
      isInvalid={error !== undefined}
      isRequired={required ?? false}
      validationBehavior="aria"
      menuTrigger="focus"
      className="flex flex-col gap-1"
    >
      <FieldLabel label={label} required={required} />
      <div className="flex gap-1">
        <Input dir={dir} className={inputClass} />
        <Button
          aria-label={t('form.showOptions')}
          className="wf-press inline-flex size-control shrink-0 items-center justify-center rounded-md border border-line-strong bg-canvas text-fg-muted shadow-1 data-hovered:text-fg"
        >
          <ChevronDownIcon />
        </Button>
      </div>
      {help !== undefined && (
        <Text slot="description" className={helpClass}>
          {help}
        </Text>
      )}
      <FieldError className={errorClass}>{error}</FieldError>
      <Popover
        maxHeight={320}
        className="z-(--wf-z-popover) w-(--trigger-width) max-w-[calc(100vw-2rem)] overflow-auto rounded-lg border border-line-subtle bg-canvas p-1 shadow-2"
      >
        <ListBox<Choice> className="outline-none">
          {(item) => (
            <ListBoxItem
              id={item.id}
              textValue={item.label}
              className="group flex cursor-default items-center justify-between gap-2 rounded-sm px-3 py-2 text-sm outline-none data-focused:bg-surface data-focus-visible:outline-2 data-focus-visible:outline-solid data-focus-visible:-outline-offset-2 data-focus-visible:outline-focus data-selected:font-medium data-selected:text-fg-accent"
            >
              {item.label}
              <span aria-hidden="true" className="hidden text-fg-accent group-data-selected:inline-flex">
                <CheckIcon />
              </span>
            </ListBoxItem>
          )}
        </ListBox>
      </Popover>
    </ComboBox>
  );
}

/** React Aria keys can't be empty: the '' option ("Not set") has this key inside the listbox. */
const NONE_KEY = '__none__';

/** One option of a {@link SelectField}; `group` starts a labelled section ("Your relation types"). */
export interface SelectOption extends Choice {
  group?: string;
}

/**
 * A short list to pick one from (React Aria Select: a button with a listbox; ACCESSIBILITY_AND_I18N
 * §4.4). The empty id '' is an option like any other ("Not set").
 */
export function SelectField({
  id,
  label,
  value,
  onChange,
  options,
  error,
  help,
  readOnly = false,
}: Omit<CommonProps, 'maxLength' | 'required'> & { options: readonly SelectOption[] }) {
  return (
    <Select
      id={id}
      value={value === '' ? NONE_KEY : value}
      onChange={(key) => {
        if (key !== null) onChange(key === NONE_KEY ? '' : String(key));
      }}
      isDisabled={readOnly}
      isInvalid={error !== undefined}
      validationBehavior="aria"
      className="flex flex-col gap-1"
    >
      <Label className={labelClass}>{label}</Label>
      <Button className="flex min-h-control w-full items-center justify-between rounded-md border border-line-strong bg-canvas px-3 text-start text-fg data-invalid:border-danger-fg">
        <SelectValue className="truncate" />
        <span aria-hidden="true" className="ms-2">
          ▾
        </span>
      </Button>
      {help !== undefined && (
        <Text slot="description" className={helpClass}>
          {help}
        </Text>
      )}
      <FieldError className={errorClass}>{error}</FieldError>
      <Popover maxHeight={320} className="z-(--wf-z-popover) w-(--trigger-width) overflow-auto rounded-md border border-line-strong bg-canvas p-1 shadow-2">
        <ListBox className="outline-none">
          {options.map((option, index) => (
            <ListBoxItem
              key={option.id === '' ? NONE_KEY : option.id}
              id={option.id === '' ? NONE_KEY : option.id}
              textValue={option.label}
              className={`cursor-default rounded-sm px-3 py-2 text-sm outline-none data-focused:bg-selected data-selected:font-semibold ${
                option.group !== undefined && options[index - 1]?.group !== option.group ? 'mt-1 border-t border-line-subtle' : ''
              }`}
            >
              <span dir="auto">{option.label}</span>
            </ListBoxItem>
          ))}
        </ListBox>
      </Popover>
    </Select>
  );
}

/** A read-only field rendered as text, not a disabled input (UX.md §5.2). */
export function ReadOnlyValue({ label, value, dir = 'auto' }: { label: string; value: string | undefined; dir?: 'auto' | 'ltr' }) {
  const { t } = useI18n();
  return (
    <div className="flex flex-col gap-1">
      <dt className="text-sm font-medium text-fg-muted">{label}</dt>
      <dd dir={dir} className="whitespace-pre-line text-fg">
        {value === undefined || value === '' ? t('form.notSet') : value}
      </dd>
    </div>
  );
}
