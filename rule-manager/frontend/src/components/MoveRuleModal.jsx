import React from 'react';
import { Search, Folder } from 'lucide-react';
import { fuzzyMatchCandidates } from '../fuzzy';

/**
 * Modal for moving a rule inside large (500+) rule sets:
 * - Before / After a fuzzy-matched target rule
 * - Exact position (Top / Bottom / 1..N)
 * - Into a Group (existing, new, or Ungrouped), optionally placing it into that group's execution block
 */
export default function MoveRuleModal({
  moveModal,
  displayRules,
  availableGroups = [],
  onClose,
  onMove,
  onMoveToGroup
}) {
  const [mode, setMode] = React.useState('relative'); // relative | position | group
  const [pos, setPos] = React.useState(moveModal.pos || 1);
  const [query, setQuery] = React.useState('');
  const [placement, setPlacement] = React.useState('before'); // before | after
  const [targetUuid, setTargetUuid] = React.useState('');
  const [targetGroup, setTargetGroup] = React.useState(moveModal.group || '');
  const [newGroup, setNewGroup] = React.useState('');
  const [placeInGroupBlock, setPlaceInGroupBlock] = React.useState(true);

  const candidates = React.useMemo(() => {
    const others = (displayRules || []).filter((r) => r.uuid !== moveModal.uuid);
    const q = query.trim();
    if (!q) return others.slice(0, 60);
    return others
      .map((r) => {
        const hit = fuzzyMatchCandidates(q, [
          { field: 'name', text: r.name },
          { field: 'num', text: r.ruleNumber != null ? `#${r.ruleNumber}` : '' },
          { field: 'pos', text: String(r.position) },
          { field: 'group', text: r.rule?.group || '' }
        ]);
        return hit ? { r, score: hit.score } : null;
      })
      .filter(Boolean)
      .sort((a, b) => b.score - a.score || a.r.position - b.r.position)
      .slice(0, 60)
      .map((x) => x.r);
  }, [displayRules, moveModal.uuid, query]);

  const computeRelativePos = () => {
    const target = (displayRules || []).find((r) => r.uuid === targetUuid);
    if (!target) return null;
    const fromPos = moveModal.pos;
    if (placement === 'before') {
      return fromPos < target.position ? Math.max(1, target.position - 1) : target.position;
    }
    return fromPos < target.position ? target.position : Math.min(displayRules.length, target.position + 1);
  };

  const resolvedGroup = newGroup.trim() || (targetGroup === '__ungrouped__' ? null : targetGroup.trim() || null);

  const apply = () => {
    if (mode === 'group' && onMoveToGroup) {
      onMoveToGroup(moveModal.uuid, resolvedGroup, placeInGroupBlock);
      return;
    }
    if (mode === 'position') {
      onMove(moveModal.uuid, 'TO_POSITION', Math.max(1, Math.min(displayRules.length, Number(pos) || 1)));
      return;
    }
    const nextPos = computeRelativePos();
    if (nextPos != null) onMove(moveModal.uuid, 'TO_POSITION', nextPos);
  };

  return (
    <div className="rm-modal-backdrop" onClick={onClose}>
      <div className="rm-modal" style={{ maxWidth: 500 }} onClick={(e) => e.stopPropagation()}>
        <div className="rm-header" style={{ marginBottom: 10 }}>
          <h3 style={{ margin: 0, fontSize: 15 }}>Move rule (pos {moveModal.pos})</h3>
          <div className="rm-seg" role="group">
            <button type="button" aria-pressed={String(mode === 'relative')} onClick={() => setMode('relative')}>
              Before / After
            </button>
            <button type="button" aria-pressed={String(mode === 'position')} onClick={() => setMode('position')}>
              Position
            </button>
            {onMoveToGroup && (
              <button type="button" aria-pressed={String(mode === 'group')} onClick={() => setMode('group')}>
                <Folder size={12} /> Group
              </button>
            )}
          </div>
        </div>

        {mode === 'relative' && (
          <div>
            <div style={{ display: 'flex', gap: 8, marginBottom: 8 }}>
              <div className="rm-seg" role="group">
                <button type="button" aria-pressed={String(placement === 'before')} onClick={() => setPlacement('before')}>
                  Before
                </button>
                <button type="button" aria-pressed={String(placement === 'after')} onClick={() => setPlacement('after')}>
                  After
                </button>
              </div>
              <div style={{ position: 'relative', flex: 1 }}>
                <Search size={13} style={{ position: 'absolute', left: 9, top: 9, opacity: 0.55 }} />
                <input
                  className="rm-input"
                  style={{ paddingLeft: 28 }}
                  placeholder="Fuzzy find target rule (#num, name, group)…"
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                  autoFocus
                />
              </div>
            </div>
            <div style={{ maxHeight: 240, overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 2, border: '1px solid var(--rm-border)', borderRadius: 4 }}>
              {candidates.map((r) => (
                <button
                  key={r.uuid}
                  type="button"
                  onClick={() => setTargetUuid(r.uuid)}
                  className={`rm-rule-row rm-rule-row--compact ${targetUuid === r.uuid ? 'rm-rule-row--selected' : ''}`}
                  style={{ width: '100%', textAlign: 'left' }}
                >
                  <span className="rm-mono" style={{ minWidth: 32, color: 'var(--rm-muted)' }}>{r.position}.</span>
                  <span style={{ flex: 1, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', fontSize: 12 }}>
                    {r.ruleNumber != null && <span className="rm-mono" style={{ color: 'var(--rm-muted)', marginRight: 5 }}>#{r.ruleNumber}</span>}
                    {r.name}
                  </span>
                  {r.rule?.group && <span className="rm-badge">{r.rule.group}</span>}
                </button>
              ))}
              {candidates.length === 0 && (
                <div style={{ padding: 14, textAlign: 'center', fontSize: 12, color: 'var(--rm-muted)' }}>
                  No matching target rules.
                </div>
              )}
            </div>
          </div>
        )}

        {mode === 'position' && (
          <div>
            <label className="rm-label">New position (1 to {displayRules.length})</label>
            <div style={{ display: 'flex', gap: 8 }}>
              <input
                className="rm-input"
                type="number"
                min={1}
                max={displayRules.length}
                value={pos}
                onChange={(e) => setPos(Number(e.target.value))}
              />
              <button type="button" className="rm-btn rm-btn--sm" onClick={() => setPos(1)}>Top (1)</button>
              <button type="button" className="rm-btn rm-btn--sm" onClick={() => setPos(displayRules.length)}>
                Bottom ({displayRules.length})
              </button>
            </div>
          </div>
        )}

        {mode === 'group' && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <div>
              <label className="rm-label">Existing group</label>
              <select
                className="rm-select"
                value={targetGroup}
                onChange={(e) => { setTargetGroup(e.target.value); setNewGroup(''); }}
              >
                <option value="__ungrouped__">Ungrouped (no group)</option>
                {availableGroups.map((g) => (
                  <option key={g.name} value={g.name}>{g.name} ({g.count})</option>
                ))}
              </select>
            </div>
            <div>
              <label className="rm-label">Or create a new group</label>
              <input
                className="rm-input"
                placeholder="e.g. Regional checks"
                value={newGroup}
                onChange={(e) => setNewGroup(e.target.value)}
              />
            </div>
            <label style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 12, color: 'var(--rm-text)', cursor: 'pointer' }}>
              <input
                type="checkbox"
                checked={placeInGroupBlock}
                onChange={(e) => setPlaceInGroupBlock(e.target.checked)}
              />
              Also place rule at the end of this group&apos;s block in execution order
            </label>
          </div>
        )}

        <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 14 }}>
          <button type="button" className="rm-btn" onClick={onClose}>Cancel</button>
          <button
            type="button"
            className="rm-btn rm-btn--primary"
            disabled={mode === 'relative' && !targetUuid}
            onClick={apply}
          >
            {mode === 'group' ? 'Move to group' : 'Move rule'}
          </button>
        </div>
      </div>
    </div>
  );
}
