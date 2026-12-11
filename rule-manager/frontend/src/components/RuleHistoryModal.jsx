import React from 'react';
import { History, RotateCcw } from 'lucide-react';
import { api } from '../api';
import { buildRuleSummary } from '../ruleSummary';

const KIND_BADGE = {
  CREATED: 'rm-badge--ok',
  MODIFIED: 'rm-badge--accent',
  MOVED: 'rm-badge--warn',
  REMOVED: 'rm-badge--danger'
};

/** Modal timeline showing every historical publication where a single rule was created, modified, moved, or removed. */
export default function RuleHistoryModal({
  ruleSetId, ruleUuid, ruleNumber, ruleName,
  variables, decisionVariable, lists, isDraftMode, onLoadVersion, onClose
}) {
  const [entries, setEntries] = React.useState(null);
  const [error, setError] = React.useState(null);

  React.useEffect(() => {
    let active = true;
    const q = ruleNumber != null ? `?ruleNumber=${encodeURIComponent(ruleNumber)}` : '';
    api.get(`/rule-sets/${ruleSetId}/rules/${encodeURIComponent(ruleUuid)}/history${q}`)
      .then((rows) => { if (active) setEntries(rows || []); })
      .catch((e) => { if (active) setError(e.message); });
    return () => { active = false; };
  }, [ruleSetId, ruleUuid, ruleNumber]);

  return (
    <div className="rm-modal-backdrop" onClick={onClose}>
      <div className="rm-modal rm-modal--wide" onClick={(e) => e.stopPropagation()}>
        <div className="rm-header" style={{ marginBottom: 12 }}>
          <div>
            <h3 style={{ margin: 0, fontSize: 16, display: 'flex', alignItems: 'center', gap: 8 }}>
              <History size={16} /> Rule History: {ruleName}
            </h3>
            <div style={{ fontSize: 12, color: 'var(--rm-muted)', marginTop: 2 }}>
              All published versions where this rule changed, with author and change note.
            </div>
          </div>
          <button type="button" className="rm-btn rm-btn--sm" onClick={onClose}>Close</button>
        </div>

        {error && <div className="rm-alert rm-alert--error">{error}</div>}
        {entries === null && !error && <div style={{ padding: 20, color: 'var(--rm-muted)' }}>Loading rule history...</div>}
        {entries && entries.length === 0 && (
          <div style={{ padding: 24, textAlign: 'center', color: 'var(--rm-muted)', fontSize: 13 }}>
            No published history yet for this rule (it may exist only in the current draft).
          </div>
        )}

        {entries && entries.length > 0 && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            {entries.map((e) => (
              <div key={`${e.publicationId}-${e.changeKind}`} className="rm-card" style={{ padding: 12, background: 'var(--rm-subtle)' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                    <strong>v{e.versionNumber}</strong>
                    <span className={`rm-badge ${KIND_BADGE[e.changeKind] || ''}`}>{e.changeKind}</span>
                    <span className="rm-badge">{e.status}</span>
                    {e.position != null && (
                      <span className="rm-mono" style={{ fontSize: 11, color: 'var(--rm-muted)' }}>
                        pos {e.previousPosition != null && e.previousPosition !== e.position ? `${e.previousPosition} → ${e.position}` : `#${e.position}`}
                      </span>
                    )}
                  </div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                    <span style={{ fontSize: 11, color: 'var(--rm-muted)' }}>
                      {e.publishedBy} · {e.publishedAt ? new Date(e.publishedAt).toLocaleString() : ''}
                    </span>
                    {isDraftMode && e.rule && onLoadVersion && (
                      <button type="button" className="rm-btn rm-btn--sm" onClick={() => { onLoadVersion(e.rule); onClose(); }}>
                        <RotateCcw size={12} /> Load into editor
                      </button>
                    )}
                  </div>
                </div>
                {e.changeNote && (
                  <div style={{ fontSize: 12, marginTop: 6 }}>
                    <strong>Change reason:</strong> {e.changeNote}
                  </div>
                )}
                {e.reviewNote && (
                  <div style={{ fontSize: 12, color: 'var(--rm-muted)', marginTop: 2 }}>
                    <strong>Review note:</strong> {e.reviewNote}
                  </div>
                )}
                {e.rule && (
                  <div style={{ fontSize: 12, color: 'var(--rm-muted)', marginTop: 6 }}>
                    {buildRuleSummary(e.rule, variables, decisionVariable, lists)}
                  </div>
                )}
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
