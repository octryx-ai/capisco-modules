import React from 'react';
import { meaningBadgeClass } from '../decisionMeaning';

const SHORT_OP = {
  EQUALS: '=', NOT_EQUALS: '!=', MATCHES: '~', NOT_MATCHES: '!~',
  CONTAINS: '∋', NOT_CONTAINS: '∌', STARTS_WITH: '^', NOT_STARTS_WITH: '!^',
  ENDS_WITH: '$', NOT_ENDS_WITH: '!$', IN_LIST: 'in list', NOT_IN_LIST: 'not in list',
  IS_NULL: 'is null', IS_NOT_NULL: 'present',
  GREATER_THAN: '>', GREATER_OR_EQUAL: '>=', LESS_THAN: '<', LESS_OR_EQUAL: '<=',
  BETWEEN: 'in', NOT_BETWEEN: 'outside', IN: 'in', NOT_IN: 'not in'
};

const formatCell = (cond, listMap) => {
  if (!cond) return '—';
  const op = SHORT_OP[String(cond.operator || '').toUpperCase()] || cond.operator;
  const v = cond.value;
  if (!v) return op;
  if (v.kind === 'listRef') {
    const l = listMap.get(Number(v.listId));
    return `${op} ${l?.name || v.listName || `#${v.listId}`}`;
  }
  if (v.kind === 'number') {
    const r = v.ranges?.[0];
    if (!r) return op;
    return r.low != null && r.high != null && r.low !== r.high ? `${op} ${r.low}..${r.high}` : `${op} ${r.low ?? r.high}`;
  }
  if (v.kind === 'entry') {
    const vals = (v.entries || []).map((e) => e.techValue);
    return vals.length <= 2 ? `${op} ${vals.join(', ')}` : `${op} ${vals.slice(0, 2).join(', ')} (+${vals.length - 2})`;
  }
  if (v.kind === 'text') {
    const vals = (v.values || []).filter(Boolean);
    return vals.length <= 2 ? `${op} ${vals.join(', ')}` : `${op} ${vals.slice(0, 2).join(', ')} (+${vals.length - 2})`;
  }
  return op;
};

/**
 * Dynamic, 100% template-driven Decision Table view.
 * Columns are derived automatically from the most-referenced input variables in the visible rules.
 */
