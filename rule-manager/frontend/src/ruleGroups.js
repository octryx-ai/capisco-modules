/**
 * Pure helper for the "Groups" (folder) view of an ordered rule list.
 * Keeps real execution positions visible and detects non-contiguous (split) groups
 * against the full rule set so filters never produce false split warnings.
 */
export const UNGROUPED_KEY = '__UNGROUPED__';

export function normalizeGroupName(name) {
  const s = String(name || '').trim();
  return s || null;
}

export function buildGroupFolders(filteredRules, allRules = filteredRules, extraEmptyGroups = []) {
  // Compute real contiguity across ALL rules (unfiltered execution order)
  const fullPositionsByKey = new Map();
  for (const item of allRules || []) {
    const g = normalizeGroupName(item?.rule?.group);
    const key = g ? g.toLowerCase() : UNGROUPED_KEY;
    if (!fullPositionsByKey.has(key)) fullPositionsByKey.set(key, []);
    fullPositionsByKey.get(key).push(item.position);
  }

  // Bucket filtered rules by group, preserving each group's earliest appearance order
  const buckets = new Map();
  for (const item of filteredRules || []) {
    const g = normalizeGroupName(item?.rule?.group);
    const key = g ? g.toLowerCase() : UNGROUPED_KEY;
    if (!buckets.has(key)) {
      buckets.set(key, {
        key,
        name: g || 'Ungrouped',
        isUngrouped: !g,
        items: [],
        firstPos: item.position
      });
    }
    buckets.get(key).items.push(item);
  }

  // Include newly created empty custom folders in Draft mode
  for (const raw of extraEmptyGroups || []) {
    const g = normalizeGroupName(raw);
    if (!g) continue;
    const key = g.toLowerCase();
    if (!buckets.has(key)) {
      buckets.set(key, {
        key,
        name: g,
        isUngrouped: false,
        items: [],
        firstPos: Number.MAX_SAFE_INTEGER - 1
      });
    }
  }

  const folders = Array.from(buckets.values()).map((b) => {
    const fullPos = (fullPositionsByKey.get(b.key) || []).slice().sort((a, c) => a - c);
    const minPos = fullPos.length ? fullPos[0] : null;
    const maxPos = fullPos.length ? fullPos[fullPos.length - 1] : null;
    const contiguous = fullPos.length <= 1 || (maxPos - minPos + 1 === fullPos.length);
    return {
      key: b.key,
      name: b.name,
      isUngrouped: b.isUngrouped,
      items: b.items,
      count: b.items.length,
      totalInGroup: fullPos.length,
      minPos,
      maxPos,
      contiguous,
      split: !b.isUngrouped && !contiguous && fullPos.length > 1,
      firstPos: b.firstPos
    };
  });

  // Sort real folders by earliest execution position; keep Ungrouped at the bottom
  folders.sort((a, b) => {
    if (a.isUngrouped !== b.isUngrouped) return a.isUngrouped ? 1 : -1;
    if (a.firstPos !== b.firstPos) return a.firstPos - b.firstPos;
    return a.name.localeCompare(b.name);
  });

  return folders;
}

/**
 * Computes a deterministic live preview for inline position editing (e.g. "100 -> 10").
 */
export function describePositionMove(fromPos, rawTarget, displayRules = []) {
  const total = displayRules.length;
  if (total === 0) return { valid: false, changed: false, clampedPos: null, previewText: '' };
  const parsed = Number.parseInt(String(rawTarget ?? '').trim(), 10);
  if (!Number.isFinite(parsed) || Number.isNaN(parsed)) {
    return { valid: false, changed: false, clampedPos: null, previewText: `Enter 1–${total}` };
  }
  const clamped = Math.max(1, Math.min(total, parsed));
  if (clamped === fromPos) {
    return { valid: true, changed: false, clampedPos: clamped, previewText: `Already at pos ${clamped}` };
  }
  const target = displayRules[clamped - 1];
  const targetName = target?.name ? `"${target.name}"` : `pos ${clamped}`;
  if (clamped < fromPos) {
    return {
      valid: true,
      changed: true,
      clampedPos: clamped,
      previewText: `→ pos ${clamped} (before ${targetName}; ${clamped}→${clamped + 1})`
    };
  }
  return {
    valid: true,
    changed: true,
    clampedPos: clamped,
    previewText: `→ pos ${clamped} (after ${targetName}; ${fromPos + 1}→${fromPos})`
  };
}
