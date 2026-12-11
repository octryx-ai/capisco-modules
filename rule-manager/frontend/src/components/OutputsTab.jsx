import React from 'react';
import { Plus, Save, ArrowUp, ArrowDown, Trash2 } from 'lucide-react';
import { api } from '../api';
import { meaningBadgeClass } from '../decisionMeaning';

const ROLES = [
  ['DECISION', 'Decision'],
  ['OUTPUT', 'Output'],
  ['HINT', 'Hint']
];

const MEANINGS = [
  ['PASS', 'Pass'],
  ['CHECK', 'Check'],
  ['STOP', 'Stop'],
  ['NEUTRAL', 'Neutral']
];

const ROLE_HELP = {
  DECISION: 'Primary decision of a rule. Define your domain badges below (code, label, colour meaning, order) — they power the rule badges, THEN buttons, and the rule list filter.',
  OUTPUT: 'Additional output a rule can set under Then. Define its allowed options below; it does not colour or filter the rule list.',
  HINT: 'Free text a rule writes for analysts and downstream rule sets. It is passed on, not shown as a badge.'
};

const ROLE_BADGE_CLASS = {
  DECISION: 'rm-badge--accent',
  OUTPUT: '',
  HINT: 'rm-badge--warn'
};

export default function OutputsTab({ template, onTemplateUpdated, onOpenAddOutput }) {
  const outputs = React.useMemo(
    () => (template?.variables || []).filter((v) => v.ioType === 'OUTPUT'),
    [template]
  );

  const [selectedTech, setSelectedTech] = React.useState(null);
  const [draftOptions, setDraftOptions] = React.useState([]);
  const [dirty, setDirty] = React.useState(false);
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState(null);
  const [notice, setNotice] = React.useState(null);

  const current = React.useMemo(() => {
    if (!outputs.length) return null;
    return outputs.find((o) => o.techName === selectedTech)
      || outputs.find((o) => o.outputRole === 'DECISION')
      || outputs[0];
  }, [outputs, selectedTech]);

  React.useEffect(() => {
    if (!current) {
      setDraftOptions([]);
      setDirty(false);
      return;
    }
    setDraftOptions((current.options || []).map((o, i) => ({
      _key: `${o.techValue}-${i}`,
      techValue: o.techValue || '',
      label: o.label || o.techValue || '',
      meaning: o.meaning || o.effectiveMeaning || 'NEUTRAL'
    })));
    setDirty(false);
  }, [current?.techName, current?.options?.length, template?.id, template?.updatedAt]);

  const roleOf = (v) => v?.outputRole || (template?.decisionVariable?.techName === v?.techName ? 'DECISION' : 'OUTPUT');

  const changeRole = async (nextRole) => {
    if (!current) return;
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      const updated = await api.put(
        `/templates/${template.id}/outputs/${encodeURIComponent(current.techName)}/role`,
        { outputRole: nextRole }
      );
      onTemplateUpdated(updated);
      setNotice(`Role of ${current.name} set to ${nextRole}.`);
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  const saveOptions = async () => {
    if (!current) return;
    const cleaned = draftOptions.map((o) => ({
      techValue: String(o.techValue || '').trim(),
      label: String(o.label || o.techValue || '').trim(),
      meaning: o.meaning || 'NEUTRAL'
    }));
    if (cleaned.length === 0) {
      setError('Define at least one option / badge.');
      return;
    }
    if (cleaned.some((o) => !o.techValue)) {
      setError('Every badge option needs a non-empty technical value.');
      return;
    }
    const seen = new Set();
    for (const o of cleaned) {
      const k = o.techValue.toLowerCase();
      if (seen.has(k)) {
        setError(`Duplicate value "${o.techValue}". Every option must have a unique value.`);
        return;
      }
      seen.add(k);
    }
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      const updated = await api.put(
        `/templates/${template.id}/outputs/${encodeURIComponent(current.techName)}/options`,
        cleaned
      );
      onTemplateUpdated(updated);
      setDirty(false);
      setNotice(`Saved ${cleaned.length} badge option(s) for ${current.name}.`);
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  const moveOption = (idx, delta) => {
    const target = idx + delta;
    if (target < 0 || target >= draftOptions.length) return;
    const next = [...draftOptions];
    const [moved] = next.splice(idx, 1);
    next.splice(target, 0, moved);
    setDraftOptions(next);
    setDirty(true);
  };

  const updateOption = (idx, patch) => {
    const next = [...draftOptions];
    next[idx] = { ...next[idx], ...patch };
    setDraftOptions(next);
    setDirty(true);
  };

  const addOption = () => {
    const n = draftOptions.length + 1;
    setDraftOptions((prev) => [
      ...prev,
      { _key: `new-${Date.now()}-${n}`, techValue: '', label: '', meaning: 'NEUTRAL' }
    ]);
    setDirty(true);
  };

  const removeOption = (idx) => {
    if (draftOptions.length <= 1) return;
    setDraftOptions((prev) => prev.filter((_, i) => i !== idx));
    setDirty(true);
  };

  const decisionVar = template?.decisionVariable;
  const previewOptions = current && decisionVar && current.techName === decisionVar.techName
    ? draftOptions.filter((o) => o.techValue || o.label)
    : (decisionVar?.options || []).map((o, i) => ({
        _key: `${o.techValue}-${i}`,
        techValue: o.techValue,
        label: o.label || o.techValue,
        meaning: o.effectiveMeaning || o.meaning || 'NEUTRAL'
      }));

  const checks = template?.outputChecks || [];

  return (
    <div>
      {error && <div className="rm-alert rm-alert--error">{error}</div>}
      {notice && <div className="rm-alert rm-alert--ok">{notice}</div>}

      <div className="rm-outputs-grid">
        {/* LEFT: Outputs list */}
        <section className="rm-panel" aria-label="Outputs">
          <div className="rm-panel__head">
            <span className="rm-panel__title">Outputs</span>
            <div style={{ flex: '1 1 auto' }} />
            <button type="button" className="rm-btn rm-btn--xs" onClick={onOpenAddOutput}>
              <Plus size={12} /> Add output
            </button>
          </div>
          {outputs.length === 0 && (
            <div style={{ padding: 14, color: 'var(--cs-muted)', fontSize: 12 }}>
              No output variables yet. Add at least one OPTION output as the decision.
            </div>
          )}
          {outputs.map((o) => {
            const role = o.outputRole || (decisionVar?.techName === o.techName && decisionVar?.suggested ? 'SUGGESTED' : 'OUTPUT');
            const selected = current?.techName === o.techName;
            return (
              <button
                key={o.techName}
                type="button"
                onClick={() => setSelectedTech(o.techName)}
                style={{
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 2,
                  width: '100%',
                  textAlign: 'left',
                  padding: '9px 12px',
                  border: 0,
                  borderBottom: '1px solid var(--cs-border)',
                  cursor: 'pointer',
                  color: 'var(--cs-ink)',
                  background: selected ? 'var(--cs-accent-soft)' : 'transparent',
                  boxShadow: selected ? 'inset 3px 0 0 var(--cs-accent)' : 'none'
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                  <span style={{ fontWeight: 600, fontSize: 13 }}>{o.name}</span>
                  <span className={`rm-badge ${ROLE_BADGE_CLASS[role] || ''}`}>{role}</span>
                </div>
                <span className="rm-mono" style={{ fontSize: 11, color: 'var(--cs-muted)' }}>
                  {o.techName} · {o.valueType}
                </span>
              </button>
            );
          })}
          <div style={{ padding: '10px 12px', fontSize: 12, color: 'var(--cs-muted)' }}>
            Exactly one output is the decision. Its domain badges power rule tags, THEN actions, and the rule filter.
          </div>
        </section>

        {/* CENTER: Output role + Domain Badge & Option Designer */}
        <section className="rm-panel" aria-label="Output configuration">
          {!current ? (
            <div style={{ padding: 28, textAlign: 'center', color: 'var(--cs-muted)' }}>Select an output variable.</div>
          ) : (
            <>
              <div className="rm-panel__head" style={{ padding: '12px 14px' }}>
                <h2 style={{ margin: 0, fontSize: 15, fontWeight: 600 }}>{current.name}</h2>
                <span className="rm-mono" style={{ color: 'var(--cs-muted)' }}>{current.techName}</span>
                <div style={{ flex: '1 1 auto' }} />
                <span className="rm-lbl">Role</span>
                <div className="rm-seg" role="group" aria-label="Output role">
                  {ROLES.map(([key, lbl]) => (
                    <button key={key} type="button" disabled={busy}
                      aria-pressed={String(roleOf(current) === key)}
                      onClick={() => changeRole(key)}>{lbl}</button>
                  ))}
                </div>
              </div>
              <div style={{ padding: '10px 14px', fontSize: 12, color: 'var(--cs-muted)', borderBottom: '1px solid var(--cs-border)' }}>
                {ROLE_HELP[roleOf(current)] || ROLE_HELP.OUTPUT}
              </div>

              {current.valueType === 'OPTION' && roleOf(current) !== 'HINT' ? (
                <>
                  <div style={{ overflowX: 'auto' }}>
                    <table className="rm-table">
                      <thead>
                        <tr>
                          <th style={{ width: 72 }}>Order</th>
                          <th style={{ width: 115 }}>Value</th>
                          <th style={{ minWidth: 130 }}>Badge label</th>
                          <th>Meaning (colour)</th>
                          <th>Badge</th>
                          <th style={{ width: 32 }} />
                        </tr>
                      </thead>
                      <tbody>
                        {draftOptions.map((op, idx) => (
                          <tr key={op._key}>
                            <td style={{ whiteSpace: 'nowrap' }}>
                              <span className="rm-mono" style={{ color: 'var(--cs-muted)', marginRight: 5 }}>{idx + 1}</span>
                              <button type="button" className="rm-btn rm-btn--xs" style={{ padding: '0 4px', height: 22 }}
                                disabled={idx === 0} onClick={() => moveOption(idx, -1)} aria-label={`Move ${op.label || idx + 1} up`}>
                                <ArrowUp size={11} />
                              </button>{' '}
                              <button type="button" className="rm-btn rm-btn--xs" style={{ padding: '0 4px', height: 22 }}
                                disabled={idx === draftOptions.length - 1} onClick={() => moveOption(idx, 1)} aria-label={`Move ${op.label || idx + 1} down`}>
                                <ArrowDown size={11} />
                              </button>
                            </td>
                            <td>
                              <input
                                className="rm-input rm-mono"
                                style={{ height: 26, fontSize: 12 }}
                                value={op.techValue}
                                placeholder="CODE"
                                aria-label={`Technical value ${idx + 1}`}
                                onChange={(e) => updateOption(idx, { techValue: e.target.value })}
                              />
                            </td>
                            <td>
                              <input
                                className="rm-input"
                                style={{ height: 26, fontSize: 12, fontWeight: 500 }}
                                value={op.label}
                                placeholder="Display badge…"
                                aria-label={`Badge label ${idx + 1}`}
                                onChange={(e) => updateOption(idx, { label: e.target.value })}
                              />
                            </td>
                            <td>
                              <div className="rm-seg" role="group" aria-label={`Meaning of ${op.label || op.techValue}`}>
                                {MEANINGS.map(([mKey, mLbl]) => (
                                  <button key={mKey} type="button"
                                    aria-pressed={String(op.meaning === mKey)}
                                    onClick={() => updateOption(idx, { meaning: mKey })}>{mLbl}</button>
                                ))}
                              </div>
                            </td>
                            <td>
                              <span className={`rm-badge ${meaningBadgeClass(op.meaning)}`}>
                                {op.label || op.techValue || '…'}
                              </span>
                            </td>
                            <td>
                              <button
                                type="button"
                                className="rm-btn rm-btn--xs"
                                style={{ border: 0, color: 'var(--cs-muted)', padding: '0 4px' }}
                                disabled={draftOptions.length <= 1}
                                onClick={() => removeOption(idx)}
                                title="Remove option"
                                aria-label={`Remove ${op.label || op.techValue}`}
                              >
                                <Trash2 size={12} />
                              </button>
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                  <div style={{ padding: '10px 14px', display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center', fontSize: 12, color: 'var(--cs-muted)' }}>
                    <button type="button" className="rm-btn rm-btn--sm" style={{ color: 'var(--cs-accent)' }} onClick={addOption}>
                      <Plus size={12} /> Add badge / option
                    </button>
                    <span>Order runs from mildest to strongest; colours come strictly from meaning.</span>
                    <button type="button" className="rm-btn rm-btn--primary rm-btn--sm" style={{ marginLeft: 'auto' }}
                      disabled={busy || !dirty} onClick={saveOptions}>
                      <Save size={13} /> Save badges &amp; options
                    </button>
                  </div>
                </>
              ) : (
                <div style={{ padding: 14, fontSize: 12, color: 'var(--cs-muted)' }}>
                  Free-text {roleOf(current).toLowerCase()} output ({current.valueType}). Rules write text values here without affecting the rule list badge.
                </div>
              )}
            </>
          )}
        </section>

        {/* RIGHT: Live Preview & Pre-save Checks */}
        <aside style={{ display: 'flex', flexDirection: 'column', gap: 12 }} aria-label="Effect">
          <div className="rm-panel">
            <div className="rm-panel__head">
              <span className="rm-panel__title">How the rule list shows it</span>
            </div>
            <div className="rm-panel__body" style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              {previewOptions.length === 0 ? (
                <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>Assign a DECISION option output to preview badges.</span>
              ) : (
                <>
                  {previewOptions.slice(0, 5).map((op, i) => (
                    <div key={op._key || op.techValue} style={{ display: 'flex', alignItems: 'center', gap: 6, padding: '6px 8px', border: '1px solid var(--cs-border)', borderRadius: 4 }}>
                      <span className="rm-mono" style={{ fontSize: 11, color: 'var(--cs-muted)', width: 28 }}>#{i + 1}</span>
                      <span style={{ flex: 1, fontSize: 12, fontWeight: 500, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        Sample rule ({op.label || op.techValue})
                      </span>
                      <span className={`rm-badge ${meaningBadgeClass(op.meaning)}`}>{op.label || op.techValue}</span>
                    </div>
                  ))}
                  <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4, marginTop: 2 }}>
                    <span className="rm-val-chip" style={{ fontFamily: 'inherit' }}>All</span>
                    {previewOptions.map((op) => (
                      <span key={op._key || op.techValue} className="rm-val-chip" style={{ fontFamily: 'inherit' }}>
                        {op.label || op.techValue}
                      </span>
                    ))}
                  </div>
                </>
              )}
            </div>
          </div>

          <div className="rm-panel">
            <div className="rm-panel__head">
              <span className="rm-panel__title">Checks before saving</span>
            </div>
            {checks.map((c, i) => (
              <div key={i} style={{ padding: '8px 12px', borderBottom: '1px solid var(--cs-border)', display: 'flex', gap: 8, alignItems: 'flex-start', fontSize: 12 }}>
                <span className={`rm-badge ${c.state === 'OK' ? 'rm-badge--ok' : c.state === 'WARN' ? 'rm-badge--warn' : 'rm-badge--danger'}`}>
                  {c.state}
                </span>
                <span>{c.text}</span>
              </div>
            ))}
          </div>
        </aside>
      </div>
    </div>
  );
}
