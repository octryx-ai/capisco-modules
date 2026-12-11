import React from 'react';
import { Play, BookmarkPlus, GitCompare, Plus, Trash2, BarChart3, Database, Code2 } from 'lucide-react';
import { api } from '../api';
import TelemetryPanel from './TelemetryPanel';

/**
 * Foundry Screen 2: Unified 2-column Test & Simulate workbench.
 * Left rail: single-record debugger inputs & Run button.
 * Right main: Final Outcome KPI bar, Rule Trace table, and bottom split with Traffic Replay / Telemetry + Regression Cases.
 */
export default function TestSimulateWorkbench({ workspace, onReload }) {
  const inputVars = React.useMemo(() => (workspace.variables || []).filter((v) => v.ioType === 'INPUT'), [workspace.variables]);
  const outputVars = React.useMemo(() => (workspace.variables || []).filter((v) => v.ioType === 'OUTPUT'), [workspace.variables]);

  const [target, setTarget] = React.useState(workspace.draft ? 'draft' : 'active');
  const [compareActive, setCompareActive] = React.useState(Boolean(workspace.draft && workspace.activePublicationId));
  const [recordId, setRecordId] = React.useState('');
  const [fields, setFields] = React.useState(() =>
    inputVars.slice(0, 4).map((v) => ({ key: v.techName, value: '' }))
  );
  const [result, setResult] = React.useState(null);
  const [baselineResult, setBaselineResult] = React.useState(null);
  const [traceFilter, setTraceFilter] = React.useState('near'); // matched | near | all
  const [bottomMode, setBottomMode] = React.useState('replay'); // replay | telemetry
  const [busy, setBusy] = React.useState(false);
  const [pinMsg, setPinMsg] = React.useState(null);
  const [error, setError] = React.useState(null);

  // Replay state
  const [replayLimit, setReplayLimit] = React.useState(500);
  const [replaySource, setReplaySource] = React.useState('auto'); // auto | registered
  const [replayRes, setReplayRes] = React.useState(null);
  const [replayBusy, setReplayBusy] = React.useState(false);
  const [replayErr, setReplayErr] = React.useState(null);

  // Registered Sample Events state (pushable via API or saved from UI)
  const [sampleEvents, setSampleEvents] = React.useState([]);
  const [selectedEventId, setSelectedEventId] = React.useState('');
  const [eventModalOpen, setEventModalOpen] = React.useState(false);
  const [eventForm, setEventForm] = React.useState({ externalId: '', label: '', description: '', tags: '', payloadJson: '' });

  // Regression cases state
  const [cases, setCases] = React.useState([]);
  const [caseRun, setCaseRun] = React.useState(null);
  const [caseBusy, setCaseBusy] = React.useState(false);
  const [addingCase, setAddingCase] = React.useState(false);
  const [newCase, setNewCase] = React.useState({
    name: '',
    expectedVariable: workspace.decisionVariable?.techName || outputVars[0]?.techName || '',
    expectedValue: workspace.decisionVariable?.options?.[0]?.techValue || ''
  });

  const loadCases = React.useCallback(async () => {
    try {
      const list = await api.get(`/rule-sets/${workspace.id}/test-cases`);
      setCases(list || []);
    } catch { /* ignore */ }
  }, [workspace.id]);

  const loadSampleEvents = React.useCallback(async () => {
    try {
      const list = await api.get(`/rule-sets/${workspace.id}/sample-events`);
      setSampleEvents(list || []);
    } catch { /* ignore */ }
  }, [workspace.id]);

  React.useEffect(() => { loadCases(); loadSampleEvents(); }, [loadCases, loadSampleEvents]);

  const executeExplain = React.useCallback(async (overrideValues) => {
    setBusy(true);
    setError(null);
    setPinMsg(null);
    try {
      const values = overrideValues || {};
      if (!overrideValues) {
        fields.forEach((f) => { if (f.key && f.value !== '') values[f.key] = f.value; });
      }
      const primaryPayload = {
        ruleSetId: workspace.id,
        draftId: target === 'draft' && workspace.draft ? workspace.draft.id : null,
        publicationId: target === 'active' ? workspace.activePublicationId : null,
        recordId: recordId.trim() || null,
        values
      };
      const calls = [api.post('/simulation/explain', primaryPayload)];
      const doCompare = compareActive && target === 'draft' && workspace.draft && workspace.activePublicationId;
      if (doCompare) {
        calls.push(api.post('/simulation/explain', {
          ruleSetId: workspace.id,
          publicationId: workspace.activePublicationId,
          recordId: recordId.trim() || null,
          values
        }));
      }
      const [primary, base] = await Promise.all(calls);
      setResult(primary);
      setBaselineResult(base || null);
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  }, [fields, workspace.id, workspace.draft, workspace.activePublicationId, target, compareActive, recordId]);

  const pinAsTestCase = async () => {
    if (!result) return;
    const outEntries = Object.entries(result.outputs || {});
    if (!outEntries.length) { setError('Run inputs that match a rule before pinning.'); return; }
    const [expectedVariable, expectedValue] = outEntries[0];
    const name = result.decidedBy
      ? `Pinned: ${result.decidedBy.name} -> ${expectedValue}`
      : `Pinned -> ${expectedValue}`;
    try {
      await api.post(`/rule-sets/${workspace.id}/test-cases`, {
        name: name.slice(0, 190),
        description: `Pinned from debugger (${result.side})`,
        inputs: result.inputs || {},
        expectedVariable,
        expectedValue
      });
      setPinMsg(`Pinned "${name}" to regression cases.`);
      await loadCases();
    } catch (e) { setError(e.message); }
  };

  const selectSampleEvent = (ev) => {
    if (!ev) return;
    setSelectedEventId(ev.uuid);
    setRecordId(ev.externalId || ev.uuid);
    const payload = ev.payload || {};
    const rows = Object.entries(payload).map(([key, value]) => ({ key, value: String(value ?? '') }));
    setFields(rows.length ? rows : inputVars.slice(0, 4).map((v) => ({ key: v.techName, value: '' })));
    executeExplain(payload);
  };

  const openSaveEventModal = () => {
    const cur = {};
    fields.forEach((f) => { if (f.key && f.value !== '') cur[f.key] = f.value; });
    setEventForm({
      externalId: recordId.trim(),
      label: recordId.trim() ? `Event ${recordId.trim()}` : '',
      description: '',
      tags: '',
      payloadJson: Object.keys(cur).length ? JSON.stringify(cur, null, 2) : '{\n  \n}'
    });
    setEventModalOpen(true);
  };

  const registerSampleEvent = async (e) => {
    e.preventDefault();
    setError(null);
    try {
      const payload = JSON.parse(eventForm.payloadJson || '{}');
      if (!payload || typeof payload !== 'object' || Array.isArray(payload) || Object.keys(payload).length === 0) {
        throw new Error('Payload must be a JSON object with at least one field/value pair.');
      }
      const tags = (eventForm.tags || '').split(',').map((t) => t.trim()).filter(Boolean);
      const saved = await api.post(`/rule-sets/${workspace.id}/sample-events`, {
        externalId: eventForm.externalId.trim() || null,
        label: eventForm.label.trim() || eventForm.externalId.trim() || 'Sample event',
        description: eventForm.description.trim() || null,
        tags,
        payload
      });
      await loadSampleEvents();
      setPinMsg(`Registered sample event "${saved.label}" (${saved.upserted || 'SAVED'}).`);
      setEventForm({ externalId: '', label: '', description: '', tags: '', payloadJson: '{\n  \n}' });
    } catch (err) {
      setError(err.message);
    }
  };

  const runReplay = async () => {
    setReplayBusy(true);
    setReplayErr(null);
    try {
      const out = await api.post('/simulation/replay', {
        ruleSetId: workspace.id,
        candidateDraftId: workspace.draft?.id || null,
        candidatePublicationId: workspace.draft ? null : workspace.activePublicationId,
        baselinePublicationId: workspace.draft && workspace.activePublicationId ? workspace.activePublicationId : null,
        limit: Number(replayLimit) || 500,
        useRegisteredEvents: replaySource === 'registered'
      });
      setReplayRes(out);
    } catch (e) {
      setReplayErr(e.message);
    } finally {
      setReplayBusy(false);
    }
  };

  const runAllCases = async () => {
    setCaseBusy(true);
    try {
      const q = target === 'draft' && workspace.draft
        ? `?draftId=${workspace.draft.id}`
        : workspace.activePublicationId ? `?publicationId=${workspace.activePublicationId}` : '';
      const out = await api.post(`/rule-sets/${workspace.id}/test-cases/run${q}`);
      setCaseRun(out);
    } catch (e) {
      setError(e.message);
    } finally {
      setCaseBusy(false);
    }
  };

  const createQuickCase = async (e) => {
    e.preventDefault();
    const inputs = {};
    fields.forEach((f) => { if (f.key && f.value !== '') inputs[f.key] = f.value; });
    try {
      await api.post(`/rule-sets/${workspace.id}/test-cases`, {
        name: newCase.name,
        inputs,
        expectedVariable: newCase.expectedVariable,
        expectedValue: newCase.expectedValue
      });
      setAddingCase(false);
      setNewCase((p) => ({ ...p, name: '' }));
      await loadCases();
    } catch (err) { setError(err.message); }
  };

  const isNearMiss = (r) => !r.fired && !r.skipped && r.conditionCount >= 2 && r.failedCondition === r.conditionCount - 1;
  const nearMissCount = React.useMemo(() => (result?.rules || []).filter(isNearMiss).length, [result]);
  const visibleRules = React.useMemo(() => {
    if (!result?.rules) return [];
    if (traceFilter === 'all') return result.rules.slice(0, 150);
    if (traceFilter === 'near') {
      return result.rules.filter((r) => r.fired || r.actionsApplied || r.shadowed || isNearMiss(r) || (r.listMatches?.length > 0)).slice(0, 80);
    }
    return result.rules.filter((r) => r.fired || r.actionsApplied || r.shadowed || (r.listMatches?.length > 0)).slice(0, 80);
  }, [result, traceFilter]);

  return (
    <div className="rm-sim-grid">
      {/* Left Rail: Debug one record (Foundry Simulate.dc.html) */}
      <form
        onSubmit={(e) => { e.preventDefault(); executeExplain(); }}
        className="rm-panel rm-panel--flush"
      >
        <div className="rm-panel-head" style={{ fontWeight: 600, justifyContent: 'space-between' }}>
          <span>Debug one record</span>
          <button type="button" className="rm-btn rm-btn--xs" onClick={openSaveEventModal}
            title="Manage registered sample events or view external API endpoint">
            <Code2 size={11} /> Events ({sampleEvents.length})
          </button>
        </div>
        <div className="rm-panel-body" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          <div>
            <label className="rm-label">Registered sample event</label>
            <select
              className="rm-select"
              style={{ height: 28, fontSize: 12 }}
              value={selectedEventId}
              onChange={(e) => {
                const id = e.target.value;
                setSelectedEventId(id);
                const found = sampleEvents.find((ev) => ev.uuid === id);
                if (found) selectSampleEvent(found);
              }}
            >
              <option value="">
                {sampleEvents.length ? `Pick from ${sampleEvents.length} registered event(s)…` : 'No registered events yet (register via API or save)'}
              </option>
              {sampleEvents.map((ev) => (
                <option key={ev.uuid} value={ev.uuid}>
                  {ev.externalId ? `[${ev.externalId}] ` : ''}{ev.label} ({Object.keys(ev.payload || {}).length} fields)
                </option>
              ))}
            </select>
          </div>

          <div>
            <label className="rm-label">Record ID (optional)</label>
            <input className="rm-input rm-mono" value={recordId} onChange={(e) => setRecordId(e.target.value)}
              placeholder="Registered external ID or DB record ID" />
          </div>

          <div>
            <label className="rm-label">Run against</label>
            <div className="rm-seg" style={{ width: '100%' }}>
              {workspace.activePublicationId && (
                <button type="button" style={{ flex: 1, justifyContent: 'center' }}
                  aria-pressed={target === 'active'} onClick={() => setTarget('active')}>
                  Active v{workspace.activeVersion}
                </button>
              )}
              {workspace.draft && (
                <button type="button" style={{ flex: 1, justifyContent: 'center' }}
                  aria-pressed={target === 'draft'} onClick={() => setTarget('draft')}>
                  Draft
                </button>
              )}
            </div>
            {workspace.draft && workspace.activePublicationId && target === 'draft' && (
              <label style={{ display: 'flex', alignItems: 'center', gap: 5, fontSize: 11.5, marginTop: 6, color: 'var(--rm-muted)' }}>
                <input type="checkbox" checked={compareActive} onChange={(e) => setCompareActive(e.target.checked)} />
                <GitCompare size={12} /> Compare vs Active v{workspace.activeVersion}
              </label>
            )}
          </div>

          <div>
            <div className="rm-label">What if (overrides)</div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
              {fields.map((row, idx) => (
                <div key={idx} style={{ display: 'flex', flexDirection: 'column', gap: 3 }}>
                  <div style={{ display: 'flex', gap: 4 }}>
                    <select className="rm-select" style={{ height: 26, fontSize: 12 }} value={row.key}
                      onChange={(e) => {
                        const next = [...fields];
                        next[idx] = { ...row, key: e.target.value };
                        setFields(next);
                      }}>
                      <option value="">Select field...</option>
                      {row.key && !inputVars.some((v) => v.techName.toUpperCase() === row.key.toUpperCase()) && (
                        <option value={row.key}>{row.key} (payload)</option>
                      )}
                      {inputVars.map((v) => <option key={v.techName} value={v.techName}>{v.name}</option>)}
                    </select>
                    <button type="button" className="rm-btn rm-btn--sm" style={{ padding: '0 6px' }}
                      onClick={() => setFields(fields.filter((_, i) => i !== idx))}>×</button>
                  </div>
                  <input className="rm-input rm-mono" style={{ height: 28 }} value={row.value}
                    onChange={(e) => {
                      const next = [...fields];
                      next[idx] = { ...row, value: e.target.value };
                      setFields(next);
                    }}
                    placeholder="Value..." />
                </div>
              ))}
              <button type="button" className="rm-btn rm-btn--sm" style={{ borderStyle: 'dashed', color: 'var(--rm-accent)', width: '100%' }}
                onClick={() => setFields([...fields, { key: inputVars[0]?.techName || '', value: '' }])}>
                + Override a field ({inputVars.length} available)
              </button>
            </div>
          </div>

          <div style={{ display: 'flex', gap: 6 }}>
            <button type="submit" className="rm-btn rm-btn--primary" style={{ flex: 1, height: 32 }} disabled={busy}>
              <Play size={13} /> {busy ? 'Running...' : 'Run'}
            </button>
            <button type="button" className="rm-btn" style={{ height: 32 }} onClick={openSaveEventModal}
              title="Save current inputs as a reusable sample event">
              <Database size={13} /> Save event
            </button>
          </div>
        </div>
      </form>

      {/* Right Main Area */}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 12, minWidth: 0 }}>
        {error && <div className="rm-alert rm-alert--error" style={{ marginBottom: 0 }}>{error}</div>}
        {pinMsg && <div className="rm-alert rm-alert--ok" style={{ marginBottom: 0 }}>{pinMsg}</div>}

        {/* Top Outcome Strip (Foundry) */}
        <div className="rm-panel" style={{ display: 'flex', flexWrap: 'wrap', gap: 18, alignItems: 'center', padding: '10px 14px' }}>
          <div>
            <div className="rm-kpi-label">Final outcome</div>
            <div style={{ fontSize: 15, fontWeight: 700, marginTop: 2, color: 'var(--rm-accent)' }}>
              {result
                ? (Object.keys(result.outputs || {}).length
                    ? Object.entries(result.outputs).map(([k, v]) => `${v}`).join(' · ')
                    : 'No match')
                : '—'}
            </div>
          </div>
          <div>
            <div className="rm-kpi-label">Deciding rule</div>
            <div style={{ fontSize: 13, fontWeight: 600, marginTop: 2 }}>
              {result?.decidedBy ? `#${result.decidedBy.ruleNumber || result.decidedBy.position} ${result.decidedBy.name}` : '—'}
            </div>
          </div>
          <div>
            <div className="rm-kpi-label">Rules fired / shadowed</div>
            <div className="rm-mono" style={{ fontSize: 13, fontWeight: 600, marginTop: 2 }}>
              {result ? `${result.firedCount} / ${result.shadowedCount}` : '—'}
            </div>
          </div>
          {baselineResult && (
            <div className="rm-badge rm-badge--warn" style={{ fontSize: 11 }}>
              Active: {Object.values(baselineResult.outputs || {}).join(', ') || 'none'}
            </div>
          )}
          <div style={{ marginLeft: 'auto', display: 'flex', gap: 8, alignItems: 'center' }}>
            {result && <span style={{ fontSize: 11.5, color: 'var(--rm-muted)' }}>{result.totalRules} rules · {result.side}</span>}
            {result && Object.keys(result.outputs || {}).length > 0 && (
              <button type="button" className="rm-btn rm-btn--sm" onClick={pinAsTestCase}>
                <BookmarkPlus size={12} /> Pin as test case
              </button>
            )}
          </div>
        </div>

        {/* Rule Trace Table (Foundry) */}
        <div className="rm-panel rm-panel--flush">
          <div className="rm-panel-head" style={{ justifyContent: 'space-between' }}>
            <strong style={{ fontSize: 13 }}>Rule trace</strong>
            {result && (
              <div className="rm-seg" role="group">
                <button type="button" aria-pressed={traceFilter === 'matched'} onClick={() => setTraceFilter('matched')}>
                  Matched ({result.firedCount})
                </button>
                <button type="button" aria-pressed={traceFilter === 'near'} onClick={() => setTraceFilter('near')}>
                  + Near-miss ({nearMissCount})
                </button>
                <button type="button" aria-pressed={traceFilter === 'all'} onClick={() => setTraceFilter('all')}>
                  All ({result.totalRules})
                </button>
              </div>
            )}
          </div>
          <div style={{ overflowX: 'auto', maxHeight: 280, overflowY: 'auto' }}>
            <table className="rm-table">
              <thead>
                <tr>
                  <th style={{ width: 64 }}>Rule</th>
                  <th>Name</th>
                  <th style={{ width: 120 }}>Result</th>
                  <th>Why</th>
                </tr>
              </thead>
              <tbody>
                {!result && (
                  <tr><td colSpan={4} style={{ textAlign: 'center', color: 'var(--rm-muted)', padding: 18 }}>
                    Enter sample inputs on the left and click <strong>Run</strong> to trace rule evaluation.
                  </td></tr>
                )}
                {result && visibleRules.length === 0 && (
                  <tr><td colSpan={4} style={{ textAlign: 'center', color: 'var(--rm-muted)', padding: 14 }}>
                    No rules matched. Switch to <strong>+ Near-miss</strong> or <strong>All</strong>.
                  </td></tr>
                )}
                {visibleRules.map((r) => (
                  <tr key={r.ordinal}>
                    <td className="rm-mono" style={{ color: 'var(--rm-muted)' }}>#{r.ruleNumber ?? r.position}</td>
                    <td style={{ fontWeight: r.actionsApplied ? 600 : 500 }}>{r.name}</td>
                    <td>
                      {r.actionsApplied && <span className="rm-badge rm-badge--ok">Decides</span>}
                      {r.shadowOnly && r.fired && <span className="rm-badge rm-badge--accent">Shadow hit</span>}
                      {r.shadowed && <span className="rm-badge rm-badge--accent">Shadowed</span>}
                      {r.skipped && <span className="rm-badge">Inactive</span>}
                      {isNearMiss(r) && <span className="rm-badge rm-badge--warn">Near miss</span>}
                      {!r.fired && !r.skipped && !isNearMiss(r) && <span className="rm-badge">No match</span>}
                    </td>
                    <td style={{ fontSize: 12, color: 'var(--rm-muted)' }}>
                      <span>{r.reason}</span>
                      {r.failedConditionDetail && (
                        <span className="rm-mono" style={{ marginLeft: 6 }}>
                          ({r.failedConditionDetail.variable} {r.failedConditionDetail.operator}, actual: {r.failedConditionDetail.actualValue ?? 'null'})
                        </span>
                      )}
                      {r.listMatches?.map((lm, i) => (
                        <span key={i} className="rm-mono" style={{ marginLeft: 6, color: lm.matched ? 'var(--rm-ok)' : 'var(--rm-muted)' }}>
                          [list #{lm.listId}: {lm.matched ? `matched "${lm.matchedEntry}"` : 'no match'}]
                        </span>
                      ))}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>

        {/* Bottom 2-Column Split: Traffic Replay / Telemetry (left) + Regression Cases (right) */}
        <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1.45fr) minmax(0, 1fr)', gap: 12, alignItems: 'start' }}>
          <div className="rm-panel rm-panel--flush">
            <div className="rm-panel-head" style={{ justifyContent: 'space-between' }}>
              <div className="rm-seg" role="group">
                <button type="button" aria-pressed={bottomMode === 'replay'} onClick={() => setBottomMode('replay')}>
                  Traffic replay
                </button>
                <button type="button" aria-pressed={bottomMode === 'telemetry'} onClick={() => setBottomMode('telemetry')}>
                  <BarChart3 size={12} /> Telemetry &amp; dead rules
                </button>
              </div>
              {bottomMode === 'replay' && (
                <div className="rm-actions" style={{ flexWrap: 'nowrap', gap: 5 }}>
                  <select className="rm-select" style={{ width: 122, height: 26, fontSize: 11.5 }}
                    value={replaySource} onChange={(e) => setReplaySource(e.target.value)}>
                    <option value="auto">Auto</option>
                    <option value="registered">Registered ({sampleEvents.length})</option>
                  </select>
                  <input className="rm-input" type="number" style={{ width: 58, height: 26 }} min={1} max={5000}
                    value={replayLimit} onChange={(e) => setReplayLimit(e.target.value)} />
                  <button type="button" className="rm-btn rm-btn--sm rm-btn--primary" disabled={replayBusy} onClick={runReplay}>
                    <Play size={12} /> Replay
                  </button>
                </div>
              )}
            </div>
            <div className="rm-panel-body">
              {bottomMode === 'telemetry' ? (
                <TelemetryPanel workspace={workspace} onReload={onReload} registeredEventCount={sampleEvents.length} />
              ) : (
                <div>
                  {replayErr && <div className="rm-alert rm-alert--error">{replayErr}</div>}
                  {!replayRes && !replayErr && (
                    <div style={{ fontSize: 12, color: 'var(--rm-muted)', padding: '6px 0' }}>
                      Replay records from the template&apos;s multi-tenant SQL query or from <strong>Registered events ({sampleEvents.length})</strong> (Active vs. Draft) and jump straight into the debugger on any changed outcome.
                    </div>
                  )}
                  {replayRes && (
                    <div>
                      <div className="rm-grid rm-grid--3" style={{ marginBottom: 10 }}>
                        <div>
                          <div className="rm-kpi-label">Records evaluated ({replayRes.source || 'dataset'})</div>
                          <div className="rm-kpi-value" style={{ fontSize: 16 }}>{replayRes.totalRecords}</div>
                        </div>
                        <div>
                          <div className="rm-kpi-label">Outcomes changed</div>
                          <div className="rm-kpi-value" style={{ fontSize: 16, color: replayRes.changedCount > 0 ? 'var(--rm-warn)' : 'var(--rm-ok)' }}>
                            {replayRes.changedCount}
                          </div>
                        </div>
                        <div>
                          <div className="rm-kpi-label">Distribution</div>
                          <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap', marginTop: 4 }}>
                            {Object.entries(replayRes.candidateOutcomes || {}).slice(0, 3).map(([k, v]) => (
                              <span key={k} className="rm-badge">{k}: {v}</span>
                            ))}
                          </div>
                        </div>
                      </div>
                      {(replayRes.sampleChanges || []).slice(0, 6).map((ch, idx) => (
                        <div key={idx} style={{ display: 'flex', alignItems: 'center', gap: 8, padding: '5px 0', borderTop: '1px solid var(--rm-border)', fontSize: 12 }}>
                          <span className="rm-mono" style={{ color: 'var(--rm-muted)' }}>#{ch.index + 1}</span>
                          <span className="rm-badge">{Object.values(ch.baseline || {}).join(',') || 'none'}</span>
                          <span>→</span>
                          <span className="rm-badge rm-badge--warn">{Object.values(ch.candidate || {}).join(',') || 'none'}</span>
                          <span className="rm-mono" style={{ flex: 1, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', color: 'var(--rm-muted)' }}>
                            {Object.entries(ch.inputs || {}).slice(0, 2).map(([k, v]) => `${k}=${v}`).join(' · ')}
                          </span>
                          <button type="button" className="rm-btn rm-btn--sm" onClick={() => {
                            const rows = Object.entries(ch.inputs || {}).map(([key, value]) => ({ key, value: String(value ?? '') }));
                            setFields(rows);
                            executeExplain(ch.inputs || {});
                          }}>Debug</button>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              )}
            </div>
          </div>

          <div className="rm-panel rm-panel--flush">
            <div className="rm-panel-head" style={{ justifyContent: 'space-between' }}>
              <strong style={{ fontSize: 13 }}>Regression cases ({cases.length})</strong>
              <div className="rm-actions">
                <button type="button" className="rm-btn rm-btn--sm" onClick={() => setAddingCase((a) => !a)}>
                  <Plus size={12} /> Add
                </button>
                <button type="button" className="rm-btn rm-btn--sm rm-btn--primary" disabled={caseBusy || cases.length === 0} onClick={runAllCases}>
                  <Play size={12} /> Run
                </button>
              </div>
            </div>
            <div className="rm-panel-body">
              {caseRun && (
                <div style={{ display: 'flex', gap: 6, marginBottom: 8 }}>
                  <span className="rm-badge rm-badge--ok">{caseRun.passed} PASS</span>
                  {caseRun.failed > 0 && <span className="rm-badge rm-badge--danger">{caseRun.failed} FAIL</span>}
                </div>
              )}
              {addingCase && (
                <form onSubmit={createQuickCase} style={{ display: 'flex', flexDirection: 'column', gap: 6, marginBottom: 10, padding: 8, background: 'var(--rm-raised)', borderRadius: 4, border: '1px solid var(--rm-border)' }}>
                  <input className="rm-input" required placeholder="Case name..." value={newCase.name}
                    onChange={(e) => setNewCase({ ...newCase, name: e.target.value })} />
                  <div className="rm-grid rm-grid--2">
                    <select className="rm-select" value={newCase.expectedVariable}
                      onChange={(e) => setNewCase({ ...newCase, expectedVariable: e.target.value })}>
                      {outputVars.map((v) => <option key={v.techName} value={v.techName}>{v.name}</option>)}
                    </select>
                    <input className="rm-input" required placeholder="Expected value..." value={newCase.expectedValue}
                      onChange={(e) => setNewCase({ ...newCase, expectedValue: e.target.value })} />
                  </div>
                  <div style={{ fontSize: 11, color: 'var(--rm-muted)' }}>Uses current left-rail override inputs.</div>
                  <button type="submit" className="rm-btn rm-btn--sm rm-btn--primary">Save test case</button>
                </form>
              )}
              {cases.length === 0 ? (
                <div style={{ fontSize: 12, color: 'var(--rm-muted)' }}>
                  No regression cases yet. Run a scenario and click <strong>Pin as test case</strong>.
                </div>
              ) : (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                  {cases.map((tc) => {
                    const resRow = caseRun?.results?.find((r) => r.uuid === tc.uuid);
                    return (
                      <div key={tc.uuid} style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, paddingBottom: 6, borderBottom: '1px solid var(--rm-border)' }}>
                        <div style={{ flex: 1, minWidth: 0 }}>
                          <div style={{ fontWeight: 600, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{tc.name}</div>
                          <div className="rm-mono" style={{ fontSize: 11, color: 'var(--rm-muted)' }}>
                            expect {tc.expectedVariable} = {tc.expectedValue}
                            {resRow && !resRow.passed ? ` (got ${resRow.actualValue ?? 'none'})` : ''}
                          </div>
                        </div>
                        {resRow && <span className={`rm-badge ${resRow.passed ? 'rm-badge--ok' : 'rm-badge--danger'}`}>{resRow.passed ? 'PASS' : 'FAIL'}</span>}
                        <button type="button" className="rm-btn rm-btn--sm" style={{ padding: '0 6px' }}
                          onClick={() => {
                            const rows = Object.entries(tc.inputs || {}).map(([key, value]) => ({ key, value: String(value ?? '') }));
                            setFields(rows);
                            executeExplain(tc.inputs || {});
                          }}>Debug</button>
                        <button type="button" className="rm-btn rm-btn--sm" style={{ padding: '0 6px' }}
                          onClick={async () => { await api.del(`/rule-sets/${workspace.id}/test-cases/${tc.uuid}`); loadCases(); }}>
                          <Trash2 size={11} />
                        </button>
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          </div>
        </div>
      </div>

      {/* REGISTERED SAMPLE EVENTS & EXTERNAL INGEST API MODAL */}
      {eventModalOpen && (
        <div className="rm-modal-backdrop" onClick={() => setEventModalOpen(false)}>
          <div className="rm-modal rm-modal--wide" style={{ maxHeight: '90vh', overflowY: 'auto' }} onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 6px' }}>Registered Sample Events &amp; API Ingestion</h3>
            <p style={{ fontSize: 12, color: 'var(--cs-muted)', margin: '0 0 12px' }}>
              Register representative records or events via UI or directly from external systems via REST API so business analysts can always simulate and replay them in 1 click.
            </p>

            {/* External API Snippet */}
            <details style={{ marginBottom: 12, padding: 8, border: '1px solid var(--cs-border)', borderRadius: 4, background: 'var(--cs-raised)', fontSize: 12 }}>
              <summary style={{ cursor: 'pointer', fontWeight: 600 }}>
                External REST API endpoints (User API &amp; Machine Runtime API)
              </summary>
              <pre className="rm-mono" style={{ margin: '8px 0 0', fontSize: 11, whiteSpace: 'pre-wrap', overflowX: 'auto' }}>
{`# Register / upsert 1 event (idempotent by externalId):
POST /api/rule-manager/rule-sets/${workspace.id}/sample-events
# Or via machine-to-machine runtime API:
POST /api/rule-manager/runtime/v1/rule-sets/${workspace.id}/sample-events
POST /api/rule-manager/runtime/v1/rule-sets/${workspace.id}/sample-events/batch

{
  "externalId": "EVT-2026-001",
  "label": "High-value cross-border event",
  "tags": ["high-value", "regression"],
  "payload": { "${inputVars[0]?.techName || 'FIELD_A'}": "VALUE_1" }
}`}
              </pre>
            </details>

            {/* Add / Upsert Event Form */}
            <form onSubmit={registerSampleEvent} style={{ padding: 10, border: '1px solid var(--cs-border)', borderRadius: 4, marginBottom: 12 }} className="rm-grid">
              <strong style={{ fontSize: 12 }}>Register / Update Sample Event</strong>
              <div className="rm-grid rm-grid--3">
                <div>
                  <label className="rm-label">External ID (optional, upserts)</label>
                  <input className="rm-input rm-mono" value={eventForm.externalId}
                    onChange={(e) => setEventForm({ ...eventForm, externalId: e.target.value })}
                    placeholder="e.g. EVT-1042" />
                </div>
                <div>
                  <label className="rm-label">Label *</label>
                  <input className="rm-input" required value={eventForm.label}
                    onChange={(e) => setEventForm({ ...eventForm, label: e.target.value })}
                    placeholder="e.g. Edge case #1" />
                </div>
                <div>
                  <label className="rm-label">Tags (comma-separated)</label>
                  <input className="rm-input" value={eventForm.tags}
                    onChange={(e) => setEventForm({ ...eventForm, tags: e.target.value })}
                    placeholder="e.g. vip, edge-case" />
                </div>
              </div>
              <div>
                <label className="rm-label">Payload JSON (field -&gt; value) *</label>
                <textarea className="rm-textarea" rows={4} required value={eventForm.payloadJson}
                  onChange={(e) => setEventForm({ ...eventForm, payloadJson: e.target.value })}
                  placeholder='{"FIELD_A": "100", "FIELD_B": "DE"}' />
              </div>
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 6 }}>
                <button type="submit" className="rm-btn rm-btn--primary rm-btn--sm">
                  <Plus size={12} /> Save sample event
                </button>
              </div>
            </form>

            {/* Existing Registered Events List */}
            <div>
              <strong style={{ fontSize: 12, display: 'block', marginBottom: 6 }}>
                Registered Events ({sampleEvents.length})
              </strong>
              {sampleEvents.length === 0 ? (
                <div style={{ fontSize: 12, color: 'var(--cs-muted)', padding: '8px 0' }}>
                  No sample events registered for this rule set yet.
                </div>
              ) : (
                <div style={{ maxHeight: 220, overflowY: 'auto', border: '1px solid var(--cs-border)', borderRadius: 4 }}>
                  <table className="rm-table">
                    <thead>
                      <tr>
                        <th>External ID</th>
                        <th>Label</th>
                        <th>Fields</th>
                        <th />
                      </tr>
                    </thead>
                    <tbody>
                      {sampleEvents.map((ev) => (
                        <tr key={ev.uuid}>
                          <td className="rm-mono" style={{ fontSize: 11.5 }}>{ev.externalId || '–'}</td>
                          <td>
                            <strong>{ev.label}</strong>
                            {(ev.tags || []).map((t) => (
                              <span key={t} className="rm-badge" style={{ marginLeft: 4, fontSize: 10 }}>{t}</span>
                            ))}
                          </td>
                          <td className="rm-mono" style={{ fontSize: 11, color: 'var(--cs-muted)', maxWidth: 260, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {Object.entries(ev.payload || {}).slice(0, 3).map(([k, v]) => `${k}=${v}`).join(' · ')}
                          </td>
                          <td style={{ textAlign: 'right', whiteSpace: 'nowrap' }}>
                            <button type="button" className="rm-btn rm-btn--xs rm-btn--primary" onClick={() => {
                              setEventModalOpen(false);
                              selectSampleEvent(ev);
                            }}>
                              Debug
                            </button>{' '}
                            <button type="button" className="rm-btn rm-btn--xs rm-btn--danger" onClick={async () => {
                              await api.del(`/rule-sets/${workspace.id}/sample-events/${ev.uuid}`);
                              await loadSampleEvents();
                            }}>
                              <Trash2 size={11} />
                            </button>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>

            <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 12 }}>
              <button type="button" className="rm-btn" onClick={() => setEventModalOpen(false)}>Close</button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
