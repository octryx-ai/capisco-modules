import React from 'react';
import { ArrowRight, Search, RefreshCw, ShieldCheck } from 'lucide-react';
import { api } from '../api';

function statusBadgeClass(status) {
  if (status === 'ACTIVATED') return 'rm-badge rm-badge--ok';
  if (status === 'READY_FOR_REVIEW') return 'rm-badge rm-badge--warn';
  if (status === 'REJECTED') return 'rm-badge rm-badge--danger';
  return 'rm-badge';
}

function shortTime(ts) {
  if (!ts) return '—';
  try {
    const d = new Date(ts);
    if (Number.isNaN(d.getTime())) return String(ts).slice(0, 16);
    return d.toLocaleDateString(undefined, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
  } catch {
    return String(ts).slice(0, 16);
  }
}

const STATUS_TABS = [
  ['', 'All'],
  ['READY_FOR_REVIEW', 'Pending review'],
  ['ACTIVATED', 'Activated'],
  ['SUPERSEDED', 'Superseded'],
  ['REJECTED', 'Rejected']
];

export default function PublicationsPage({ navigate }) {
  const [pubs, setPubs] = React.useState([]);
  const [statusFilter, setStatusFilter] = React.useState('');
  const [search, setSearch] = React.useState('');
  const [loading, setLoading] = React.useState(true);
  const [error, setError] = React.useState(null);

  const load = React.useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const list = await api.get('/publications');
      setPubs(list || []);
    } catch (e) {
      setError(e.message);
    } finally {
      setLoading(false);
    }
  }, []);

  React.useEffect(() => { load(); }, [load]);

  const counts = React.useMemo(() => {
    const c = { ALL: pubs.length, READY_FOR_REVIEW: 0, ACTIVATED: 0, SUPERSEDED: 0, REJECTED: 0 };
    for (const p of pubs) {
      if (c[p.status] != null) c[p.status] += 1;
    }
    return c;
  }, [pubs]);

  const filtered = React.useMemo(() => {
    const q = search.trim().toLowerCase();
    return pubs.filter((p) => {
      if (statusFilter && p.status !== statusFilter) return false;
      if (!q) return true;
      return [p.ruleSetName, p.tenantName, p.publishedBy, p.reviewedBy, p.changeNote, `v${p.versionNumber}`]
        .some((v) => String(v || '').toLowerCase().includes(q));
    });
  }, [pubs, statusFilter, search]);

  return (
    <div className="rm-shell">
      <header className="rm-topbar" style={{ paddingBottom: 10 }}>
        <div className="rm-topbar__row">
          <span className="rm-crumb">Rule Manager /</span>
          <h1 className="rm-topbar__title">Publications &amp; approvals</h1>
          <span className="rm-topbar__meta">
            {pubs.length} version{pubs.length === 1 ? '' : 's'} across visible rule sets
          </span>
          <div style={{ flex: '1 1 auto' }} />
          <button type="button" className="rm-btn" onClick={load} disabled={loading}>
            <RefreshCw size={13} /> Refresh
          </button>
        </div>
      </header>

      <div className="rm-main" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
        {error && <div className="rm-alert rm-alert--error">{error}</div>}

        <div className="rm-kpi-strip">
          <div className="rm-kpi-cell">
            <div className="rm-lbl">Total versions</div>
            <div className="rm-kpi-cell__val">{counts.ALL}</div>
          </div>
          <div className="rm-kpi-cell">
            <div className="rm-lbl">Pending 4-eyes review</div>
            <div className="rm-kpi-cell__val" style={{ color: counts.READY_FOR_REVIEW > 0 ? 'var(--cs-warn-ink)' : 'var(--cs-ok-ink)' }}>
              {counts.READY_FOR_REVIEW}
            </div>
          </div>
          <div className="rm-kpi-cell">
            <div className="rm-lbl">Active releases</div>
            <div className="rm-kpi-cell__val" style={{ color: 'var(--cs-ok-ink)' }}>{counts.ACTIVATED}</div>
          </div>
          <div className="rm-kpi-cell">
            <div className="rm-lbl">Superseded / rejected</div>
            <div className="rm-kpi-cell__val" style={{ color: 'var(--cs-muted)' }}>
              {counts.SUPERSEDED} / {counts.REJECTED}
            </div>
          </div>
        </div>

        <section className="rm-panel">
          <div className="rm-panel__head" style={{ padding: '10px 12px', gap: 8 }}>
            <div className="rm-seg" role="group" aria-label="Filter by status">
              {STATUS_TABS.map(([k, lbl]) => {
                const n = k === '' ? counts.ALL : counts[k];
                return (
                  <button
                    key={k || 'all'}
                    type="button"
                    aria-pressed={String(statusFilter === k)}
                    onClick={() => setStatusFilter(k)}
                  >
                    {lbl} <span style={{ fontVariantNumeric: 'tabular-nums', opacity: 0.72, marginLeft: 3 }}>{n}</span>
                  </button>
                );
              })}
            </div>
            <div style={{ position: 'relative', flex: '1 1 200px', maxWidth: 320 }}>
              <Search size={13} style={{ position: 'absolute', left: 8, top: 8, color: 'var(--cs-muted)' }} />
              <input
                type="search"
                className="rm-input"
                style={{ paddingLeft: 26 }}
                placeholder="Search rule set, tenant, author, note…"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
              />
            </div>
          </div>

          <div style={{ overflowX: 'auto' }}>
            <table className="rm-table">
              <thead>
                <tr>
                  <th>Rule set</th>
                  <th>Tenant</th>
                  <th>Version</th>
                  <th>Status</th>
                  <th className="num">Rules</th>
                  <th>Published by</th>
                  <th>Reviewed by</th>
                  <th>When</th>
                  <th />
                </tr>
              </thead>
              <tbody>
                {loading && (
                  <tr><td colSpan={9} style={{ textAlign: 'center', padding: 24, color: 'var(--cs-muted)' }}>Loading publications…</td></tr>
                )}
                {!loading && filtered.length === 0 && (
                  <tr><td colSpan={9} style={{ textAlign: 'center', padding: 24, color: 'var(--cs-muted)' }}>No publications match the current filter.</td></tr>
                )}
                {!loading && filtered.map((p) => {
                  const pending = p.status === 'READY_FOR_REVIEW';
                  return (
                    <tr
                      key={p.id}
                      style={{ cursor: 'pointer' }}
                      onClick={() => navigate(`/rule-manager/rule-sets/${p.ruleSetId}?tab=history`)}
                    >
                      <td>
                        <div style={{ fontWeight: 600 }}>{p.ruleSetName}</div>
                        {p.changeNote && (
                          <div style={{ fontSize: 11.5, color: 'var(--cs-muted)' }}>“{p.changeNote}”</div>
                        )}
                      </td>
                      <td><span className="rm-badge">{p.tenantName}</span></td>
                      <td className="rm-mono" style={{ fontWeight: 600 }}>v{p.versionNumber}</td>
                      <td>
                        <span className={statusBadgeClass(p.status)}>{p.status}</span>
                      </td>
                      <td className="num rm-mono">{p.ruleCount}</td>
                      <td>{p.publishedBy || '—'}</td>
                      <td>{p.reviewedBy || '—'}</td>
                      <td style={{ fontSize: 12, color: 'var(--cs-muted)', whiteSpace: 'nowrap' }}>{shortTime(p.publishedAt)}</td>
                      <td style={{ textAlign: 'right', whiteSpace: 'nowrap' }}>
                        <button
                          type="button"
                          className={`rm-btn rm-btn--xs ${pending ? 'rm-btn--primary' : ''}`}
                          onClick={(e) => {
                            e.stopPropagation();
                            navigate(`/rule-manager/rule-sets/${p.ruleSetId}?tab=history`);
                          }}
                        >
                          {pending ? (<><ShieldCheck size={11} /> Review</>) : (<>History <ArrowRight size={11} /></>)}
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </section>
      </div>
    </div>
  );
}
