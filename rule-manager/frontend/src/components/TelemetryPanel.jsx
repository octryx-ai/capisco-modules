import React from 'react';
import { BarChart3, Play, PowerOff } from 'lucide-react';
import { api } from '../api';

/**
 * Generic Rule Telemetry & Dead-Rule Analyzer.
 * Evaluates either the template's bound event dataset or caller-supplied JSON sample events
 * to highlight dead rules (0 hits), always-shadowed rules, and top active rules.
 */
export default function TelemetryPanel({ workspace, onReload, registeredEventCount = 0 }) {
  const [target, setTarget] = React.useState(workspace.draft ? 'draft' : 'active');
  const [sourceMode, setSourceMode] = React.useState('auto'); // auto | registered
  const [limit, setLimit] = React.useState(500);
  const [sampleJson, setSampleJson] = React.useState('');
  const [filter, setFilter] = React.useState('all'); // all | dead | shadowed | active
  const [data, setData] = React.useState(null);
  const [busy, setBusy] = React.useState(false);
  const [msg, setMsg] = React.useState(null);
  const [error, setError] = React.useState(null);

  const runTelemetry = async () => {
    setBusy(true);
    setError(null);
    setMsg(null);
    try {
      let sampleEvents = null;
      if (sampleJson.trim()) {
        const parsed = JSON.parse(sampleJson);
        if (!Array.isArray(parsed)) throw new Error('Sample events must be a JSON array of key/value objects.');
        sampleEvents = parsed;
      }
      const res = await api.post('/simulation/telemetry', {
        ruleSetId: workspace.id,
        draftId: target === 'draft' && workspace.draft ? workspace.draft.id : null,
        publicationId: target === 'active' ? workspace.activePublicationId : null,
        limit: Number(limit) || 500,
        sampleEvents,
        useRegisteredEvents: sourceMode === 'registered'
      });
      setData(res);
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  const deactivateDead = async () => {
    if (!data?.deadRuleUuids?.length) return;
    if (!window.confirm(`Deactivate ${data.deadRuleUuids.length} zero-hit rule(s) in the open draft?`)) return;
    setBusy(true);
    setError(null);
    try {
      const res = await api.post(`/rule-sets/${workspace.id}/draft/bulk`, {
        ruleUuids: data.deadRuleUuids,
        action: 'DEACTIVATE'
      });
      setMsg(`Deactivated ${res.affectedCount} dead rule(s) in draft.`);
      await onReload();
      await runTelemetry();
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  const rows = React.useMemo(() => {
    const all = data?.rules || [];
    if (filter === 'dead') return all.filter((r) => r.dead);
    if (filter === 'shadowed') return all.filter((r) => r.alwaysShadowed);
    if (filter === 'active') return all.filter((r) => r.firedCount > 0).sort((a, b) => b.firedCount - a.firedCount);
    return all;
  }, [data, filter]);

  return (
    <div className="rm-grid">
      <div className="rm-card">
        <div className="rm-header" style={{ marginBottom: 10 }}>
          <div>
            <h3 style={{ margin: 0, fontSize: 15, display: 'flex', alignItems: 'center', gap: 6 }}>
              <BarChart3 size={16} /> Rule Telemetry &amp; Dead Rules
            </h3>
            <p className="rm-subtitle">
              Measure per-rule hit rates and detect dead (0-hit) or always-shadowed rules against bound event records or pasted sample events.
            </p>
          </div>
          <div className="rm-actions">
            <select className="rm-select" style={{ width: 155 }} value={target} onChange={(e) => setTarget(e.target.value)}>
              {workspace.draft && <option value="draft">Open draft</option>}
              {workspace.activePublicationId && <option value="active">Active (v{workspace.activeVersion})</option>}
            </select>
            <select className="rm-select" style={{ width: 160 }} value={sourceMode} onChange={(e) => setSourceMode(e.target.value)}>
              <option value="auto">Auto (SQL / Registered)</option>
              <option value="registered">Registered ({registeredEventCount})</option>
            </select>
            <input className="rm-input" type="number" style={{ width: 85 }} min={1} max={5000}
              value={limit} onChange={(e) => setLimit(e.target.value)} />
            <button type="button" className="rm-btn rm-btn--primary" disabled={busy} onClick={runTelemetry}>
              <Play size={14} /> Run telemetry
            </button>
          </div>
        </div>

        {error && <div className="rm-alert rm-alert--error">{error}</div>}
        {msg && <div className="rm-alert rm-alert--ok">{msg}</div>}

        <details style={{ fontSize: 12 }}>
          <summary style={{ cursor: 'pointer', color: 'var(--rm-muted)' }}>
            Optional: supply custom JSON sample events (overrides bound event dataset)
          </summary>
          <textarea
            className="rm-textarea"
            style={{ marginTop: 6, minHeight: 80 }}
            value={sampleJson}
            onChange={(e) => setSampleJson(e.target.value)}
            placeholder='[{"VAR_A":"value1","VAR_B":"250"},{"VAR_A":"value2","VAR_B":"10"}]'
          />
        </details>
      </div>

      {data && (
        <div className="rm-card">
          <div className="rm-grid rm-grid--4" style={{ marginBottom: 14 }}>
            <div className="rm-kpi">
              <div className="rm-kpi-label">Events Evaluated</div>
              <div className="rm-kpi-value">{data.eventsEvaluated}</div>
            </div>
            <div className="rm-kpi">
              <div className="rm-kpi-label">Total Rules</div>
              <div className="rm-kpi-value">{data.totalRules}</div>
            </div>
            <div className="rm-kpi">
              <div className="rm-kpi-label">Dead Rules (0 hits)</div>
              <div className="rm-kpi-value" style={{ color: data.deadRulesCount > 0 ? 'var(--rm-warn)' : 'var(--rm-ok)' }}>
                {data.deadRulesCount}
              </div>
            </div>
            <div className="rm-kpi">
              <div className="rm-kpi-label">Always Shadowed</div>
              <div className="rm-kpi-value" style={{ color: data.alwaysShadowedCount > 0 ? 'var(--rm-danger)' : 'var(--rm-ok)' }}>
                {data.alwaysShadowedCount}
              </div>
            </div>
          </div>

          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10, flexWrap: 'wrap', gap: 8 }}>
            <div className="rm-seg" role="group">
              <button type="button" aria-pressed={filter === 'all'} onClick={() => setFilter('all')}>All ({data.totalRules})</button>
              <button type="button" aria-pressed={filter === 'dead'} onClick={() => setFilter('dead')}>Dead ({data.deadRulesCount})</button>
              <button type="button" aria-pressed={filter === 'shadowed'} onClick={() => setFilter('shadowed')}>Always shadowed ({data.alwaysShadowedCount})</button>
              <button type="button" aria-pressed={filter === 'active'} onClick={() => setFilter('active')}>Top hit rate</button>
            </div>
            {data.deadRuleUuids?.length > 0 && workspace.draft && (
              <button type="button" className="rm-btn rm-btn--sm" disabled={busy} onClick={deactivateDead}>
                <PowerOff size={13} /> Deactivate {data.deadRuleUuids.length} dead rule(s) in draft
              </button>
            )}
          </div>

          <table className="rm-table">
            <thead>
              <tr>
                <th>Pos</th>
                <th>Rule</th>
                <th>Decided</th>
                <th>Fired</th>
                <th>Shadowed</th>
                <th>Hit rate</th>
                <th>Status</th>
              </tr>
            </thead>
            <tbody>
              {rows.slice(0, 150).map((r) => (
                <tr key={r.position}>
                  <td className="rm-mono">{r.position}</td>
                  <td>
                    <strong>{r.name}</strong>
                    {r.group && <span className="rm-badge" style={{ marginLeft: 6 }}>{r.group}</span>}
                  </td>
                  <td className="rm-mono">{r.decidedCount}</td>
                  <td className="rm-mono">{r.firedCount}</td>
                  <td className="rm-mono">{r.shadowedCount}{r.firedCount > 0 ? ` (${r.shadowedPct}%)` : ''}</td>
                  <td className="rm-mono">{r.hitRatePct}%</td>
                  <td>
                    {!r.active && <span className="rm-badge">Inactive</span>}
                    {r.active && r.shadowOnly && <span className="rm-badge rm-badge--accent">Shadow ({r.firedCount} hits)</span>}
                    {r.dead && !r.shadowOnly && <span className="rm-badge rm-badge--warn">Dead (0 hits)</span>}
                    {r.alwaysShadowed && <span className="rm-badge rm-badge--danger">Always shadowed</span>}
                    {r.active && !r.shadowOnly && !r.dead && !r.alwaysShadowed && <span className="rm-badge rm-badge--ok">Active</span>}
                  </td>
                </tr>
              ))}
              {rows.length === 0 && (
                <tr><td colSpan={7} style={{ textAlign: 'center', color: 'var(--rm-muted)' }}>No rules match this telemetry filter.</td></tr>
              )}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
