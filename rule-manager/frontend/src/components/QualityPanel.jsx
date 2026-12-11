import React from 'react';
import {
  Sparkles, RefreshCw, GitMerge, AlertTriangle, CheckCircle2, ListFilter, ArrowRight, Layers
} from 'lucide-react';
import { api } from '../api';

const KIND_LABELS = {
  ALL: 'All findings',
  MERGE_CANDIDATE: 'Mergeable rules',
  THRESHOLD_FAMILY: 'Threshold families',
  OVERSIZED_INLINE: 'Oversized lists',
  SHADOWED_RULE: 'Shadowed / Unreachable',
  EXPIRED_RULE: 'Expiring rules',
  SHARED_CLUSTER: 'Shared clusters',
  VALUE_HYGIENE: 'Value hygiene',
  INACTIVE_RULES: 'Inactive rules'
};

const SEV_CLASS = {
  HIGH: 'rm-badge--danger',
  MEDIUM: 'rm-badge--warn',
  LOW: ''
};

export default function QualityPanel({ workspace, onReload, onOpenRule }) {
  const [report, setReport] = React.useState(null);
  const [kindFilter, setKindFilter] = React.useState('ALL');
  const [listToggle, setListToggle] = React.useState({});
  const [loading, setLoading] = React.useState(true);
  const [busyId, setBusyId] = React.useState(null);
  const [error, setError] = React.useState(null);
  const [notice, setNotice] = React.useState(null);

  const load = React.useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const data = await api.get(`/rule-sets/${workspace.id}/quality`);
      setReport(data);
    } catch (e) {
      setError(e.message);
    } finally {
      setLoading(false);
    }
  }, [workspace.id]);

  React.useEffect(() => { load(); }, [load]);

  const runMerge = async (finding) => {
    setBusyId(finding.id);
    setError(null);
    setNotice(null);
    const createList = listToggle[finding.id] ?? finding.suggestList;
    try {
      const res = await api.post(`/rule-sets/${workspace.id}/quality/merge`, {
        ruleUuids: finding.rules.map((r) => r.uuid),
        createList,
        listName: createList ? `${finding.varyingVariable || 'Consolidated'} List` : null
      });
      setReport(res.quality);
      await onReload();
      setNotice(
        `Merged ${finding.rules.length} rules into 1 in draft (-${res.rulesRemoved} rules)`
        + (res.createdListId ? ` and created Managed List #${res.createdListId}.` : '.')
      );
    } catch (e) {
      setError(e.message);
    } finally {
      setBusyId(null);
    }
  };

  const runCleanFamily = async (finding, promoteToLists) => {
    setBusyId(finding.id);
    setError(null);
    setNotice(null);
    try {
      const res = await api.post(`/rule-sets/${workspace.id}/quality/clean-family`, {
        ruleUuids: finding.rules.map((r) => r.uuid),
        entityVariable: finding.varyingVariable,
        thresholdVariable: finding.thresholdVariable,
        removeOverlaps: true,
        promoteToLists
      });
      setReport(res.quality);
      await onReload();
      setNotice(
        `Updated ${res.rulesUpdated} tiered rule(s) in draft`
        + (res.overlapsRemoved > 0 ? `, removed ${res.overlapsRemoved} redundant cross-tier value(s)` : '')
        + (res.createdListIds?.length ? `, created ${res.createdListIds.length} Managed List(s).` : '.')
      );
    } catch (e) {
      setError(e.message);
    } finally {
      setBusyId(null);
    }
  };

  const runCleanSweep = async () => {
    setBusyId('__sweep__');
    setError(null);
    setNotice(null);
    try {
      const res = await api.post(`/rule-sets/${workspace.id}/quality/clean-sweep`, {
        cleanHygiene: true,
        extractOversized: true,
        deactivateShadowedAfterFallback: true
      });
      setReport(res.quality);
      await onReload();
      setNotice(
        `Safe Clean Sweep complete in draft: ${res.hygieneCleanedRules} rule(s) cleaned, `
        + `${res.extractedListCount} oversized inline set(s) moved to Managed Lists, `
        + `${res.deactivatedShadowedRules} unreachable rule(s) deactivated.`
      );
    } catch (e) {
      setError(e.message);
    } finally {
      setBusyId(null);
    }
  };

  const findings = report?.findings || [];
  const countsByKind = React.useMemo(() => {
    const m = { ALL: findings.length };
    findings.forEach((f) => { m[f.kind] = (m[f.kind] || 0) + 1; });
    return m;
  }, [findings]);

  const visible = kindFilter === 'ALL' ? findings : findings.filter((f) => f.kind === kindFilter);

  if (loading && !report) {
    return <div className="rm-panel" style={{ padding: 20, color: 'var(--cs-muted)' }}>Analysing rule set quality…</div>;
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
      <section className="rm-panel">
        <div className="rm-panel__head">
          <Sparkles size={14} style={{ color: 'var(--cs-accent)' }} />
          <span className="rm-panel__title">Rule quality &amp; consolidation</span>
          <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
            Mergeable rules, shadowed rules, oversized inline sets (&gt;256), and value hygiene
          </span>
          <div style={{ flex: '1 1 auto' }} />
          <button
            type="button"
            className="rm-btn rm-btn--primary rm-btn--sm"
            onClick={runCleanSweep}
            disabled={loading || busyId !== null}
            title="Trims duplicates/spaces, moves >256 inline sets to Managed Lists, and deactivates unreachable rules after fallback"
          >
            <Sparkles size={13} /> {busyId === '__sweep__' ? 'Cleaning…' : 'Safe Clean Sweep'}
          </button>
          <button type="button" className="rm-btn rm-btn--sm" onClick={load} disabled={loading}>
            <RefreshCw size={13} /> Re-analyse
          </button>
        </div>

        <div className="rm-panel__body" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          {error && <div className="rm-alert rm-alert--error">{error}</div>}
          {notice && <div className="rm-alert rm-alert--ok">{notice}</div>}

          {report && (
            <div className="rm-kpi-strip">
              <div className="rm-kpi-cell">
                <div className="rm-lbl">Quality score</div>
                <div
                  className="rm-kpi-cell__val"
                  style={{ color: report.qualityScore >= 80 ? 'var(--cs-ok-ink)' : report.qualityScore >= 50 ? 'var(--cs-warn-ink)' : 'var(--cs-danger-ink)' }}
                >
                  {report.qualityScore} / 100
                </div>
              </div>
              <div className="rm-kpi-cell">
                <div className="rm-lbl">Consolidation potential</div>
                <div className="rm-kpi-cell__val" style={{ fontSize: 16 }}>
                  {report.activeRules} → {report.targetRuleCount} rules
                  {report.potentialRuleReduction > 0 && (
                    <span style={{ fontSize: 12, color: 'var(--cs-ok-ink)', marginLeft: 6 }}>
                      (−{report.potentialRuleReduction})
                    </span>
                  )}
                </div>
              </div>
              <div className="rm-kpi-cell">
                <div className="rm-lbl">Order-safe merges</div>
                <div className="rm-kpi-cell__val">{report.orderSafeMergeGroups}</div>
              </div>
              <div className="rm-kpi-cell">
                <div className="rm-lbl">Findings (H / M / L)</div>
                <div className="rm-kpi-cell__val" style={{ fontSize: 16 }}>
                  <span style={{ color: 'var(--cs-danger-ink)' }}>{report.highCount}</span>
                  {' / '}
                  <span style={{ color: 'var(--cs-warn-ink)' }}>{report.mediumCount}</span>
                  {' / '}
                  <span style={{ color: 'var(--cs-muted)' }}>{report.lowCount}</span>
                </div>
              </div>
            </div>
          )}

          <div className="rm-seg" role="group" aria-label="Filter findings by category" style={{ alignSelf: 'flex-start', flexWrap: 'wrap' }}>
            {Object.entries(KIND_LABELS).map(([k, lbl]) => {
              const cnt = countsByKind[k] || 0;
              if (k !== 'ALL' && cnt === 0) return null;
              return (
                <button
                  key={k}
                  type="button"
                  aria-pressed={String(kindFilter === k)}
                  onClick={() => setKindFilter(k)}
                >
                  {lbl} ({cnt})
                </button>
              );
            })}
          </div>
        </div>
      </section>

      {visible.length === 0 ? (
        <div className="rm-panel" style={{ textAlign: 'center', padding: 28 }}>
          <CheckCircle2 size={20} style={{ color: 'var(--cs-ok-ink)', marginBottom: 6 }} />
          <div style={{ fontWeight: 600 }}>No quality issues in this category</div>
          <div style={{ fontSize: 12, color: 'var(--cs-muted)', marginTop: 4 }}>
            Your rule set is clean, reachable, and well consolidated.
          </div>
        </div>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          {visible.map((f) => {
            const isMerge = f.kind === 'MERGE_CANDIDATE';
            const isFamily = f.kind === 'THRESHOLD_FAMILY';
            const useList = listToggle[f.id] ?? f.suggestList;
            return (
              <div key={f.id} className="rm-panel" style={{ padding: 12 }}>
                <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
                  <div style={{ flex: '1 1 460px' }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap', marginBottom: 4 }}>
                      <span className={`rm-badge ${SEV_CLASS[f.severity] || ''}`}>{f.severity}</span>
                      <span className="rm-badge">{KIND_LABELS[f.kind] || f.kind}</span>
                      {isMerge && (
                        <span className={`rm-badge ${f.orderSafe ? 'rm-badge--ok' : 'rm-badge--warn'}`}>
                          {f.orderSafe ? <CheckCircle2 size={11} /> : <AlertTriangle size={11} />}
                          {f.orderSafe ? 'Order-safe' : 'Verify order'}
                        </span>
                      )}
                      {isFamily && f.overlapCount > 0 && (
                        <span className="rm-badge rm-badge--warn">
                          <AlertTriangle size={11} /> {f.overlapCount} cross-tier overlap{f.overlapCount === 1 ? '' : 's'}
                        </span>
                      )}
                      {f.rulesSaved > 0 && (
                        <span className="rm-badge rm-badge--accent">−{f.rulesSaved} rule{f.rulesSaved === 1 ? '' : 's'}</span>
                      )}
                    </div>
                    <div style={{ fontWeight: 600, fontSize: 14 }}>{f.title}</div>
                    <div style={{ fontSize: 12, color: 'var(--cs-muted)', marginTop: 4 }}>{f.summary}</div>
                    <div style={{ fontSize: 12, marginTop: 6 }}>
                      <strong>Recommendation:</strong> {f.recommendation}
                    </div>
                    {isFamily && f.tiers?.length > 0 ? (
                      <div style={{ marginTop: 10, border: '1px solid var(--cs-border)', borderRadius: 4, overflowX: 'auto' }}>
                        <table className="rm-table">
                          <thead>
                            <tr>
                              <th>{f.thresholdVariable} tier</th>
                              <th>Rule</th>
                              <th>Storage</th>
                              <th className="num">Values</th>
                              <th className="num">Redundant</th>
                            </tr>
                          </thead>
                          <tbody>
                            {f.tiers.map((t) => (
                              <tr key={t.ruleUuid}>
                                <td className="rm-mono" style={{ fontWeight: 600 }}>{t.thresholdLabel}</td>
                                <td>
                                  <span className="rm-mono" style={{ color: 'var(--cs-muted)', marginRight: 6 }}>
                                    {t.position}.{t.ruleNumber != null ? ` #${t.ruleNumber}` : ''}
                                  </span>
                                  {t.ruleName}
                                </td>
                                <td>
                                  <span className={`rm-badge ${t.alreadyListRef ? 'rm-badge--ok' : t.valueCount > 256 ? 'rm-badge--danger' : ''}`}>
                                    {t.alreadyListRef ? 'Managed list' : 'Inline'}
                                  </span>
                                </td>
                                <td className="num rm-mono">{t.valueCount}</td>
                                <td className="num rm-mono" style={{ color: t.redundantOverlapCount > 0 ? 'var(--cs-warn-ink)' : 'var(--cs-muted)' }}>
                                  {t.redundantOverlapCount > 0 ? `${t.redundantOverlapCount} dup` : '—'}
                                </td>
                              </tr>
                            ))}
                          </tbody>
                        </table>
                      </div>
                    ) : f.rules?.length > 0 && (
                      <div className="rm-chip-list" style={{ marginTop: 8 }}>
                        {f.rules.map((r) => (
                          <span key={r.uuid} className="rm-val-chip">
                            <span style={{ color: 'var(--cs-muted)' }}>
                              {r.position}.{r.ruleNumber != null ? ` #${r.ruleNumber}` : ''}
                            </span>{' '}
                            {r.name}
                          </span>
                        ))}
                      </div>
                    )}
                  </div>

                  <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end', gap: 8 }}>
                    {isMerge ? (
                      <>
                        <label style={{ display: 'flex', alignItems: 'center', gap: 5, fontSize: 12, color: 'var(--cs-muted)' }}>
                          <input type="checkbox" checked={Boolean(useList)}
                            onChange={(e) => setListToggle((p) => ({ ...p, [f.id]: e.target.checked }))} />
                          <ListFilter size={12} /> Move to Managed List
                        </label>
                        <button type="button" className="rm-btn rm-btn--primary rm-btn--sm"
                          disabled={busyId === f.id}
                          onClick={() => runMerge(f)}>
                          <GitMerge size={13} />
                          {busyId === f.id ? 'Merging…' : `Merge ${f.rules.length} rules in draft`}
                        </button>
                      </>
                    ) : isFamily ? (
                      <>
                        {f.overlapCount > 0 && (
                          <button type="button" className="rm-btn rm-btn--sm"
                            disabled={busyId === f.id}
                            onClick={() => runCleanFamily(f, false)}>
                            Clean {f.overlapCount} overlap{f.overlapCount === 1 ? '' : 's'}
                          </button>
                        )}
                        {f.suggestList && (
                          <button type="button" className="rm-btn rm-btn--primary rm-btn--sm"
                            disabled={busyId === f.id}
                            onClick={() => runCleanFamily(f, true)}>
                            <Layers size={13} />
                            {busyId === f.id ? 'Updating…' : 'Extract tiers to Managed Lists'}
                          </button>
                        )}
                      </>
                    ) : (
                      f.rules?.[0] && onOpenRule && (
                        <button type="button" className="rm-btn rm-btn--sm" onClick={() => onOpenRule(f.rules[0].uuid)}>
                          Inspect rule <ArrowRight size={12} />
                        </button>
                      )
                    )}
                  </div>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
