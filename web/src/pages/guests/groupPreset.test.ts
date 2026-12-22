import { beforeEach, describe, expect, it } from 'vitest';
import type { RelationType, Tag } from '../../api/generated/model';
import { emptyPreset, forgetPresets, isPresetActive, presetFields, recallPreset, rememberPreset, validPreset, withPreset } from './groupPreset';
import { emptyGuest } from './guestForms';

const tag = (id: string): Tag => ({ id, name: id, guestCount: 0, version: 1 });
const type = (id: string): RelationType => ({ id, name: id, category: 'FRIENDS', guestCount: 0, version: 1 });

describe('group preset (D-119)', () => {
  beforeEach(() => {
    forgetPresets();
  });

  it('is remembered per wedding in memory, and forgotten when cleared', () => {
    expect(recallPreset('w1')).toEqual(emptyPreset());
    rememberPreset('w1', { side: 'BRIDE', relation: 'FRIENDS', tagIds: 't1' });
    expect(recallPreset('w1')).toEqual({ side: 'BRIDE', relation: 'FRIENDS', tagIds: 't1' });
    expect(recallPreset('w2')).toEqual(emptyPreset());
    rememberPreset('w1', emptyPreset());
    expect(recallPreset('w1')).toEqual(emptyPreset());
    expect(sessionStorage.length + localStorage.length).toBe(0);
  });

  it('drops a deleted tag or relation type, keeping the rest', () => {
    const preset = { side: 'GROOM', relation: 'type:gone', tagIds: 'gone,t1' };
    expect(validPreset(preset, [tag('t1')], [type('rt')])).toEqual({ side: 'GROOM', relation: '', tagIds: 't1' });
    expect(validPreset(preset, undefined, undefined)).toEqual(preset);
    expect(validPreset({ side: 'BRIDE', relation: 'type:rt', tagIds: '' }, [], [type('rt')]).relation).toBe('type:rt');
  });

  it('fills a guest form and becomes request fields', () => {
    const preset = { side: 'BOTH', relation: 'FAMILY', tagIds: 't1,t2' };
    expect(withPreset({ ...emptyGuest(), firstName: 'Dana', closeness: 'IMMEDIATE' }, preset)).toMatchObject({
      firstName: 'Dana',
      side: 'BOTH',
      relation: 'FAMILY',
      closeness: 'IMMEDIATE',
      tagIds: 't1,t2',
    });
    expect(presetFields(preset)).toEqual({ side: 'BOTH', relation: 'FAMILY', tagIds: ['t1', 't2'] });
    expect(presetFields(emptyPreset())).toEqual({});
    expect(isPresetActive(emptyPreset())).toBe(false);
    expect(isPresetActive({ ...emptyPreset(), tagIds: 't1' })).toBe(true);
  });
});
