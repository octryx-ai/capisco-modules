import React from 'react';
import { Plus, Search, Upload, Download, Trash2, Sparkles, AlertTriangle } from 'lucide-react';
import { api, splitLines } from '../api';
import { validateTextValues, parseCsvValues, toCsvText } from '../inlineValidation';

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

function isWildcardEntry(entry) {
  return /(?<!\\)[*?#]/.test(String(entry || ''));
}

function splitBreakdown(mode, values) {
  if (mode === 'EXACT') return 'exact only';
  if (mode === 'EXACT_IGNORE_CASE') return 'exact, case ignored';
  let patterns = 0;
  for (const v of values) {
    if (isWildcardEntry(v)) patterns++;
  }
  const exact = values.length - patterns;
  return `${exact} exact · ${patterns} patterns`;
}

function analyzeHygiene(rawText, mode) {
  const lines = String(rawText || '').split(/\r?\n/);
  const seen = new Set();
  let duplicates = 0;
  let trailingSpaces = 0;
  for (const raw of lines) {
    if (!raw.trim()) continue;
    if (raw !== raw.trim()) trailingSpaces++;
    const key = mode === 'EXACT' ? raw.trim() : raw.trim().toLowerCase();
    if (seen.has(key)) duplicates++;
    else seen.add(key);
  }
  return { duplicates, trailingSpaces };
}

function buildTrySamples(values, mode) {
  const samples = [];
  const seen = new Set();
  const add = (v) => {
    const s = String(v || '').trim();
    if (!s || seen.has(s) || samples.length >= 5) return;
    seen.add(s);
    samples.push(s);
  };
  for (const v of values.slice(0, 12)) {
    if (mode === 'WILDCARD' && isWildcardEntry(v)) {
      const expanded = v
        .replace(/\\\*/g, '\u0001')
        .replace(/\*/g, 'SAMPLE')
        .replace(/\?/g, 'X')
        .replace(/#/g, '7')
        .replace(/\u0001/g, '*');
      add(expanded);
    } else {
      add(v);
    }
  }
  add('UNMATCHED VALUE');
  return samples;
}

function LivePatternTester({ listName, matchMode, values }) {
  const [probe, setProbe] = React.useState('');
  const [res, setRes] = React.useState(null);
  const [busy, setBusy] = React.useState(false);

  const tries = React.useMemo(() => buildTrySamples(values, matchMode), [values, matchMode]);

  // Pre-seed probe when switching lists
  React.useEffect(() => {
    setProbe(tries[0] || '');
    setRes(null);
  }, [listName]);

  // Live debounced evaluation against the real backend matcher
  React.useEffect(() => {
    let cancelled = false;
    if (!probe) {
      setRes(null);
      return undefined;
    }
    const t = setTimeout(() => {
      setBusy(true);
      api.post('/lists/test', { matchMode: matchMode || 'EXACT', values: values || [], value: probe })
        .then((out) => { if (!cancelled) setRes(out); })
        .catch(() => { if (!cancelled) setRes(null); })
        .finally(() => { if (!cancelled) setBusy(false); });
    }, 110);
    return () => { cancelled = true; clearTimeout(t); };
  }, [probe, matchMode, values]);

  const ok = !!res?.matched;

  return (
    <aside className="rm-panel" aria-label="Pattern tester">
      <div className="rm-panel__head">
        <span className="rm-panel__title">Live pattern tester</span>
      </div>
      <div className="rm-panel__body" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        <label className="rm-label" htmlFor="rm-list-probe" style={{ marginBottom: 0 }}>
          Test a value against this list
        </label>
        <input
          id="rm-list-probe"
          className="rm-input rm-mono"
          value={probe}
          onChange={(e) => setProbe(e.target.value)}
          placeholder="Type a sample value..."
        />
        <div
          style={{
            display: 'flex',
            flexDirection: 'column',
            gap: 2,
            padding: 10,
            borderRadius: 4,
            border: `1px solid ${ok ? 'var(--cs-ok)' : 'var(--cs-border-strong)'}`,
            background: ok ? 'var(--cs-ok-soft)' : 'var(--cs-sunken)',
            color: ok ? 'var(--cs-ok-ink)' : 'var(--cs-muted)'
          }}
        >
          <span style={{ fontSize: 11, fontWeight: 600, letterSpacing: '0.04em', textTransform: 'uppercase' }}>
            {busy ? 'Checking…' : !probe ? 'Enter a value' : ok ? 'Match' : 'No match'}
          </span>
          <span className="rm-mono" style={{ fontSize: 12, wordBreak: 'break-word' }}>
            {!probe
              ? 'Live result appears here'
              : ok
                ? (res.matchedEntry === probe ? `exact entry ${res.matchedEntry}` : `pattern ${res.matchedEntry}`)
                : `nothing in ${listName || 'this list'} matches`}
          </span>
        </div>

        {tries.length > 0 && (
          <>
            <div style={{ fontSize: 11, fontWeight: 600, letterSpacing: '0.04em', textTransform: 'uppercase', color: 'var(--cs-muted)', paddingTop: 4 }}>
              Try
            </div>
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4 }}>
              {tries.map((v) => (
                <button
                  key={v}
                  type="button"
                  onClick={() => setProbe(v)}
                  className="rm-btn rm-btn--xs rm-mono"
                  style={{ maxWidth: '100%', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', display: 'inline-block', textAlign: 'left' }}
                >
                  {v.length > 26 ? `${v.slice(0, 25)}…` : v}
                </button>
              ))}
            </div>
          </>
        )}

        <div style={{ fontSize: 12, color: 'var(--cs-muted)', borderTop: '1px solid var(--cs-border)', paddingTop: 10 }}>
          Exact entries are looked up first, then prefix, suffix and contains patterns. Limits: 50 000 entries, 2 048 patterns per list.
        </div>
      </div>
    </aside>
  );
}

export default function ListsPage({ embeddedTenantId, onListsChanged }) {
  const [lists, setLists] = React.useState([]);
  const [searchResults, setSearchResults] = React.useState(null);
  const [tenants, setTenants] = React.useState([]);
  const [search, setSearch] = React.useState('');
  const [selected, setSelected] = React.useState(null);
  const [usage, setUsage] = React.useState(null);
  const [entryFilter, setEntryFilter] = React.useState('');
  const [editText, setEditText] = React.useState('');
  const fileInputRef = React.useRef(null);
  const [editMode, setEditMode] = React.useState('EXACT');
  const [editName, setEditName] = React.useState('');
  const [creating, setCreating] = React.useState(false);
  const [createForm, setCreateForm] = React.useState({
    name: '', description: '', tenantId: embeddedTenantId || '', matchMode: 'WILDCARD', rawText: ''
  });
  const [error, setError] = React.useState(null);
  const [msg, setMsg] = React.useState(null);

  const openList = React.useCallback(async (id) => {
    setError(null);
    setMsg(null);
    setUsage(null);
    setEntryFilter('');
    try {
      const [full, useInfo] = await Promise.all([
        api.get(`/lists/${id}`),
        api.get(`/lists/${id}/usage`).catch(() => null)
      ]);
      setSelected(full);
      setUsage(useInfo);
      setEditName(full.name || '');
      setEditMode(full.matchMode || 'EXACT');
      setEditText((full.entries || []).map((e) => e.techValue).join('\n'));
    } catch (e) {
      setError(e.message);
    }
  }, []);

  const load = React.useCallback(async () => {
    setError(null);
    try {
      const q = embeddedTenantId ? `?tenantId=${encodeURIComponent(embeddedTenantId)}` : '';
      const [ls, tns] = await Promise.all([api.get(`/lists${q}`), api.get('/tenants')]);
      const nextLists = ls || [];
      setLists(nextLists);
      setTenants(tns || []);
      if (!embeddedTenantId && tns?.length && !createForm.tenantId) {
        setCreateForm((p) => ({ ...p, tenantId: tns[0].key }));
      }
      if (nextLists.length > 0) {
        setSelected((prev) => {
          if (prev && nextLists.some((x) => x.id === prev.id)) return prev;
          const preferred = nextLists.find((x) => x.matchMode === 'WILDCARD') || nextLists[0];
          openList(preferred.id);
          return prev;
        });
      }
    } catch (e) {
      setError(e.message);
    }
  }, [embeddedTenantId, openList]);

  React.useEffect(() => { load(); }, [load]);

  // Deep fuzzy search across list names, descriptions, AND actual list entries
  React.useEffect(() => {
    const q = search.trim();
    if (q.length < 2) {
      setSearchResults(null);
      return undefined;
    }
    let cancelled = false;
    const t = setTimeout(() => {
      const qs = new URLSearchParams({ q });
      if (embeddedTenantId) qs.set('tenantId', embeddedTenantId);
      api.get(`/lists/search?${qs.toString()}`)
        .then((rows) => { if (!cancelled) setSearchResults(rows || []); })
        .catch(() => { if (!cancelled) setSearchResults(null); });
    }, 140);
    return () => { cancelled = true; clearTimeout(t); };
  }, [search, embeddedTenantId]);

  const draftValues = React.useMemo(() => splitLines(editText), [editText]);
  const liveCheck = React.useMemo(
    () => (editMode === 'WILDCARD' ? validateTextValues(draftValues, false) : { invalidLines: [] }),
    [draftValues, editMode]
  );
  const hygiene = React.useMemo(() => analyzeHygiene(editText, editMode), [editText, editMode]);

  const cleanUpEntries = () => {
    const seen = new Set();
    const cleaned = [];
    for (const raw of String(editText || '').split(/\r?\n/)) {
      let v = raw.trim();
      if (!v) continue;
      if (editMode === 'WILDCARD') {
        // Fix lone trailing backslash so patterns compile cleanly
        let bs = 0;
        for (let i = v.length - 1; i >= 0 && v[i] === '\\'; i--) bs++;
        if (bs % 2 === 1) v = v.slice(0, -1);
      }
      if (!v) continue;
      const key = editMode === 'EXACT' ? v : v.toLowerCase();
      if (seen.has(key)) continue;
      seen.add(key);
      cleaned.push(v);
    }
    setEditText(cleaned.join('\n'));
    setMsg(`Cleaned up list entries (${cleaned.length} unique valid entries ready to save).`);
  };

  const importCsv = async (e) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const text = await file.text();
    const imported = parseCsvValues(text);
    if (!imported.length) return;
    const merged = Array.from(new Set([...draftValues, ...imported]));
    setEditText(merged.join('\n'));
    setMsg(`Imported ${imported.length} value(s) from ${file.name} (${merged.length} unique total). Save to apply.`);
    e.target.value = '';
  };

  const exportCsv = () => {
    const blob = new Blob([toCsvText(draftValues)], { type: 'text/csv;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${(editName || 'value-list').replace(/[^a-z0-9_-]+/gi, '_')}.csv`;
    a.click();
    URL.revokeObjectURL(url);
  };

  const saveList = async (e) => {
    e.preventDefault();
    if (!selected) return;
    setError(null);
    setMsg(null);
    try {
      const updated = await api.put(`/lists/${selected.id}`, {
        name: editName,
        matchMode: editMode,
        values: draftValues
      });
      setSelected(updated);
      setMsg('List saved.');
      await load();
      onListsChanged?.();
    } catch (err) {
      setError(err.message);
    }
  };

  const createList = async (e) => {
    e.preventDefault();
    setError(null);
    try {
      const created = await api.post('/lists', {
        name: createForm.name,
        description: createForm.description,
        tenantId: embeddedTenantId || createForm.tenantId || null,
        matchMode: createForm.matchMode,
        values: splitLines(createForm.rawText)
      });
      setCreating(false);
      setCreateForm({ name: '', description: '', tenantId: embeddedTenantId || tenants[0]?.key || '', matchMode: 'WILDCARD', rawText: '' });
      await load();
      onListsChanged?.();
      openList(created.id);
    } catch (err) {
      setError(err.message);
    }
  };

  const deleteList = async (id) => {
    if (!window.confirm('Delete this value list?')) return;
    try {
      await api.del(`/lists/${id}`);
      if (selected?.id === id) setSelected(null);
      await load();
      onListsChanged?.();
    } catch (err) {
      setError(err.message);
    }
  };

  const filtered = searchResults ?? lists.filter((l) =>
    !search.trim() || (l.name || '').toLowerCase().includes(search.trim().toLowerCase())
  );

  const totalEntriesAll = lists.reduce((acc, l) => acc + (l.entryCount || 0), 0);
  const matchingLines = entryFilter.trim()
    ? draftValues.filter((v) => v.toLowerCase().includes(entryFilter.trim().toLowerCase()))
    : draftValues;

  const usageSummary = React.useMemo(() => {
    if (!usage) return null;
    const refs = (usage.activeRules || []).slice(0, 4).map((r) => `#${r.ruleNumber ?? r.position}`);
    if (refs.length > 0) return `Used in ${refs.join(', ')}${(usage.activeRuleCount || 0) > refs.length ? ` +${usage.activeRuleCount - refs.length}` : ''}`;
    if ((usage.draftRuleCount || 0) > 0) return `Used in ${usage.draftRuleCount} draft rule(s)`;
    return 'Not referenced yet';
  }, [usage]);

  const hasHygieneIssues = hygiene.duplicates > 0 || hygiene.trailingSpaces > 0 || liveCheck.invalidLines.length > 0;

  const body = (
    <div>
      {embeddedTenantId && (
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
          <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
            {lists.length} list(s) · {totalEntriesAll.toLocaleString()} entries total
          </span>
          <div className="rm-actions">
            <input ref={fileInputRef} type="file" accept=".csv,.txt" style={{ display: 'none' }} onChange={importCsv} />
            {selected && (
              <>
                <button type="button" className="rm-btn rm-btn--sm" onClick={() => fileInputRef.current?.click()}>
                  <Upload size={13} /> Import CSV
                </button>
                <button type="button" className="rm-btn rm-btn--sm" onClick={exportCsv}>
                  <Download size={13} /> Export CSV
                </button>
              </>
            )}
            <button type="button" className="rm-btn rm-btn--primary rm-btn--sm" onClick={() => setCreating(true)}>
              <Plus size={13} /> New list
            </button>
          </div>
        </div>
      )}

      {error && <div className="rm-alert rm-alert--error">{error}</div>}
      {msg && <div className="rm-alert rm-alert--ok">{msg}</div>}

      <div className="rm-lists-grid">
        {/* LEFT COLUMN: Foundry flat hairline table of lists */}
        <section className="rm-panel" aria-label="Lists">
          <div className="rm-panel__head" style={{ padding: '8px 10px' }}>
            <div style={{ position: 'relative', width: '100%' }}>
              <Search size={13} style={{ position: 'absolute', left: 8, top: 8, color: 'var(--cs-muted)' }} />
              <input
                className="rm-input"
                style={{ paddingLeft: 26, height: 28 }}
                placeholder="Search lists & entries…"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
              />
            </div>
          </div>
          <div style={{ overflowX: 'auto' }}>
            <table className="rm-table" style={{ tableLayout: 'fixed' }}>
              <colgroup>
                <col />
                <col style={{ width: 82 }} />
                <col style={{ width: 64 }} />
              </colgroup>
              <thead>
                <tr>
                  <th>List</th>
                  <th>Match</th>
                  <th className="num">Entries</th>
                </tr>
              </thead>
              <tbody>
                {filtered.map((l) => {
                  const isSel = selected?.id === l.id;
                  return (
                    <tr
                      key={l.id}
                      onClick={() => openList(l.id)}
                      style={{
                        cursor: 'pointer',
                        background: isSel ? 'var(--cs-accent-soft)' : undefined,
                        boxShadow: isSel ? 'inset 3px 0 0 var(--cs-accent)' : undefined
                      }}
                    >
                      <td style={{ overflow: 'hidden' }}>
                        <div style={{ fontWeight: 500, color: 'var(--cs-ink)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }} title={l.name}>
                          {l.name}
                        </div>
                        {l.matches?.[0] && l.matches[0].field === 'entry' && (
                          <div className="rm-mono" style={{ fontSize: 11, color: 'var(--cs-accent)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            Hit: {l.matches[0].snippet}
                          </div>
                        )}
                      </td>
                      <td>
                        <span className={modeBadgeClass(l.matchMode)}>
                          {MODE_LABELS[l.matchMode] || l.matchMode}
                        </span>
                      </td>
                      <td className="num">{(l.entryCount || 0).toLocaleString()}</td>
                    </tr>
                  );
                })}
                {filtered.length === 0 && (
                  <tr>
                    <td colSpan={3} style={{ textAlign: 'center', color: 'var(--cs-muted)', padding: 20 }}>
                      No lists found.
                    </td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
        </section>

        {/* CENTER COLUMN: Selected list entries + hygiene + inline error + editor */}
        <section className="rm-panel" aria-label="Entries">
          {!selected ? (
            <div style={{ padding: 36, textAlign: 'center', color: 'var(--cs-muted)' }}>
              Select a list on the left to inspect its entries, clean duplicates, or test patterns live.
            </div>
          ) : (
            <form onSubmit={saveList}>
              <div className="rm-panel__head">
                <input
                  className="rm-input"
                  style={{ width: 'auto', flex: '0 1 220px', fontWeight: 600, height: 28 }}
                  value={editName}
                  onChange={(e) => setEditName(e.target.value)}
                  aria-label="List name"
                />
                <select
                  className="rm-select"
                  style={{ width: 'auto', height: 28, fontSize: 12 }}
                  value={editMode}
                  onChange={(e) => setEditMode(e.target.value)}
                  aria-label="Match mode"
                >
                  <option value="EXACT">EXACT</option>
                  <option value="EXACT_IGNORE_CASE">IGNORE CASE</option>
                  <option value="WILDCARD">WILDCARD</option>
                </select>
                <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                  {splitBreakdown(editMode, draftValues)}
                </span>
                <div style={{ flex: '1 1 auto' }} />
                {usageSummary && (
                  <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>{usageSummary}</span>
                )}
              </div>

              <div className="rm-panel__body" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                {hasHygieneIssues && (
                  <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, alignItems: 'center' }}>
                    {hygiene.duplicates > 0 && (
                      <span className="rm-badge rm-badge--warn">{hygiene.duplicates} DUPLICATE{hygiene.duplicates === 1 ? '' : 'S'}</span>
                    )}
                    {hygiene.trailingSpaces > 0 && (
                      <span className="rm-badge rm-badge--warn">{hygiene.trailingSpaces} TRAILING SPACE{hygiene.trailingSpaces === 1 ? '' : 'S'}</span>
                    )}
                    {liveCheck.invalidLines.length > 0 && (
                      <span className="rm-badge rm-badge--danger">
                        {liveCheck.invalidLines.length} INVALID PATTERN{liveCheck.invalidLines.length === 1 ? '' : 'S'}
                      </span>
                    )}
                    <button type="button" className="rm-btn rm-btn--xs" onClick={cleanUpEntries}>
                      <Sparkles size={11} /> Clean up
                    </button>
                  </div>
                )}

                <input
                  type="search"
                  className="rm-input"
                  placeholder={`Search ${draftValues.length} entries`}
                  value={entryFilter}
                  onChange={(e) => setEntryFilter(e.target.value)}
                />

                {entryFilter.trim() && (
                  <div style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                    Matching ({matchingLines.length}):{' '}
                    <span className="rm-mono">
                      {matchingLines.slice(0, 8).join(' · ') || 'none'}
                    </span>
                  </div>
                )}

                {liveCheck.invalidLines.length > 0 && (
                  <div
                    style={{
                      display: 'flex',
                      gap: 8,
                      alignItems: 'center',
                      padding: '6px 8px',
                      border: '1px solid var(--cs-danger)',
                      borderRadius: 4,
                      background: 'var(--cs-danger-soft)',
                      color: 'var(--cs-danger-ink)',
                      fontSize: 12
                    }}
                  >
                    <AlertTriangle size={14} style={{ flexShrink: 0 }} />
                    <span style={{ fontWeight: 600 }}>Line {liveCheck.invalidLines[0].line}</span>
                    <span className="rm-mono">{liveCheck.invalidLines[0].value}</span>
                    <span>{liveCheck.invalidLines[0].message}</span>
                  </div>
                )}

                <label htmlFor="rm-list-bulk" style={{ fontSize: 12, color: 'var(--cs-muted)', display: 'block' }}>
                  One entry per line. Commas stay part of the entry. <span className="rm-mono">*</span> matches any text, <span className="rm-mono">?</span> one character, <span className="rm-mono">#</span> one digit, <span className="rm-mono">\*</span> a literal star.
                </label>
                <textarea
                  id="rm-list-bulk"
                  className="rm-textarea"
                  rows={14}
                  value={editText}
                  onChange={(e) => setEditText(e.target.value)}
                  placeholder="One value or wildcard pattern per line..."
                />

                <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center', fontSize: 12, color: 'var(--cs-muted)' }}>
                  <span>Showing {draftValues.length.toLocaleString()} entries</span>
                  <div style={{ flex: '1 1 auto' }} />
                  <button type="button" className="rm-btn rm-btn--sm rm-btn--danger" onClick={() => deleteList(selected.id)}>
                    <Trash2 size={12} /> Delete
                  </button>
                  <button type="submit" className="rm-btn rm-btn--primary rm-btn--sm" disabled={liveCheck.invalidLines.length > 0}>
                    Save list
                  </button>
                </div>
              </div>
            </form>
          )}
        </section>

        {/* RIGHT COLUMN: Foundry Live Pattern Tester */}
        <LivePatternTester
          listName={editName || selected?.name}
          matchMode={editMode}
          values={draftValues}
        />
      </div>

      {creating && (
        <div className="rm-modal-backdrop" onClick={() => setCreating(false)}>
          <div className="rm-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 12px' }}>Create Value List</h3>
            <form onSubmit={createList} className="rm-grid">
              <div>
                <label className="rm-label">Name *</label>
                <input className="rm-input" required value={createForm.name}
                  onChange={(e) => setCreateForm({ ...createForm, name: e.target.value })}
                  placeholder="e.g. Watchlist entries" />
              </div>
              <div className="rm-grid rm-grid--2">
                {!embeddedTenantId && (
                  <div>
                    <label className="rm-label">Tenant (blank = global)</label>
                    <select className="rm-select" value={createForm.tenantId}
                      onChange={(e) => setCreateForm({ ...createForm, tenantId: e.target.value })}>
                      <option value="">Global (all tenants)</option>
                      {tenants.map((t) => <option key={t.key} value={t.key}>{t.name} ({t.key})</option>)}
                    </select>
                  </div>
                )}
                <div>
                  <label className="rm-label">Match Mode</label>
                  <select className="rm-select" value={createForm.matchMode}
                    onChange={(e) => setCreateForm({ ...createForm, matchMode: e.target.value })}>
                    <option value="EXACT">Exact (case-sensitive)</option>
                    <option value="EXACT_IGNORE_CASE">Exact (ignore case)</option>
                    <option value="WILDCARD">Wildcard (* ? # case-insensitive)</option>
                  </select>
                </div>
              </div>
              <div>
                <label className="rm-label">Entries (one per line; commas are preserved)</label>
                <textarea className="rm-textarea" rows={6} value={createForm.rawText}
                  onChange={(e) => setCreateForm({ ...createForm, rawText: e.target.value })}
                  placeholder="Example Corp., Ltd.&#10;PARTNER-###&#10;*PREFIX*" />
              </div>
              <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 8 }}>
                <button type="button" className="rm-btn" onClick={() => setCreating(false)}>Cancel</button>
                <button type="submit" className="rm-btn rm-btn--primary">Create List</button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );

  if (embeddedTenantId) return body;

  return (
    <div className="rm-shell">
      <header className="rm-topbar" style={{ paddingBottom: 10 }}>
        <div className="rm-topbar__row">
          <span className="rm-crumb">Rule Manager /</span>
          <h1 className="rm-topbar__title">Lists</h1>
          <span className="rm-topbar__meta">{lists.length} lists · {totalEntriesAll.toLocaleString()} entries</span>
          <div style={{ flex: '1 1 auto' }} />
          <input ref={fileInputRef} type="file" accept=".csv,.txt" style={{ display: 'none' }} onChange={importCsv} />
          {selected && (
            <>
              <button type="button" className="rm-btn" onClick={() => fileInputRef.current?.click()}>
                <Upload size={13} /> Import CSV
              </button>
              <button type="button" className="rm-btn" onClick={exportCsv}>
                <Download size={13} /> Export CSV
              </button>
            </>
          )}
          <button type="button" className="rm-btn rm-btn--primary" onClick={() => setCreating(true)}>
            <Plus size={13} /> New list
          </button>
        </div>
      </header>
      <div className="rm-main">{body}</div>
    </div>
  );
}
