import React from 'react';
import { ShieldCheck, AlertTriangle, CheckCircle2, XCircle, Send } from 'lucide-react';
import { api } from '../api';

/**
 * Pre-Publish Safety Gate modal showing diff summary, regression test suite status,
 * quality blockers/warnings, and a change reason note for the 4-eyes reviewer & audit trail.
 */
export default function PublishGateModal({ ruleSetId, fourEyes, onPublished, onClose }) {
  const [check, setCheck] = React.useState(null);
  const [changeNote, setChangeNote] = React.useState('');
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState(null);

  React.useEffect(() => {
    let active = true;
    api.get(`/rule-sets/${ruleSetId}/publish-check`)
      .then((res) => { if (active) setCheck(res); })
      .catch((e) => { if (active) setError(e.message); });
    return () => { active = false; };
  }, [ruleSetId]);

  const confirmPublish = async (e) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api.post(`/rule-sets/${ruleSetId}/publish`, { changeNote: changeNote.trim() || null });
      await onPublished();
      onClose();
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="rm-modal-backdrop" onClick={onClose}>
      <div className="rm-modal" style={{ maxWidth: 560 }} onClick={(e) => e.stopPropagation()}>
        <div className="rm-header" style={{ marginBottom: 12 }}>
          <h3 style={{ margin: 0, fontSize: 16, display: 'flex', alignItems: 'center', gap: 8 }}>
            <ShieldCheck size={17} /> Pre-Publish Safety Check
          </h3>
          <button type="button" className="rm-btn rm-btn--sm" onClick={onClose}>Close</button>
        </div>

        {error && <div className="rm-alert rm-alert--error">{error}</div>}
        {!check && !error && <div style={{ padding: 20, color: 'var(--rm-muted)' }}>Running pre-publish checks...</div>}

        {check && (
          <form onSubmit={confirmPublish}>
            <div className="rm-grid rm-grid--3" style={{ marginBottom: 12 }}>
              <div className="rm-kpi">
                <div className="rm-kpi-label">Diff Changes</div>
                <div className="rm-kpi-value" style={{ fontSize: 14 }}>
                  +{check.diff?.addedCount || 0} / ~{check.diff?.modifiedCount || 0} / -{check.diff?.removedCount || 0}
                </div>
              </div>
              <div className="rm-kpi">
                <div className="rm-kpi-label">Regression Tests</div>
                <div className="rm-kpi-value" style={{ fontSize: 14, color: (check.testRun?.failed || 0) > 0 ? 'var(--rm-danger)' : 'var(--rm-ok)' }}>
                  {check.testRun ? `${check.testRun.passed}/${check.testRun.total} passed` : 'None'}
                </div>
              </div>
              <div className="rm-kpi">
                <div className="rm-kpi-label">Quality Score</div>
                <div className="rm-kpi-value" style={{ fontSize: 14 }}>{check.qualityScore}/100</div>
              </div>
            </div>

            {check.blockers?.length > 0 && (
              <div className="rm-alert rm-alert--error" style={{ marginBottom: 10 }}>
                <strong style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                  <XCircle size={14} /> Blockers detected
                </strong>
                {check.blockers.map((b, i) => <div key={i} style={{ marginTop: 3 }}>• {b}</div>)}
              </div>
            )}

            {check.warnings?.length > 0 && (
              <div className="rm-alert rm-alert--warn" style={{ marginBottom: 10 }}>
                <strong style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                  <AlertTriangle size={14} /> Review warnings
                </strong>
                {check.warnings.map((w, i) => <div key={i} style={{ marginTop: 3 }}>• {w}</div>)}
              </div>
            )}

            {check.blockers?.length === 0 && check.warnings?.length === 0 && (
              <div className="rm-alert rm-alert--ok" style={{ marginBottom: 10, display: 'flex', alignItems: 'center', gap: 6 }}>
                <CheckCircle2 size={14} /> All pre-publish checks passed.
              </div>
            )}

            <div style={{ marginBottom: 12 }}>
              <label className="rm-label">
                Change reason / audit note {fourEyes ? '(shown to 4-eyes reviewer)' : '(stored in version history)'}
              </label>
              <textarea
                className="rm-textarea"
                style={{ minHeight: 72, fontFamily: 'inherit' }}
                value={changeNote}
                onChange={(e) => setChangeNote(e.target.value)}
                placeholder="Summarize why these rules were added, adjusted, or retired..."
              />
            </div>

            <div className="rm-actions" style={{ justifyContent: 'flex-end' }}>
              <button type="button" className="rm-btn" onClick={onClose}>Cancel</button>
              <button type="submit" className="rm-btn rm-btn--primary" disabled={busy}>
                <Send size={13} /> {fourEyes ? 'Publish for 4-eyes review' : 'Publish & activate'}
              </button>
            </div>
          </form>
        )}
      </div>
    </div>
  );
}
