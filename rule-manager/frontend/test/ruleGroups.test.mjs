import test from 'node:test';
import assert from 'node:assert/strict';
import { buildGroupFolders, describePositionMove, UNGROUPED_KEY } from '../src/ruleGroups.js';

const mk = (position, name, group = null) => ({
  uuid: `u-${position}`,
  position,
  name,
  rule: { name, group }
});

test('buildGroupFolders orders folders by earliest execution position and keeps Ungrouped last', () => {
  const all = [
    mk(1, 'R1', 'Allowlists'),
    mk(2, 'R2', 'Allowlists'),
    mk(3, 'R3', null),
    mk(4, 'R4', 'Geo Checks')
  ];
  const folders = buildGroupFolders(all, all);
  assert.deepEqual(folders.map((f) => f.name), ['Allowlists', 'Geo Checks', 'Ungrouped']);
  assert.equal(folders[0].split, false);
  assert.equal(folders[0].minPos, 1);
  assert.equal(folders[0].maxPos, 2);
  assert.equal(folders[2].key, UNGROUPED_KEY);
});

test('buildGroupFolders flags split (non-contiguous) groups against full execution order', () => {
  const all = [
    mk(1, 'R1', 'Allowlists'),
    mk(2, 'R2', 'Geo Checks'),
    mk(3, 'R3', 'Allowlists')
  ];
  const folders = buildGroupFolders(all, all);
  const allow = folders.find((f) => f.name === 'Allowlists');
  const geo = folders.find((f) => f.name === 'Geo Checks');
  assert.equal(allow.split, true);
  assert.equal(allow.minPos, 1);
  assert.equal(allow.maxPos, 3);
  assert.equal(geo.split, false);
});

test('buildGroupFolders includes newly created empty custom folders without duplicating existing ones', () => {
  const all = [mk(1, 'R1', 'Allowlists')];
  const folders = buildGroupFolders(all, all, ['allowlists', 'Seasonal Rules']);
  assert.deepEqual(folders.map((f) => f.name), ['Allowlists', 'Seasonal Rules']);
  assert.equal(folders[1].count, 0);
  assert.equal(folders[1].minPos, null);
});

test('describePositionMove explains upward, downward, unchanged, and clamped jumps', () => {
  const rules = [mk(1, 'Top Rule'), mk(2, 'Second Rule'), mk(3, 'Third Rule'), mk(4, 'Bottom Rule')];
  const up = describePositionMove(4, '2', rules);
  assert.equal(up.valid, true);
  assert.equal(up.changed, true);
  assert.equal(up.clampedPos, 2);
  assert.match(up.previewText, /before "Second Rule"/);
  assert.match(up.previewText, /2→3/);

  const down = describePositionMove(1, '99', rules);
  assert.equal(down.clampedPos, 4);
  assert.match(down.previewText, /after "Bottom Rule"/);

  const same = describePositionMove(2, '2', rules);
  assert.equal(same.valid, true);
  assert.equal(same.changed, false);
});
