import React from 'react';
import { Search, ChevronDown, Check } from 'lucide-react';
import { fuzzyMatchCandidates } from '../fuzzy';
import { FieldIcon, stripEmoji } from '../categoryIcons';

/**
 * Searchable, category-grouped Foundry field picker that scales cleanly to 200+ curated fields.
 */
export default function FieldPicker({
  variables = [],
  value = '',
  disabled = false,
  onChange
}) {
  const [open, setOpen] = React.useState(false);
  const [query, setQuery] = React.useState('');
  const [activeIdx, setActiveIdx] = React.useState(0);
  const rootRef = React.useRef(null);
  const inputRef = React.useRef(null);

  const selected = React.useMemo(
    () => variables.find((v) => v.techName === value) || null,
    [variables, value]
  );

  // Close on outside click
  React.useEffect(() => {
    if (!open) return undefined;
    const onDown = (e) => {
      if (rootRef.current && !rootRef.current.contains(e.target)) {
        setOpen(false);
      }
    };
    document.addEventListener('mousedown', onDown);
    return () => document.removeEventListener('mousedown', onDown);
  }, [open]);

  React.useEffect(() => {
    if (open) {
      setQuery('');
      setActiveIdx(0);
      setTimeout(() => inputRef.current?.focus(), 0);
    }
  }, [open]);

  const filtered = React.useMemo(() => {
    const q = query.trim();
    if (!q) return variables;
    const hits = [];
    for (const v of variables) {
      const m = fuzzyMatchCandidates(q, [
        { field: 'name', text: v.name },
        { field: 'tech', text: v.techName },
        { field: 'cat', text: v.category },
        { field: 'type', text: v.valueType }
      ]);
      if (m) hits.push({ v, score: m.score });
    }
    hits.sort((a, b) => b.score - a.score || (a.v.name || a.v.techName).localeCompare(b.v.name || b.v.techName));
    return hits.map((h) => h.v);
  }, [variables, query]);

  const grouped = React.useMemo(() => {
    const map = new Map();
    for (const v of filtered) {
      const cat = stripEmoji(v.category) || 'General';
      if (!map.has(cat)) map.set(cat, []);
      map.get(cat).push(v);
    }
    return Array.from(map.entries());
  }, [filtered]);

  const flatOrder = React.useMemo(
    () => grouped.flatMap(([, items]) => items),
    [grouped]
  );

  const pick = (v) => {
    setOpen(false);
    onChange(v);
  };

  const onKeyDown = (e) => {
    if (e.key === 'Escape') {
      e.preventDefault();
      setOpen(false);
    } else if (e.key === 'ArrowDown') {
      e.preventDefault();
      setActiveIdx((i) => Math.min(flatOrder.length - 1, i + 1));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActiveIdx((i) => Math.max(0, i - 1));
    } else if (e.key === 'Enter' && flatOrder[activeIdx]) {
      e.preventDefault();
      pick(flatOrder[activeIdx]);
    }
  };

  if (disabled) {
    return (
      <div style={{ display: 'flex', alignItems: 'center', gap: 5, fontWeight: 600, fontSize: 12.5 }}>
        <FieldIcon variable={selected} size={13} />
        <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
          {stripEmoji(selected?.name || value || '—')}
        </span>
      </div>
    );
  }

  let runningIndex = -1;

  return (
    <div ref={rootRef} className="rm-combo">
      <button
        type="button"
        className="rm-combo__trigger"
        aria-haspopup="listbox"
        aria-expanded={String(open)}
        onClick={() => setOpen((o) => !o)}
        title={selected ? `${selected.name} (${selected.techName})` : 'Pick a field'}
      >
        <FieldIcon variable={selected} size={13} />
        <span className="rm-combo__label">
          {selected ? stripEmoji(selected.name) : 'Pick a field…'}
        </span>
        <ChevronDown size={13} style={{ color: 'var(--rm-muted)', flexShrink: 0 }} />
      </button>

      {open && (
        <div className="rm-combo__popover" role="listbox" onKeyDown={onKeyDown}>
          <div className="rm-combo__search">
            <Search size={13} style={{ color: 'var(--rm-muted)', flexShrink: 0 }} />
            <input
              ref={inputRef}
              value={query}
              onChange={(e) => { setQuery(e.target.value); setActiveIdx(0); }}
              placeholder={`Search ${variables.length} fields (name, code, category)…`}
            />
            <span className="rm-mono" style={{ fontSize: 10.5, color: 'var(--rm-muted)', flexShrink: 0 }}>
              {filtered.length}
            </span>
          </div>

          <div className="rm-combo__list">
            {grouped.length === 0 && (
              <div style={{ padding: '16px 12px', textAlign: 'center', fontSize: 12, color: 'var(--rm-muted)' }}>
                No fields match &ldquo;{query}&rdquo;.
              </div>
            )}
            {grouped.map(([cat, items]) => (
              <div key={cat}>
                <div className="rm-combo__cat">{cat}</div>
                {items.map((v) => {
                  runningIndex += 1;
                  const idx = runningIndex;
                  const isSel = v.techName === value;
                  const isActive = idx === activeIdx;
                  return (
                    <button
                      key={v.techName}
                      type="button"
                      role="option"
                      aria-selected={String(isSel)}
                      className={`rm-combo__item ${isActive ? 'rm-combo__item--active' : ''} ${isSel ? 'rm-combo__item--selected' : ''}`}
                      onMouseEnter={() => setActiveIdx(idx)}
                      onClick={() => pick(v)}
                    >
                      <FieldIcon variable={v} size={12} />
                      <div style={{ flex: 1, minWidth: 0 }}>
                        <div style={{ fontWeight: 500, fontSize: 12.5, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                          {stripEmoji(v.name)}
                        </div>
                        <div className="rm-mono" style={{ fontSize: 10.5, color: 'var(--rm-muted)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                          {v.techName}
                        </div>
                      </div>
                      <span className="rm-combo__type">{v.valueType}</span>
                      {isSel && <Check size={12} style={{ color: 'var(--rm-accent)', flexShrink: 0 }} />}
                    </button>
                  );
                })}
              </div>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
