// "Add them to…" (D-119, UX.md §6.5c): a side, a relation (or one of the couple's relation types,
// D-116) and tags applied to every guest an add flow creates, so adding many "bride friends" in a
// row is quick. The last preset is remembered per wedding in page memory only (a module variable,
// never storage): it lasts for the session and is gone after a reload. Pure functions, unit tested.
import type { NewGuest, RelationType, Tag } from '../../api/generated/model';
import { type GuestValues, joinIds, relationFields, relationTypeIdOf, SIDES, type Side, splitIds } from './guestForms';

/** Form-style values: '' = not set; `relation` as in GuestValues (a built-in code or `type:<id>`); tags comma-joined. */
export interface GroupPreset {
  side: string;
  relation: string;
  tagIds: string;
}

export const emptyPreset = (): GroupPreset => ({ side: '', relation: '', tagIds: '' });

export function samePreset(a: GroupPreset, b: GroupPreset): boolean {
  return a.side === b.side && a.relation === b.relation && a.tagIds === b.tagIds;
}

export function isPresetActive(preset: GroupPreset): boolean {
  return preset.side !== '' || preset.relation !== '' || preset.tagIds !== '';
}

const remembered = new Map<string, GroupPreset>();

/** The wedding's last preset this session (memory only). */
export function recallPreset(weddingId: string): GroupPreset {
  return { ...(remembered.get(weddingId) ?? emptyPreset()) };
}

export function rememberPreset(weddingId: string, preset: GroupPreset): void {
  if (isPresetActive(preset)) remembered.set(weddingId, { ...preset });
  else remembered.delete(weddingId);
}

/** For tests: forget every remembered preset. */
export function forgetPresets(): void {
  remembered.clear();
}

/**
 * Drops what no longer exists (a tag or relation type deleted since the preset was remembered),
 * so a stale id never reaches the API (it would be a 404).
 */
export function validPreset(preset: GroupPreset, tags: readonly Tag[] | undefined, relationTypes: readonly RelationType[] | undefined): GroupPreset {
  const typeId = relationTypeIdOf(preset.relation);
  const relation = typeId !== undefined && relationTypes !== undefined && !relationTypes.some((type) => type.id === typeId) ? '' : preset.relation;
  const tagIds = tags === undefined ? preset.tagIds : joinIds(splitIds(preset.tagIds).filter((id) => tags.some((tag) => tag.id === id)));
  const side = (SIDES as readonly string[]).includes(preset.side) ? preset.side : '';
  return { side, relation, tagIds };
}

/** A guest form's values with the preset's side, relation and tags (the person's other fields stay). */
export function withPreset<V extends GuestValues>(values: V, preset: GroupPreset): V {
  return { ...values, side: preset.side, relation: preset.relation, tagIds: preset.tagIds };
}

/** The preset as request fields (only what it sets). */
export function presetFields(preset: GroupPreset): Pick<NewGuest, 'side' | 'relation' | 'relationTypeId' | 'tagIds'> {
  const fields: Pick<NewGuest, 'side' | 'relation' | 'relationTypeId' | 'tagIds'> = {};
  if (preset.side !== '') fields.side = preset.side as Side;
  const { relation, relationTypeId } = relationFields(preset.relation);
  if (relation !== null) fields.relation = relation;
  if (relationTypeId !== null) fields.relationTypeId = relationTypeId;
  const tagIds = splitIds(preset.tagIds);
  if (tagIds.length > 0) fields.tagIds = tagIds;
  return fields;
}
