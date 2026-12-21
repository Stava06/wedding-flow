import { useEffect, useId, useRef, useState } from 'react';
import { Autocomplete, Button, FieldError, Header, Input, ListBox, ListBoxItem, ListBoxSection, SearchField, Text } from 'react-aria-components';
import { useI18n } from '../../../i18n/I18nProvider';
import { useAnnounce } from '../../../shell/LiveRegions';

export interface PickerItem {
  id: string;
  name: string;
}

export interface PickerGroup {
  id: string;
  /** The section's heading with its count of matches ("Households (3)"). */
  heading: (count: number) => string;
  items: readonly PickerItem[];
}

/**
 * One blank of the rule and table-choice sentences (UX.md §6.10a, D-114 follow-up): a search field
 * over an inline list grouped under headings (households, tags, guests; or tables and venue items),
 * each heading with its count of matches. The list is part of the dialog, not a popover, so it
 * scrolls inside it at a fixed height and never spills past its edge, on a phone too. Typing
 * filters it (React Aria's Autocomplete); Tab moves into the list, the arrow keys through it, Enter
 * picks. Real focus, not virtual: the scrolling list then has focusable content (axe
 * scrollable-region-focusable). A pick shows as a chip with "Change"; it is announced, and focus
 * moves to the chip.
 * One pick per blank: the API takes one subject per side.
 */
export function SubjectPicker({
  label,
  help,
  placeholder,
  groups,
  value,
  onChange,
  error,
}: {
  label: string;
  help: string;
  placeholder: string;
  groups: readonly PickerGroup[];
  value: string;
  onChange: (value: string) => void;
  error: string | undefined;
}) {
  const { t, locale } = useI18n();
  const announce = useAnnounce();
  const labelId = useId();
  const [query, setQuery] = useState('');
  const change = useRef<HTMLButtonElement>(null);
  const search = useRef<HTMLInputElement>(null);
  // Where focus goes after the blank switches between the chip and the search field.
  const focusNext = useRef<'chip' | 'search' | undefined>(undefined);
  useEffect(() => {
    if (focusNext.current === 'chip') change.current?.focus();
    if (focusNext.current === 'search') search.current?.focus();
    focusNext.current = undefined;
  }, [value]);

  const picked = value === '' ? undefined : groups.flatMap((group) => group.items).find((item) => item.id === value);
  if (picked !== undefined) {
    return (
      <div role="group" aria-labelledby={labelId} className="flex flex-col gap-1">
        <span id={labelId} className="font-medium">
          {label}
        </span>
        <span className="inline-flex max-w-full items-center gap-2 self-start rounded-full border-2 border-accent bg-selected py-1 ps-3 pe-1">
          <bdi className="min-w-0 truncate font-semibold">{picked.name}</bdi>
          <Button
            ref={change}
            aria-label={t('seatingAi.pick.changeLabel', { name: picked.name })}
            onPress={() => {
              focusNext.current = 'search';
              setQuery('');
              onChange('');
            }}
            className="min-h-target-min rounded-full px-3 text-sm underline data-focus-visible:outline-2 data-focus-visible:outline-accent"
          >
            {t('seatingAi.pick.change')}
          </Button>
        </span>
      </div>
    );
  }

  const needle = query.trim().toLocaleLowerCase(locale);
  const shown = groups
    .map((group) => ({ group, items: needle === '' ? group.items : group.items.filter((item) => item.name.toLocaleLowerCase(locale).includes(needle)) }))
    .filter((entry) => entry.items.length > 0);
  return (
    <div role="group" aria-labelledby={labelId} className="flex flex-col gap-1">
      <span id={labelId} className="font-medium">
        {label}
      </span>
      <Autocomplete inputValue={query} onInputChange={setQuery} disableVirtualFocus>
        <SearchField aria-labelledby={labelId} isInvalid={error !== undefined} validationBehavior="aria" className="flex flex-col gap-1">
          <Text slot="description" className="text-sm text-fg-muted">
            {help}
          </Text>
          <Input
            ref={search}
            dir="auto"
            placeholder={placeholder}
            className="min-h-control w-full rounded-md border border-line-strong bg-canvas px-3 text-fg data-invalid:border-danger-fg [&::-webkit-search-cancel-button]:hidden"
          />
          <FieldError className="text-sm text-danger-fg">{error}</FieldError>
        </SearchField>
        <ListBox
          aria-labelledby={labelId}
          onAction={(key) => {
            const item = shown.flatMap((entry) => entry.items).find((candidate) => candidate.id === String(key));
            if (item === undefined) return;
            focusNext.current = 'chip';
            onChange(item.id);
            announce(t('seatingAi.pick.picked', { label, name: item.name }));
          }}
          renderEmptyState={() => <p className="px-3 py-2 text-sm text-fg-muted">{t('seatingAi.pick.noMatch')}</p>}
          className="max-h-[14rem] overflow-y-auto overscroll-contain rounded-md border border-line-strong bg-canvas p-1 outline-none"
        >
          {shown.map(({ group, items }) => (
            <ListBoxSection key={group.id} id={group.id} className="not-first:mt-1">
              <Header className="sticky top-0 z-10 bg-canvas px-3 py-1 text-sm font-semibold text-fg-muted">{group.heading(items.length)}</Header>
              {items.map((item) => (
                <ListBoxItem
                  key={item.id}
                  id={item.id}
                  textValue={item.name}
                  className="min-h-target-min cursor-default rounded-sm px-3 py-2 outline-none data-focused:bg-selected data-hovered:bg-selected"
                >
                  <bdi>{item.name}</bdi>
                </ListBoxItem>
              ))}
            </ListBoxSection>
          ))}
        </ListBox>
      </Autocomplete>
    </div>
  );
}
