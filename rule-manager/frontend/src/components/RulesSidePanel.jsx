import React from 'react';
import { X } from 'lucide-react';
import { FieldIcon, stripEmoji } from '../categoryIcons';

/** Highlights case-insensitive occurrences of search tokens using <mark className="rm-mark">. */
export function HighlightedText({ text, query }) {
  const source = String(text ?? '');
  const q = String(query ?? '').trim();
  if (!q || !source) return source;
  const tokens = q.split(/\s+/).filter((t) => t.length >= 2);
  if (!tokens.length) return source;
  const escaped = tokens.map((t) => t.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
  const re = new RegExp(`(${escaped.join('|')})`, 'gi');
  const parts = source.split(re);
  return parts.map((part, idx) => (
    idx % 2 === 1
      ? <mark key={idx} className="rm-mark">{part}</mark>
      : <React.Fragment key={idx}>{part}</React.Fragment>
  ));
}

/**
 * Foundry Screen 1 right rail: "Fields in use N" + inline Search fields box +
 * flat hairline rows showing [Lucide icon] [Business label] [TYPE mono] [N rules].
 */
export function FieldsInUsePanel({ rules, variables, activeVar, onSelectVar }) {
  const [fieldQuery, setFieldQuery] = React.useState('');

  const usage = React.useMemo(() => {
    const varByTech = new Map();
    (variables || []).forEach((v) => varByTech.set(String(v.techName).toUpperCase(), v));
    const counts = new Map();
    for (const item of (rules || [])) {
      const seen = new Set();
      for (const c of (item.rule?.conditions || [])) {
        const tech = c.variable?.techName;
        if (!tech) continue;
        const key = String(tech).toUpperCase();
        if (seen.has(key)) continue;
        seen.add(key);
        const cur = counts.get(key) || {
          techName: tech,
          meta: varByTech.get(key),
          type: varByTech.get(key)?.valueType || c.variable?.type || 'TEXT',
          count: 0
        };
        cur.count += 1;
        counts.set(key, cur);
      }
    }
    return Array.from(counts.values()).sort((a, b) => b.count - a.count || a.techName.localeCompare(b.techName));
  }, [rules, variables]);

  const filtered = React.useMemo(() => {
    const q = fieldQuery.trim().toLowerCase();
    if (!q) return usage;
    return usage.filter((u) =>
      String(u.meta?.name || '').toLowerCase().includes(q)
      || String(u.techName).toLowerCase().includes(q)
      || String(u.type).toLowerCase().includes(q)
    );
  }, [usage, fieldQuery]);

  return (
    <aside className="rm-panel rm-panel--flush" aria-label="Fields in use">
      <div className="rm-panel-head" style={{ flexDirection: 'column', alignItems: 'stretch', gap: 6 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <span style={{ fontWeight: 600, fontSize: 13 }}>
            Fields in use <span style={{ color: 'var(--rm-muted)', fontWeight: 500, fontVariantNumeric: 'tabular-nums' }}>{usage.length}</span>
          </span>
          {activeVar && (
            <button type="button" className="rm-btn rm-btn--sm" style={{ height: 22, padding: '0 6px', fontSize: 11 }}
              onClick={() => onSelectVar('')}>
              <X size={11} /> Clear
            </button>
          )}
        </div>
        <input
          className="rm-input"
          style={{ height: 28, fontSize: 12 }}
          placeholder="Search fields"
          value={fieldQuery}
          onChange={(e) => setFieldQuery(e.target.value)}
        />
      </div>

      {filtered.length === 0 ? (
        <div style={{ fontSize: 12, color: 'var(--rm-muted)', padding: '14px 12px' }}>
          {usage.length === 0 ? 'No input fields referenced yet.' : 'No matching fields.'}
        </div>
      ) : (
        <div className="rm-flat-list" style={{ maxHeight: '70vh' }}>
          {filtered.map((entry) => {
            const active = activeVar === entry.techName;
            const label = stripEmoji(entry.meta?.name || entry.techName);
            return (
              <button
                key={entry.techName}
                type="button"
                onClick={() => onSelectVar(active ? '' : entry.techName)}
                className={`rm-rule-row ${active ? 'rm-rule-row--selected' : ''}`}
                style={{ width: '100%', textAlign: 'left', padding: '7px 10px', gap: 6 }}
                title={`${label} (${entry.techName})`}
              >
                <FieldIcon variable={entry.meta || { valueType: entry.type }} size={13} />
                <span style={{ flex: 1, minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', fontSize: 12.5 }}>
                  {label}
                </span>
                <span className="rm-mono" style={{
                  fontSize: 9.5, padding: '1px 4px', borderRadius: 2,
                  border: '1px solid var(--rm-border-strong)', color: 'var(--rm-muted)', flexShrink: 0
                }}>
                  {entry.type}
                </span>
                <span style={{ fontSize: 11, color: 'var(--rm-muted)', fontVariantNumeric: 'tabular-nums', whiteSpace: 'nowrap', flexShrink: 0 }}>
                  {entry.count} {entry.count === 1 ? 'rule' : 'rules'}
                </span>
              </button>
            );
          })}
        </div>
      )}
    </aside>
  );
}
