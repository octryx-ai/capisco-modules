import React from 'react';
import { Search, Plus, X, Check } from 'lucide-react';
import { fuzzyMatchCandidates } from '../fuzzy';

const SMALL_OPTION_THRESHOLD = 12;
const COLLAPSED_CHIP_LIMIT = 8;

/**
 * Dual-mode option picker for `is one of` / `is none of`:
 * - <= 12 options: fast 1-click Foundry toggle buttons
 * - > 12 options (e.g. 500+ codes): clean "Selected (N)" chip strip on top +
 *   collapsible searchable checkbox browser (never renders a wall of 500 buttons!)
 */
export default function OptionMultiPicker({
  options = [],
  selectedEntries = [],
  disabled = false,
  onChange
}) {
  const [browserOpen, setBrowserOpen] = React.useState(false);
  const [showAllChips, setShowAllChips] = React.useState(false);
  const [query, setQuery] = React.useState('');
  const [onlySelected, setOnlySelected] = React.useState(false);

  const selectedSet = React.useMemo(
    () => new Set((selectedEntries || []).map((e) => String(e.techValue))),
    [selectedEntries]
  );

  const optionByVal = React.useMemo(() => {
    const m = new Map();
    for (const o of options) m.set(String(o.techValue), o);
    return m;
  }, [options]);

  const toggleVal = (techValue) => {
    const key = String(techValue);
    const next = selectedSet.has(key)
      ? (selectedEntries || []).filter((e) => String(e.techValue) !== key)
      : [...(selectedEntries || []), { techValue: key }];
    onChange(next);
  };

  const removeVal = (techValue) => {
    const key = String(techValue);
    onChange((selectedEntries || []).filter((e) => String(e.techValue) !== key));
  };

  // Compact display label for a selected option (avoid duplicating code if label already starts with it)
  const labelOf = (techValue) => {
    const tv = String(techValue);
    const o = optionByVal.get(tv);
    if (!o || !o.label || o.label === tv) return tv;
    if (String(o.label).trim().startsWith(tv)) return String(o.label).trim();
    return `${tv} · ${o.label}`;
  };

  const filteredOptions = React.useMemo(() => {
    if (options.length <= SMALL_OPTION_THRESHOLD) return options;
    const q = query.trim();
    const base = onlySelected ? options.filter((o) => selectedSet.has(String(o.techValue))) : options;
    if (!q) return base;
    const hits = [];
    for (const o of base) {
      const m = fuzzyMatchCandidates(q, [
        { field: 'code', text: String(o.techValue) },
        { field: 'label', text: String(o.label || '') }
      ]);
      if (m) hits.push({ o, score: m.score });
    }
    hits.sort((a, b) => b.score - a.score);
    return hits.map((h) => h.o);
  }, [options, query, onlySelected, selectedSet]);

  // Small option set: fast 1-click chips (Foundry style)
  if (options.length <= SMALL_OPTION_THRESHOLD) {
    if (disabled) {
      return (
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4 }}>
          {selectedEntries.length === 0 && <span style={{ fontSize: 12, color: 'var(--rm-muted)' }}>None selected</span>}
          {selectedEntries.map((e) => (
            <span key={e.techValue} className="rm-val-chip" style={{ background: 'var(--rm-accent-soft)', borderColor: 'var(--rm-accent)', color: 'var(--rm-accent)', fontWeight: 500 }}>
              {optionByVal.get(String(e.techValue))?.label || e.techValue}
            </span>
          ))}
        </div>
      );
    }
    return (
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4 }}>
        {options.map((o) => {
          const on = selectedSet.has(String(o.techValue));
          return (
            <button
              key={o.techValue}
              type="button"
              className={`rm-pill ${on ? 'rm-pill--active' : ''}`}
              onClick={() => toggleVal(o.techValue)}
            >
              {on && <Check size={11} />}
              {o.label || o.techValue}
            </button>
          );
        })}
      </div>
    );
  }

  // Large option set (> 12 options): clean Selected strip + searchable scrollable browser

  const visibleChips = showAllChips ? selectedEntries : selectedEntries.slice(0, COLLAPSED_CHIP_LIMIT);
  const hiddenCount = Math.max(0, selectedEntries.length - visibleChips.length);

  const selectAllMatching = () => {
    const merged = new Set(selectedSet);
    filteredOptions.slice(0, 256).forEach((o) => merged.add(String(o.techValue)));
    onChange(Array.from(merged).map((v) => ({ techValue: v })));
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 6, minWidth: 0 }}>
      {/* TOP STRIP: Selected values clearly separated */}
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4, alignItems: 'center' }}>
        {selectedEntries.length === 0 ? (
          <span style={{ fontSize: 12, color: 'var(--rm-muted)' }}>No values selected yet</span>
        ) : (
          <>
            <span className="rm-badge rm-badge--accent">{selectedEntries.length} selected</span>
            {visibleChips.map((e) => (
              <span
                key={e.techValue}
                className="rm-val-chip"
                title={labelOf(e.techValue)}
                style={{
                  display: 'inline-flex',
                  alignItems: 'center',
                  gap: 4,
                  background: 'var(--rm-accent-soft)',
                  borderColor: 'var(--rm-accent)',
                  color: 'var(--rm-accent)',
                  fontWeight: 500
                }}
              >
                <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', maxWidth: 200 }}>
                  {labelOf(e.techValue)}
                </span>
                {!disabled && (
                  <button
                    type="button"
                    aria-label={`Remove ${e.techValue}`}
                    onClick={() => removeVal(e.techValue)}
                    style={{ border: 0, background: 'transparent', padding: 0, cursor: 'pointer', color: 'inherit', display: 'inline-flex' }}
                  >
                    <X size={11} />
                  </button>
                )}
              </span>
            ))}
            {hiddenCount > 0 && (
              <button type="button" className="rm-btn rm-btn--xs" onClick={() => setShowAllChips(true)}>
                +{hiddenCount} more
              </button>
            )}
            {showAllChips && selectedEntries.length > COLLAPSED_CHIP_LIMIT && (
              <button type="button" className="rm-btn rm-btn--xs" onClick={() => setShowAllChips(false)}>
                Show less
              </button>
            )}
          </>
        )}

        {!disabled && (
          <button
            type="button"
            className="rm-btn rm-btn--xs"
            style={{ marginLeft: selectedEntries.length ? 4 : 0 }}
            onClick={() => setBrowserOpen((b) => !b)}
          >
            <Plus size={11} /> {browserOpen ? 'Done' : `Pick options (${options.length})`}
          </button>
        )}
        {!disabled && selectedEntries.length > 0 && (
          <button
            type="button"
            className="rm-btn rm-btn--xs"
            style={{ color: 'var(--rm-muted)' }}
            onClick={() => onChange([])}
          >
            Clear
          </button>
        )}
      </div>

      {/* EXPANDABLE SEARCHABLE BROWSER */}
      {!disabled && browserOpen && (
        <div
          style={{
            border: '1px solid var(--rm-border-strong)',
            borderRadius: 4,
            background: 'var(--rm-surface)',
            overflow: 'hidden'
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 6, padding: '6px 8px', borderBottom: '1px solid var(--rm-border)', background: 'var(--rm-raised)' }}>
            <Search size={13} style={{ color: 'var(--rm-muted)', flexShrink: 0 }} />
            <input
              className="rm-input"
              style={{ height: 26, fontSize: 12, flex: 1 }}
              placeholder={`Search ${options.length} options by code or label…`}
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              autoFocus
            />
            <button
              type="button"
              className={`rm-btn rm-btn--xs ${onlySelected ? 'rm-pill--active' : ''}`}
              onClick={() => setOnlySelected((v) => !v)}
            >
              Selected ({selectedEntries.length})
            </button>
            {query.trim() && filteredOptions.length > 0 && (
              <button type="button" className="rm-btn rm-btn--xs" onClick={selectAllMatching}>
                Select {Math.min(filteredOptions.length, 256)} shown
              </button>
            )}
          </div>

          <div style={{ maxHeight: 220, overflowY: 'auto' }}>
            {filteredOptions.length === 0 && (
              <div style={{ padding: 14, textAlign: 'center', fontSize: 12, color: 'var(--rm-muted)' }}>
                No matching options.
              </div>
            )}
            {filteredOptions.slice(0, 150).map((o) => {
              const on = selectedSet.has(String(o.techValue));
              return (
                <label
                  key={o.techValue}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 8,
                    padding: '5px 10px',
                    borderBottom: '1px solid var(--rm-border)',
                    cursor: 'pointer',
                    fontSize: 12,
                    background: on ? 'var(--rm-accent-soft)' : undefined
                  }}
                >
                  <input type="checkbox" checked={on} onChange={() => toggleVal(o.techValue)} />
                  <span className="rm-mono" style={{ fontWeight: 600, flexShrink: 0, color: on ? 'var(--rm-accent)' : 'var(--rm-text)' }}>
                    {o.techValue}
                  </span>
                  {o.label && o.label !== o.techValue && (
                    <span style={{ color: 'var(--rm-muted)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {o.label}
                    </span>
                  )}
                </label>
              );
            })}
            {filteredOptions.length > 150 && (
              <div style={{ padding: '6px 10px', fontSize: 11, color: 'var(--rm-muted)', textAlign: 'center' }}>
                Showing 150 of {filteredOptions.length} — narrow with search.
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
