import React from 'react';
import { Search, ChevronDown, Check, Plus, Pencil, Eye, AlertTriangle, Save, Upload } from 'lucide-react';
import { api, splitLines } from '../api';
import { fuzzyMatchCandidates } from '../fuzzy';
import { validateTextValues, parseCsvValues } from '../inlineValidation';

const MODE_LABELS = {
  EXACT: 'EXACT',
  EXACT_IGNORE_CASE: 'IGNORE CASE',
  WILDCARD: 'WILDCARD'
};

function modeBadgeClass(mode) {
  if (mode === 'WILDCARD') return 'rm-badge rm-badge--accent';
  if (mode === 'EXACT_IGNORE_CASE') return 'rm-badge rm-badge--ok';
  return 'rm-badge';
}

/**
 * Rich list selector for `is in list` / `is not in list` conditions:
 * - Searchable Foundry combobox (scales to hundreds of managed lists)
 * - Live inline preview of the list's first entries right inside the rule
 * - 1-click "View / Edit list" modal (edit entries, search, live test, save centrally)
 * - 1-click "+ New list" modal that creates a brand-new list and links it straight into this condition
 */
export default function ListConditionCell({
  lists = [],
  tenantId,
  value, // { kind: 'listRef', listId, listName }
  disabled = false,
  onSelectList,
  onListsChanged
}) {
  const [open, setOpen] = React.useState(false);
  const [query, setQuery] = React.useState('');
  const [preview, setPreview] = React.useState(null); // { id, entries, usage }
  const [editModal, setEditModal] = React.useState(null); // { id, name, matchMode, text, usage, filter, probe, probeRes }
  const [createModal, setCreateModal] = React.useState(null); // { name, matchMode, text }
  const [busy, setBusy] = React.useState(false);
  const [modalError, setModalError] = React.useState(null);
  const rootRef = React.useRef(null);
  const inputRef = React.useRef(null);
  const csvRef = React.useRef(null);

  const selectedId = value?.listId ? Number(value.listId) : null;
  const selectedMeta = React.useMemo(
    () => lists.find((l) => Number(l.id) === selectedId) || null,
    [lists, selectedId]
  );

  // Close dropdown on outside click
  React.useEffect(() => {
    if (!open) return undefined;
    const onDown = (e) => {
      if (rootRef.current && !rootRef.current.contains(e.target)) setOpen(false);
    };
    document.addEventListener('mousedown', onDown);
    return () => document.removeEventListener('mousedown', onDown);
  }, [open]);

  React.useEffect(() => {
    if (open) {
      setQuery('');
      setTimeout(() => inputRef.current?.focus(), 0);
    }
  }, [open]);

  // Lazily fetch compact entry preview whenever selected list changes
  const loadPreview = React.useCallback(async (id) => {
    if (!id) { setPreview(null); return; }
    try {
      const [full, usage] = await Promise.all([
        api.get(`/lists/${id}`),
        api.get(`/lists/${id}/usage`).catch(() => null)
      ]);
      setPreview({
        id,
        name: full.name,
        matchMode: full.matchMode || 'EXACT',
        entries: (full.entries || []).map((e) => e.techValue),
        usage
      });
    } catch {
      setPreview(null);
    }
  }, []);

  React.useEffect(() => {
    loadPreview(selectedId);
  }, [selectedId, loadPreview]);

  const filteredLists = React.useMemo(() => {
    const q = query.trim();
    if (!q) return lists;
    const hits = [];
    for (const l of lists) {
      const m = fuzzyMatchCandidates(q, [
        { field: 'name', text: l.name },
        { field: 'mode', text: l.matchMode }
      ]);
      if (m) hits.push({ l, score: m.score });
    }
    hits.sort((a, b) => b.score - a.score);
    return hits.map((h) => h.l);
  }, [lists, query]);

  const openQuickEdit = async () => {
    if (!selectedId) return;
    setModalError(null);
    setBusy(true);
    try {
      const [full, usage] = await Promise.all([
        api.get(`/lists/${selectedId}`),
        api.get(`/lists/${selectedId}/usage`).catch(() => null)
      ]);
      setEditModal({
        id: full.id,
        name: full.name || '',
        matchMode: full.matchMode || 'EXACT',
        text: (full.entries || []).map((e) => e.techValue).join('\n'),
        usage,
        filter: '',
        probe: '',
        probeRes: null
      });
    } catch (e) {
      setModalError(e.message);
    } finally {
      setBusy(false);
    }
  };

  const runProbe = async () => {
    if (!editModal || !editModal.probe) return;
    try {
      const res = await api.post('/lists/test', {
        matchMode: editModal.matchMode,
        values: splitLines(editModal.text),
        value: editModal.probe
      });
      setEditModal((p) => (p ? { ...p, probeRes: res } : p));
    } catch {
      // ignore probe errors
    }
  };

  const saveQuickEdit = async (e) => {
    e.preventDefault();
    if (!editModal) return;
    setBusy(true);
    setModalError(null);
    try {
      const updated = await api.put(`/lists/${editModal.id}`, {
        name: editModal.name,
        matchMode: editModal.matchMode,
        values: splitLines(editModal.text)
      });
      setEditModal(null);
      await loadPreview(updated.id);
      if (onSelectList && updated.name !== value?.listName) {
        onSelectList(updated);
      }
      await onListsChanged?.();
    } catch (err) {
      setModalError(err.message);
    } finally {
      setBusy(false);
    }
  };

  const saveNewList = async (e) => {
    e.preventDefault();
    if (!createModal) return;
    setBusy(true);
    setModalError(null);
    try {
      const created = await api.post('/lists', {
        name: createModal.name,
        tenantId: tenantId || null,
        matchMode: createModal.matchMode,
        values: splitLines(createModal.text)
      });
      setCreateModal(null);
      onSelectList?.(created);
      await onListsChanged?.();
      await loadPreview(created.id);
    } catch (err) {
      setModalError(err.message);
    } finally {
      setBusy(false);
    }
  };

  const importCsvInto = async (e, target) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const text = await file.text();
    const imported = parseCsvValues(text);
    if (!imported.length) return;
    if (target === 'edit') {
      setEditModal((p) => {
        if (!p) return p;
        const merged = Array.from(new Set([...splitLines(p.text), ...imported]));
        return { ...p, text: merged.join('\n') };
      });
    } else {
      setCreateModal((p) => {
        if (!p) return p;
        const merged = Array.from(new Set([...splitLines(p.text), ...imported]));
        return { ...p, text: merged.join('\n') };
      });
    }
    e.target.value = '';
  };

  const editLines = React.useMemo(() => (editModal ? splitLines(editModal.text) : []), [editModal?.text]);
  const editInvalid = React.useMemo(
    () => (editModal?.matchMode === 'WILDCARD' ? validateTextValues(editLines, false).invalidLines : []),
    [editLines, editModal?.matchMode]
  );

  const createLines = React.useMemo(() => (createModal ? splitLines(createModal.text) : []), [createModal?.text]);
  const createInvalid = React.useMemo(
    () => (createModal?.matchMode === 'WILDCARD' ? validateTextValues(createLines, false).invalidLines : []),
    [createLines, createModal?.matchMode]
  );

  const entryCount = preview?.id === selectedId
    ? preview.entries.length
    : (selectedMeta?.entryCount ?? 0);
  const mode = preview?.id === selectedId
    ? preview.matchMode
    : (selectedMeta?.matchMode || 'EXACT');
  const displayName = selectedMeta?.name || value?.listName || (selectedId ? `List #${selectedId}` : null);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 6, minWidth: 0 }}>
      <div style={{ display: 'flex', gap: 6, alignItems: 'center', flexWrap: 'wrap' }}>
        {disabled ? (
          <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
            <span className="rm-badge rm-badge--accent" style={{ fontSize: 11, textTransform: 'none' }}>
              {displayName || 'No list selected'}
            </span>
            {selectedId && (
              <>
                <span className={modeBadgeClass(mode)}>{MODE_LABELS[mode] || mode}</span>
                <span style={{ fontSize: 11.5, color: 'var(--rm-muted)' }}>
                  {entryCount.toLocaleString()} entries
                </span>
                <button type="button" className="rm-btn rm-btn--xs" onClick={openQuickEdit}>
                  <Eye size={11} /> View entries
                </button>
              </>
            )}
          </div>
        ) : (
          <>
            <div ref={rootRef} className="rm-combo" style={{ flex: '1 1 200px', minWidth: 160 }}>
              <button
                type="button"
                className="rm-combo__trigger"
                aria-haspopup="listbox"
                aria-expanded={String(open)}
                onClick={() => setOpen((o) => !o)}
              >
                <span className="rm-combo__label">
                  {displayName || 'Select a managed list…'}
                </span>
                {selectedId && (
                  <span className={modeBadgeClass(mode)} style={{ fontSize: 9.5 }}>
                    {MODE_LABELS[mode] || mode} · {entryCount}
                  </span>
                )}
                <ChevronDown size={13} style={{ color: 'var(--rm-muted)', flexShrink: 0 }} />
              </button>

              {open && (
                <div className="rm-combo__popover" role="listbox">
                  <div className="rm-combo__search">
                    <Search size={13} style={{ color: 'var(--rm-muted)', flexShrink: 0 }} />
                    <input
                      ref={inputRef}
                      value={query}
                      onChange={(e) => setQuery(e.target.value)}
                      placeholder={`Search ${lists.length} managed lists…`}
                    />
                  </div>
                  <div className="rm-combo__list">
                    {filteredLists.length === 0 && (
                      <div style={{ padding: 14, textAlign: 'center', fontSize: 12, color: 'var(--rm-muted)' }}>
                        No lists match &ldquo;{query}&rdquo;.
                      </div>
                    )}
                    {filteredLists.map((l) => {
                      const isSel = Number(l.id) === selectedId;
                      return (
                        <button
                          key={l.id}
                          type="button"
                          role="option"
                          aria-selected={String(isSel)}
                          className={`rm-combo__item ${isSel ? 'rm-combo__item--selected' : ''}`}
                          onClick={() => { setOpen(false); onSelectList?.(l); }}
                        >
                          <div style={{ flex: 1, minWidth: 0 }}>
                            <div style={{ fontWeight: 500, fontSize: 12.5, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                              {l.name}
                            </div>
                          </div>
                          <span className={modeBadgeClass(l.matchMode)} style={{ fontSize: 9.5 }}>
                            {MODE_LABELS[l.matchMode] || l.matchMode}
                          </span>
                          <span className="rm-mono" style={{ fontSize: 11, color: 'var(--rm-muted)', minWidth: 32, textAlign: 'right' }}>
                            {l.entryCount}
                          </span>
                          {isSel && <Check size={12} style={{ color: 'var(--rm-accent)', flexShrink: 0 }} />}
                        </button>
                      );
                    })}
                  </div>
                  <div style={{ padding: 6, borderTop: '1px solid var(--rm-border)', background: 'var(--rm-raised)' }}>
                    <button
                      type="button"
                      className="rm-btn rm-btn--xs"
                      style={{ width: '100%', justifyContent: 'center' }}
                      onClick={() => {
                        setOpen(false);
                        setModalError(null);
                        setCreateModal({ name: query.trim(), matchMode: 'WILDCARD', text: '' });
                      }}
                    >
                      <Plus size={11} /> Create new list{query.trim() ? ` "${query.trim()}"` : '…'}
                    </button>
                  </div>
                </div>
              )}
            </div>

            {selectedId && (
              <button
                type="button"
                className="rm-btn rm-btn--xs"
                onClick={openQuickEdit}
                title="View & edit entries of this managed list directly here"
              >
                <Pencil size={11} /> View / Edit ({entryCount})
              </button>
            )}
            <button
              type="button"
              className="rm-btn rm-btn--xs"
              onClick={() => {
                setModalError(null);
                setCreateModal({ name: '', matchMode: 'WILDCARD', text: '' });
              }}
              title="Create a brand-new managed list and link it to this rule"
            >
              <Plus size={11} /> New list
            </button>
          </>
        )}
      </div>

      {/* INLINE ENTRY PREVIEW RIGHT INSIDE THE CONDITION */}
      {preview && preview.id === selectedId && preview.entries.length > 0 && (
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4, alignItems: 'center' }}>
          {preview.entries.slice(0, 5).map((val, i) => (
            <span key={i} className="rm-val-chip rm-mono" style={{ fontSize: 11 }} title={val}>{val}</span>
          ))}
          {preview.entries.length > 5 && (
            <button
              type="button"
              className="rm-btn rm-btn--xs"
              style={{ height: 20, fontSize: 11, color: 'var(--rm-accent)', borderColor: 'transparent', background: 'transparent' }}
              onClick={openQuickEdit}
            >
              +{preview.entries.length - 5} more…
            </button>
          )}
          {preview.usage && ((preview.usage.activeRuleCount || 0) + (preview.usage.draftRuleCount || 0) > 1) && (
            <span style={{ fontSize: 11, color: 'var(--rm-muted)', marginLeft: 'auto' }}>
              Shared across {Math.max(preview.usage.activeRuleCount || 0, preview.usage.draftRuleCount || 0)} rules
            </span>
          )}
        </div>
      )}

      {/* QUICK VIEW / EDIT LIST MODAL RIGHT OVER THE RULE */}
      {editModal && (
        <div className="rm-modal-backdrop" onClick={() => setEditModal(null)}>
          <div className="rm-modal rm-modal--wide" onClick={(e) => e.stopPropagation()}>
            <div className="rm-header" style={{ marginBottom: 10 }}>
              <div>
                <h3 style={{ margin: 0, fontSize: 15 }}>
                  {disabled ? 'Managed List' : 'Edit Managed List'} — {editModal.name}
                </h3>
                <div style={{ fontSize: 12, color: 'var(--rm-muted)' }}>
                  Central list · {editLines.length.toLocaleString()} entries · {MODE_LABELS[editModal.matchMode] || editModal.matchMode}
                </div>
              </div>
              <button type="button" className="rm-btn rm-btn--sm" onClick={() => setEditModal(null)}>Close</button>
            </div>

            {modalError && <div className="rm-alert rm-alert--error">{modalError}</div>}

            {!disabled && editModal.usage && (editModal.usage.activeRuleCount > 0 || editModal.usage.draftRuleCount > 1) && (
              <div className="rm-alert rm-alert--warn" style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 12 }}>
                <AlertTriangle size={14} style={{ flexShrink: 0 }} />
                <span>
                  Used in <strong>{editModal.usage.activeRuleCount}</strong> active and <strong>{editModal.usage.draftRuleCount}</strong> draft rule(s).
                  Saving updates this central list for all referencing rules.
                </span>
              </div>
            )}

            <form onSubmit={saveQuickEdit} style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div className="rm-grid rm-grid--2">
                <div>
                  <label className="rm-label">List name</label>
                  <input
                    className="rm-input"
                    disabled={disabled}
                    required
                    value={editModal.name}
                    onChange={(e) => setEditModal({ ...editModal, name: e.target.value })}
                  />
                </div>
                <div>
                  <label className="rm-label">Match mode</label>
                  <select
                    className="rm-select"
                    disabled={disabled}
                    value={editModal.matchMode}
                    onChange={(e) => setEditModal({ ...editModal, matchMode: e.target.value })}
                  >
                    <option value="EXACT">Exact (case-sensitive)</option>
                    <option value="EXACT_IGNORE_CASE">Ignore case</option>
                    <option value="WILDCARD">Wildcard (* ? #)</option>
                  </select>
                </div>
              </div>

              <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
                <input
                  type="search"
                  className="rm-input"
                  style={{ flex: 1 }}
                  placeholder={`Search inside ${editLines.length} entries…`}
                  value={editModal.filter}
                  onChange={(e) => setEditModal({ ...editModal, filter: e.target.value })}
                />
                {!disabled && (
                  <>
                    <input ref={csvRef} type="file" accept=".csv,.txt" style={{ display: 'none' }} onChange={(e) => importCsvInto(e, 'edit')} />
                    <button type="button" className="rm-btn rm-btn--sm" onClick={() => csvRef.current?.click()}>
                      <Upload size={12} /> Import CSV
                    </button>
                  </>
                )}
              </div>

              {editModal.filter.trim() && (
                <div style={{ fontSize: 11.5, color: 'var(--rm-muted)' }}>
                  Matches ({editLines.filter((v) => v.toLowerCase().includes(editModal.filter.trim().toLowerCase())).length}):{' '}
                  <span className="rm-mono">
                    {editLines.filter((v) => v.toLowerCase().includes(editModal.filter.trim().toLowerCase())).slice(0, 8).join(' · ') || 'none'}
                  </span>
                </div>
              )}

              {editInvalid.length > 0 && (
                <div className="rm-alert rm-alert--error" style={{ marginBottom: 0 }}>
                  Line {editInvalid[0].line}: <span className="rm-mono">{editInvalid[0].value}</span> — {editInvalid[0].message}
                </div>
              )}

              <textarea
                className="rm-textarea"
                rows={10}
                readOnly={disabled}
                value={editModal.text}
                onChange={(e) => setEditModal({ ...editModal, text: e.target.value })}
                placeholder="One entry per line…"
              />

              {/* Compact live tester right inside modal */}
              <div style={{ display: 'flex', gap: 6, alignItems: 'center', padding: 8, border: '1px solid var(--rm-border)', borderRadius: 4, background: 'var(--rm-raised)' }}>
                <input
                  className="rm-input rm-mono"
                  style={{ flex: 1, height: 28 }}
                  placeholder="Test a sample value against this list…"
                  value={editModal.probe}
                  onChange={(e) => setEditModal({ ...editModal, probe: e.target.value, probeRes: null })}
                  onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); runProbe(); } }}
                />
                <button type="button" className="rm-btn rm-btn--sm" onClick={runProbe}>Test</button>
                {editModal.probeRes && (
                  <span className={`rm-badge ${editModal.probeRes.matched ? 'rm-badge--ok' : ''}`}>
                    {editModal.probeRes.matched ? `MATCH: ${editModal.probeRes.matchedEntry}` : 'NO MATCH'}
                  </span>
                )}
              </div>

              {!disabled && (
                <div className="rm-actions" style={{ justifyContent: 'flex-end' }}>
                  <button type="button" className="rm-btn" onClick={() => setEditModal(null)}>Cancel</button>
                  <button type="submit" className="rm-btn rm-btn--primary" disabled={busy || editInvalid.length > 0}>
                    <Save size={13} /> Save central list
                  </button>
                </div>
              )}
            </form>
          </div>
        </div>
      )}

      {/* CREATE NEW LIST MODAL RIGHT FROM INSIDE THE RULE */}
      {createModal && (
        <div className="rm-modal-backdrop" onClick={() => setCreateModal(null)}>
          <div className="rm-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 10px', fontSize: 15 }}>Create &amp; link new managed list</h3>
            {modalError && <div className="rm-alert rm-alert--error">{modalError}</div>}
            <form onSubmit={saveNewList} style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div className="rm-grid rm-grid--2">
                <div>
                  <label className="rm-label">List name *</label>
                  <input
                    className="rm-input"
                    required
                    autoFocus
                    placeholder="e.g. Watchlist entries"
                    value={createModal.name}
                    onChange={(e) => setCreateModal({ ...createModal, name: e.target.value })}
                  />
                </div>
                <div>
                  <label className="rm-label">Match mode</label>
                  <select
                    className="rm-select"
                    value={createModal.matchMode}
                    onChange={(e) => setCreateModal({ ...createModal, matchMode: e.target.value })}
                  >
                    <option value="EXACT">Exact (case-sensitive)</option>
                    <option value="EXACT_IGNORE_CASE">Ignore case</option>
                    <option value="WILDCARD">Wildcard (* ? #)</option>
                  </select>
                </div>
              </div>
              {createInvalid.length > 0 && (
                <div className="rm-alert rm-alert--error" style={{ marginBottom: 0 }}>
                  Line {createInvalid[0].line}: <span className="rm-mono">{createInvalid[0].value}</span> — {createInvalid[0].message}
                </div>
              )}
              <div>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 4 }}>
                  <label className="rm-label" style={{ marginBottom: 0 }}>Entries (one per line · commas preserved)</label>
                  <input ref={csvRef} type="file" accept=".csv,.txt" style={{ display: 'none' }} onChange={(e) => importCsvInto(e, 'create')} />
                  <button type="button" className="rm-btn rm-btn--xs" onClick={() => csvRef.current?.click()}>
                    <Upload size={11} /> Import CSV
                  </button>
                </div>
                <textarea
                  className="rm-textarea"
                  rows={7}
                  value={createModal.text}
                  onChange={(e) => setCreateModal({ ...createModal, text: e.target.value })}
                  placeholder="Example Corp., Ltd.&#10;PARTNER-###&#10;*PREFIX*"
                />
              </div>
              <div className="rm-actions" style={{ justifyContent: 'flex-end' }}>
                <button type="button" className="rm-btn" onClick={() => setCreateModal(null)}>Cancel</button>
                <button type="submit" className="rm-btn rm-btn--primary" disabled={busy || createInvalid.length > 0}>
                  Create &amp; link to rule
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
}