export default function DecisionTableView({
  filteredRules,
  variables,
  lists,
  isDraftMode = false,
  totalRules = 0,
  onOpenRule,
  onMoveToPosition
}) {
  const [editingUuid, setEditingUuid] = React.useState(null);
  const [posDraft, setPosDraft] = React.useState('');
  const varByTech = React.useMemo(() => {
    const m = new Map();
    (variables || []).forEach((v) => m.set(String(v.techName).toUpperCase(), v));
    return m;
  }, [variables]);

  const listMap = React.useMemo(() => {
    const m = new Map();
    (lists || []).forEach((l) => m.set(Number(l.id), l));
    return m;
  }, [lists]);

  const columns = React.useMemo(() => {
    const counts = new Map();
    for (const { item } of filteredRules) {
      for (const c of (item.rule?.conditions || [])) {
        const key = String(c.variable?.techName || '').toUpperCase();
        if (!key) continue;
        counts.set(key, (counts.get(key) || 0) + 1);
      }
    }
    return Array.from(counts.entries())
      .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
      .slice(0, 6)
      .map(([tech]) => ({ tech, name: varByTech.get(tech)?.name || tech }));
  }, [filteredRules, varByTech]);

  const colSet = React.useMemo(() => new Set(columns.map((c) => c.tech)), [columns]);

  return (
    <div className="rm-card" style={{ overflowX: 'auto', padding: 12 }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, fontSize: 12, color: 'var(--rm-muted)' }}>
        <span>Decision Table — showing top {columns.length} condition field(s) across {filteredRules.length} visible rule(s). Click any row to edit.</span>
      </div>
      <table className="rm-table" style={{ fontSize: 12 }}>
        <thead>
          <tr>
            <th>Pos</th>
            <th>Rule</th>
            <th>Mode</th>
            {columns.map((col) => <th key={col.tech}>{col.name}</th>)}
            <th>Other</th>
            <th>Decision</th>
          </tr>
        </thead>
        <tbody>
          {filteredRules.slice(0, 200).map(({ item, dec }) => {
            const conds = item.rule?.conditions || [];
            const byTech = new Map();
            const extras = [];
            conds.forEach((c) => {
              const key = String(c.variable?.techName || '').toUpperCase();
              if (colSet.has(key) && !byTech.has(key)) byTech.set(key, c);
              else extras.push(`${varByTech.get(key)?.name || key} ${formatCell(c, listMap)}`);
            });
            return (
              <tr
                key={item.uuid}
                onClick={() => onOpenRule(item)}
                style={{ cursor: 'pointer', opacity: item.active === false ? 0.55 : 1 }}
              >
                <td className="rm-mono" onClick={(e) => {
                  if (!isDraftMode || !onMoveToPosition) return;
                  e.stopPropagation();
                  setEditingUuid(item.uuid);
                  setPosDraft(String(item.position));
                }}>
                  {isDraftMode && onMoveToPosition && editingUuid === item.uuid ? (
                    <input
                      className="rm-pos-input"
                      type="number"
                      min={1}
                      max={totalRules || filteredRules.length}
                      value={posDraft}
                      autoFocus
                      onClick={(e) => e.stopPropagation()}
                      onChange={(e) => setPosDraft(e.target.value)}
                      onBlur={() => setEditingUuid(null)}
                      onKeyDown={(e) => {
                        if (e.key === 'Escape') { setEditingUuid(null); }
                        if (e.key === 'Enter') {
                          e.preventDefault();
                          const next = Number.parseInt(posDraft, 10);
                          setEditingUuid(null);
                          if (Number.isFinite(next) && next !== item.position) {
                            onMoveToPosition(item.uuid, next);
                          }
                        }
                      }}
                    />
                  ) : isDraftMode && onMoveToPosition ? (
                    <button type="button" className="rm-pos-pill" title="Click to change execution position">
                      {item.position}
                    </button>
                  ) : (
                    item.position
                  )}
                </td>
                <td>
                  <strong title={item.name}>{item.name}</strong>
                  {item.rule?.group && <span className="rm-badge" style={{ marginLeft: 5 }}>{item.rule.group}</span>}
                  {item.rule?.externalRef && <span className="rm-mono" style={{ marginLeft: 5, fontSize: 10, color: 'var(--rm-muted)' }}>{item.rule.externalRef}</span>}
                </td>
                <td style={{ whiteSpace: 'nowrap' }}>
                  {item.active === false
                    ? <span className="rm-badge">Inactive</span>
                    : item.rule?.shadowOnly
                      ? <span className="rm-badge rm-badge--accent">Shadow</span>
                      : <span className="rm-badge rm-badge--ok">Active</span>}
                </td>
                {columns.map((col) => (
                  <td key={col.tech} className="rm-mono" style={{ fontSize: 11, maxWidth: 180, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                    {formatCell(byTech.get(col.tech), listMap)}
                  </td>
                ))}
                <td className="rm-mono" style={{ fontSize: 11, color: 'var(--rm-muted)', maxWidth: 160, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                  {extras.length ? extras.join(' · ') : '—'}
                </td>
                <td>
                  {dec && <span className={`rm-badge ${meaningBadgeClass(dec.meaning)}`}>{dec.label}</span>}
                </td>
              </tr>
            );
          })}
          {filteredRules.length === 0 && (
            <tr><td colSpan={columns.length + 5} style={{ textAlign: 'center', color: 'var(--rm-muted)', padding: 18 }}>
              No rules match the current filter.
            </td></tr>
          )}
        </tbody>
      </table>
    </div>
  );
}
