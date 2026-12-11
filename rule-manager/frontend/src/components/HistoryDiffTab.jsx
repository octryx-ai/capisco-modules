import React from 'react';
import { GitCompare, ArrowRight, RotateCcw, AlertTriangle, CheckCircle2, XCircle } from 'lucide-react';
import { api } from '../api';
import { buildRuleSummary } from '../ruleSummary';

function statusBadgeClass(status) {
  if (status === 'ACTIVATED') return 'rm-badge rm-badge--ok';
  if (status === 'READY_FOR_REVIEW') return 'rm-badge rm-badge--warn';
  if (status === 'REJECTED') return 'rm-badge rm-badge--danger';
  return 'rm-badge';
}

function shortTime(ts) {
  if (!ts) return '';
  try {
    const d = new Date(ts);
    if (Number.isNaN(d.getTime())) return String(ts).slice(0, 16);
    return d.toLocaleDateString(undefined, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
  } catch {
    return String(ts).slice(0, 16);
  }
}

function shortHash(h) {
  if (!h) return '—';
  const s = String(h);
  return s.length > 10 ? `${s.slice(0, 4)}…${s.slice(-4)}` : s;
}

const PAGE_SIZE = 12;

export default function HistoryDiffTab({ workspace, onReload }) {
  const [publications, setPublications] = React.useState([]);
  const [page, setPage] = React.useState(0);
  const [selectedKey, setSelectedKey] = React.useState(null); // 'draft' or String(pub.id)
  const [fromId, setFromId] = React.useState('');
  const [toId, setToId] = React.useState('');
  const [diff, setDiff] = React.useState(null);
  const [tests, setTests] = React.useState(null);
  const [ackFailure, setAckFailure] = React.useState(false);
  const [reviewNote, setReviewNote] = React.useState('');
  const [busy, setBusy] = React.useState(false);
  const [notice, setNotice] = React.useState(null);
  const [error, setError] = React.useState(null);

  const varLabelMap = React.useMemo(() => {
    const m = {};
    for (const v of workspace.variables || []) {
      m[v.techName] = v.businessName || v.techName;
    }
    return m;
  }, [workspace.variables]);

  const loadDiffAndTests = React.useCallback(async (fId, tId, targetKey) => {
    setError(null);
    setAckFailure(false);
    try {
      const qs = new URLSearchParams();
      if (fId) qs.set('from', fId);
      if (tId === 'draft') qs.set('toDraft', 'true');
      else if (tId) qs.set('to', tId);

      const testUrl = targetKey === 'draft'
        ? `/rule-sets/${workspace.id}/test-cases/run?draft=true`
        : targetKey
          ? `/rule-sets/${workspace.id}/test-cases/run?publicationId=${targetKey}`
          : null;

      const [df, tr] = await Promise.all([
        (fId || tId) ? api.get(`/rule-sets/${workspace.id}/diff?${qs.toString()}`).catch(() => null) : Promise.resolve(null),
        testUrl ? api.post(testUrl).catch(() => null) : Promise.resolve(null)
      ]);
      setDiff(df);
      setTests(tr);
    } catch (e) {
      setError(e.message);
    }
  }, [workspace.id]);

  const selectVersion = React.useCallback((key, list) => {
    setSelectedKey(key);
    setReviewNote('');
    const pubs = list || publications;
    const active = pubs.find((p) => p.status === 'ACTIVATED');
    let nextFrom = '';
    if (key === 'draft') {
      nextFrom = active ? String(active.id) : (pubs[0] ? String(pubs[0].id) : '');
    } else {
      const idx = pubs.findIndex((p) => String(p.id) === String(key));
      if (active && String(active.id) !== String(key)) {
        nextFrom = String(active.id);
      } else if (idx >= 0 && pubs[idx + 1]) {
        nextFrom = String(pubs[idx + 1].id);
      }
    }
    setFromId(nextFrom);
    setToId(key);
    loadDiffAndTests(nextFrom, key, key);
  }, [publications, loadDiffAndTests]);

  const load = React.useCallback(async () => {
    try {
      const list = await api.get(`/rule-sets/${workspace.id}/publications?limit=2000`);
      const pubs = list || [];
      setPublications(pubs);
      // Prefer READY_FOR_REVIEW, else open draft if present, else latest publication
      const pending = pubs.find((p) => p.status === 'READY_FOR_REVIEW');
      if (pending) {
        selectVersion(String(pending.id), pubs);
      } else if (workspace.draft) {
        selectVersion('draft', pubs);
      } else if (pubs.length > 0) {
        selectVersion(String(pubs[0].id), pubs);
      }
    } catch (e) {
      setError(e.message);
    }
  }, [workspace.id, workspace.draft]);

  React.useEffect(() => { load(); }, [load]);

  const onCompareChange = (nextFrom, nextTo) => {
    setFromId(nextFrom);
    setToId(nextTo);
    loadDiffAndTests(nextFrom, nextTo, selectedKey);
  };

  const restoreAsDraft = async (pub, e) => {
    e?.stopPropagation();
    if (!window.confirm(`Restore v${pub.versionNumber} into a new editable draft? Any current unsaved draft will be replaced.`)) return;
    setError(null);
    setNotice(null);
    try {
      await api.post(`/rule-sets/${workspace.id}/publications/${pub.id}/restore`);
      setNotice(`Restored v${pub.versionNumber} as an editable draft.`);
      await onReload();
    } catch (err) {
      setError(err.message);
    }
  };

  const decide = async (action) => {
    const pub = publications.find((p) => String(p.id) === String(selectedKey));
    if (!pub) return;
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      await api.post(`/publications/${pub.id}/${action}`, { note: reviewNote });
      setNotice(action === 'activate' ? `Activated v${pub.versionNumber}.` : `Rejected v${pub.versionNumber}.`);
      setReviewNote('');
      await load();
      await onReload();
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  const selectedPub = publications.find((p) => String(p.id) === String(selectedKey)) || null;
  const isDraftSelected = selectedKey === 'draft';

  const totalPages = Math.max(1, Math.ceil(publications.length / PAGE_SIZE));
  const pagedPubs = publications.slice(page * PAGE_SIZE, (page + 1) * PAGE_SIZE);
  const changedItems = (diff?.items || []).filter((i) => i.status !== 'UNCHANGED');
  const failedTests = (tests?.results || []).filter((r) => !r.passed);

  return (
    <div>
      {error && <div className="rm-alert rm-alert--error">{error}</div>}
      {notice && <div className="rm-alert rm-alert--ok">{notice}</div>}

      <div className="rm-approval-grid">
        {/* LEFT RAIL: Versions list */}
        <section className="rm-panel" aria-label="Versions">
          <div className="rm-panel__head">
            <span className="rm-panel__title">Versions</span>
            <div style={{ flex: '1 1 auto' }} />
            <span style={{ fontSize: 12, color: 'var(--cs-muted)', fontVariantNumeric: 'tabular-nums' }}>
              {publications.length === 0
                ? '0'
                : `${page * PAGE_SIZE + 1}–${Math.min((page + 1) * PAGE_SIZE, publications.length)} of ${publications.length}`}
            </span>
          </div>

          {workspace.draft && (
            <div
              onClick={() => selectVersion('draft', publications)}
              style={{
                padding: '8px 12px',
                borderBottom: '1px solid var(--cs-border)',
                display: 'flex',
                flexDirection: 'column',
                gap: 2,
                cursor: 'pointer',
                background: isDraftSelected ? 'var(--cs-accent-soft)' : undefined,
                boxShadow: isDraftSelected ? 'inset 3px 0 0 var(--cs-accent)' : undefined
              }}
            >
              <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                <span className="rm-mono" style={{ fontSize: 12, fontWeight: 600 }}>Open draft</span>
                <span className="rm-badge rm-badge--warn">DRAFT</span>
                <div style={{ flex: '1 1 auto' }} />
                <span style={{ fontSize: 11, color: 'var(--cs-muted)' }}>
                  {(workspace.draft.rules || []).length} rules
                </span>
              </div>
              <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                Editable working copy
              </span>
            </div>
          )}

          {pagedPubs.length === 0 && !workspace.draft && (
            <div style={{ padding: 20, textAlign: 'center', color: 'var(--cs-muted)', fontSize: 12 }}>
              No publications yet. Publish your draft to create v1.
            </div>
          )}

          {pagedPubs.map((p) => {
            const isSel = String(selectedKey) === String(p.id);
            const canRestore = p.status === 'SUPERSEDED' || p.status === 'REJECTED';
            return (
              <div
                key={p.id}
                onClick={() => selectVersion(String(p.id), publications)}
                style={{
                  padding: '8px 12px',
                  borderBottom: '1px solid var(--cs-border)',
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 2,
                  cursor: 'pointer',
                  background: isSel ? 'var(--cs-accent-soft)' : undefined,
                  boxShadow: isSel ? 'inset 3px 0 0 var(--cs-accent)' : undefined
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                  <span className="rm-mono" style={{ fontSize: 12, fontWeight: 600 }}>v{p.versionNumber}</span>
                  <span className={statusBadgeClass(p.status)}>{p.status}</span>
                  <div style={{ flex: '1 1 auto' }} />
                  <span style={{ fontSize: 11, color: 'var(--cs-muted)' }}>{shortTime(p.publishedAt)}</span>
                </div>
                <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                  {p.changeNote || `${p.publishedBy || 'system'} · ${p.ruleCount} rules`}
                </span>
                {canRestore && (
                  <button
                    type="button"
                    className="rm-btn rm-btn--xs"
                    style={{ alignSelf: 'flex-start', marginTop: 3 }}
                    onClick={(e) => restoreAsDraft(p, e)}
                  >
                    <RotateCcw size={11} /> Restore as draft
                  </button>
                )}
              </div>
            );
          })}

          {totalPages > 1 && (
            <div style={{ padding: '8px 12px', display: 'flex', gap: 6, justifyContent: 'flex-end' }}>
              <button
                type="button"
                className="rm-btn rm-btn--xs"
                disabled={page === 0}
                onClick={() => setPage((p) => Math.max(0, p - 1))}
              >
                Previous
              </button>
              <button
                type="button"
                className="rm-btn rm-btn--xs"
                disabled={page >= totalPages - 1}
                onClick={() => setPage((p) => Math.min(totalPages - 1, p + 1))}
              >
                Next
              </button>
            </div>
          )}
        </section>

        {/* RIGHT PANEL: Inline Decision Package & Value-Level Diff */}
        <section className="rm-panel" aria-label="Decision package">
          <div className="rm-panel__head" style={{ padding: '12px 14px' }}>
            <h2 style={{ margin: 0, fontSize: 15, fontWeight: 600 }}>
              {isDraftSelected
                ? 'Open draft'
                : selectedPub
                  ? `v${selectedPub.versionNumber}`
                  : 'Select a version'}
            </h2>
            {isDraftSelected && <span className="rm-badge rm-badge--warn">DRAFT</span>}
            {selectedPub && <span className={statusBadgeClass(selectedPub.status)}>{selectedPub.status}</span>}
            {selectedPub && (
              <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                Submitted by {selectedPub.publishedBy || 'system'}
                {selectedPub.publishedAt ? ` · ${shortTime(selectedPub.publishedAt)}` : ''}
                {selectedPub.changeNote ? ` · “${selectedPub.changeNote}”` : ''}
                {selectedPub.reviewedBy ? ` · Reviewed by ${selectedPub.reviewedBy}` : ''}
              </span>
            )}
          </div>

          <div className="rm-panel__body" style={{ padding: 14, display: 'flex', flexDirection: 'column', gap: 14 }}>
            {/* Compare selector bar */}
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center' }}>
              <GitCompare size={14} style={{ color: 'var(--cs-muted)' }} />
              <span className="rm-lbl">Compare</span>
              <select
                className="rm-select rm-mono"
                style={{ width: 'auto', minWidth: 165, height: 28, fontSize: 12 }}
                value={fromId}
                onChange={(e) => onCompareChange(e.target.value, toId)}
              >
                <option value="">Empty baseline</option>
                {publications.map((p) => (
                  <option key={p.id} value={p.id}>v{p.versionNumber} {p.status.toLowerCase()}</option>
                ))}
              </select>
              <ArrowRight size={14} style={{ color: 'var(--cs-muted)' }} />
              <select
                className="rm-select rm-mono"
                style={{ width: 'auto', minWidth: 165, height: 28, fontSize: 12 }}
                value={toId}
                onChange={(e) => onCompareChange(fromId, e.target.value)}
              >
                {workspace.draft && <option value="draft">Open draft</option>}
                {publications.map((p) => (
                  <option key={p.id} value={p.id}>v{p.versionNumber} {p.status.toLowerCase()}</option>
                ))}
              </select>
              <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                any two versions or the open draft
              </span>
            </div>

            {/* 4-cell Foundry flat KPI strip */}
            <div className="rm-kpi-strip">
              <div className="rm-kpi-cell">
                <div className="rm-lbl">Rule changes</div>
                <div className="rm-kpi-cell__val">
                  {diff
                    ? `+${diff.addedCount} −${diff.removedCount} ~${diff.modifiedCount} ↕${diff.movedCount}`
                    : '—'}
                </div>
              </div>
              <div className="rm-kpi-cell">
                <div className="rm-lbl">Regression tests</div>
                <div
                  className="rm-kpi-cell__val"
                  style={{
                    color: tests
                      ? (tests.failed > 0 ? 'var(--cs-danger-ink)' : tests.total > 0 ? 'var(--cs-ok-ink)' : 'var(--cs-muted)')
                      : 'var(--cs-muted)'
                  }}
                >
                  {tests ? `${tests.passed} / ${tests.total}` : '—'}
                </div>
              </div>
              <div className="rm-kpi-cell">
                <div className="rm-lbl">Rules in version</div>
                <div className="rm-kpi-cell__val">
                  {isDraftSelected
                    ? (workspace.draft?.rules || []).length
                    : selectedPub?.ruleCount ?? '—'}
                </div>
              </div>
              <div className="rm-kpi-cell">
                <div className="rm-lbl">Content hash</div>
                <div className="rm-mono" style={{ fontSize: 14, fontWeight: 600, paddingTop: 3 }}>
                  {selectedPub ? shortHash(selectedPub.contentHash) : 'draft'}
                </div>
              </div>
            </div>

            {/* Value-level rule diff cards */}
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div className="rm-lbl">
                {changedItems.length} rule change{changedItems.length === 1 ? '' : 's'}
                {diff?.unchangedCount ? ` · ${diff.unchangedCount} unchanged` : ''}
              </div>

              {changedItems.length === 0 && (
                <div style={{ padding: '16px 12px', border: '1px solid var(--cs-border)', borderRadius: 4, color: 'var(--cs-muted)', fontSize: 12 }}>
                  No differences between the selected versions.
                </div>
              )}

              {changedItems.map((item) => {
                const posLabel = item.toPosition != null ? `#${item.toPosition}` : item.fromPosition != null ? `#${item.fromPosition}` : '';
                const badgeText = item.status === 'ADDED'
                  ? 'NEW'
                  : item.status === 'REMOVED'
                    ? 'REMOVED'
                    : item.fromPosition != null && item.toPosition != null && item.fromPosition !== item.toPosition
                      ? `MOVED ${item.fromPosition} → ${item.toPosition}`
                      : 'CHANGED';
                const badgeCls = item.status === 'ADDED'
                  ? 'rm-badge rm-badge--ok'
                  : item.status === 'REMOVED'
                    ? 'rm-badge rm-badge--danger'
                    : 'rm-badge rm-badge--warn';
                const condCount = item.conditionDiffs?.length || 0;

                return (
                  <div key={item.uuid} style={{ border: '1px solid var(--cs-border)', borderRadius: 4, overflow: 'hidden' }}>
                    <div
                      style={{
                        padding: '8px 10px',
                        borderBottom: (condCount > 0 || item.after || item.before) ? '1px solid var(--cs-border)' : 'none',
                        display: 'flex',
                        gap: 8,
                        alignItems: 'center',
                        background: 'var(--cs-raised)'
                      }}
                    >
                      {posLabel && <span className="rm-mono" style={{ fontSize: 12, color: 'var(--cs-muted)' }}>{posLabel}</span>}
                      <strong>{item.name}</strong>
                      <span className={badgeCls}>{badgeText}</span>
                      <div style={{ flex: '1 1 auto' }} />
                      {condCount > 0 && (
                        <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                          ~ {condCount} condition{condCount === 1 ? '' : 's'}
                        </span>
                      )}
                    </div>

                    {(condCount > 0 || item.after || item.before) && (
                      <div style={{ padding: 10, display: 'flex', flexDirection: 'column', gap: 8 }}>
                        {item.conditionDiffs?.map((cd, idx) => (
                          <div key={idx} style={{ display: 'flex', flexWrap: 'wrap', gap: 6, alignItems: 'center' }}>
                            <span style={{ minWidth: 170, fontSize: 12, fontWeight: 500 }}>
                              {varLabelMap[cd.variable] || cd.variable}{' '}
                              <span style={{ color: 'var(--cs-muted)' }}>{cd.operator}</span>
                            </span>
                            {cd.removedValues?.map((v, i) => (
                              <span key={`r${i}`} className="rm-chip rm-chip--removed">{v}</span>
                            ))}
                            {cd.addedValues?.map((v, i) => (
                              <span key={`a${i}`} className="rm-chip rm-chip--added">+ {v}</span>
                            ))}
                            {cd.unchangedCount > 0 && (
                              <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                                {cd.unchangedCount} unchanged
                              </span>
                            )}
                          </div>
                        ))}
                        {(item.after || item.before) && (
                          <div style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                            {buildRuleSummary(item.after || item.before, workspace.variables, workspace.decisionVariable, workspace.lists)}
                          </div>
                        )}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>

            {/* Regression failure callout (Foundry Approval style) */}
            {tests && tests.failed > 0 && (
              <div
                style={{
                  display: 'flex',
                  gap: 10,
                  alignItems: 'flex-start',
                  padding: 10,
                  border: '1px solid var(--cs-danger)',
                  borderRadius: 4,
                  background: 'var(--cs-danger-soft)'
                }}
              >
                <AlertTriangle size={16} style={{ color: 'var(--cs-danger-ink)', flexShrink: 0, marginTop: 2 }} />
                <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
                  <strong style={{ color: 'var(--cs-danger-ink)' }}>
                    Regression: {tests.passed} of {tests.total} cases pass
                  </strong>
                  {failedTests.slice(0, 3).map((ft) => (
                    <span key={ft.testCaseId || ft.name} style={{ fontSize: 12 }}>
                      {ft.name}: expected <span className="rm-mono">{ft.expectedDecision}</span>, got{' '}
                      <span className="rm-mono">{ft.actualDecision || 'none'}</span>
                      {ft.winningRuleName ? ` (${ft.winningRuleName})` : ''}.
                    </span>
                  ))}
                  {selectedPub?.status === 'READY_FOR_REVIEW' && (
                    <label style={{ display: 'flex', gap: 6, alignItems: 'center', fontSize: 12, marginTop: 2 }}>
                      <input type="checkbox" checked={ackFailure} onChange={(e) => setAckFailure(e.target.checked)} />
                      I have read the failed case(s) and accept the change in outcome
                    </label>
                  )}
                </div>
              </div>
            )}

            {/* Inline Four-Eyes approval bar when READY_FOR_REVIEW */}
            {selectedPub?.status === 'READY_FOR_REVIEW' && (
              <div
                style={{
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 10,
                  borderTop: '1px solid var(--cs-border)',
                  paddingTop: 12
                }}
              >
                <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center' }}>
                  <input
                    className="rm-input"
                    style={{ flex: '1 1 260px', height: 30 }}
                    value={reviewNote}
                    onChange={(e) => setReviewNote(e.target.value)}
                    placeholder="Optional reviewer note for audit trail…"
                  />
                </div>
                <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center' }}>
                  <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                    Four eyes: the submitter cannot approve. Activation takes effect immediately on runtimes.
                  </span>
                  <div style={{ flex: '1 1 auto' }} />
                  <button
                    type="button"
                    className="rm-btn rm-btn--danger"
                    disabled={busy}
                    onClick={() => decide('reject')}
                  >
                    <XCircle size={13} /> Reject
                  </button>
                  <button
                    type="button"
                    className="rm-btn rm-btn--primary"
                    disabled={busy || (tests?.failed > 0 && !ackFailure)}
                    onClick={() => decide('activate')}
                  >
                    <CheckCircle2 size={13} /> Approve and activate
                  </button>
                </div>
              </div>
            )}
          </div>
        </section>
      </div>
    </div>
  );
}
