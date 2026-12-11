import React from 'react';
import { Upload, CheckCircle2, AlertTriangle } from 'lucide-react';
import { api } from '../api';

/**
 * Generic 2-step Rule Import Wizard:
 * Step 1: Paste or upload CanonicalRule JSON (array or { rules: [...] }).
 * Step 2: Inspect pre-flight validation (unknown vars, unsupported ops, >256 auto-extract count) and apply to draft.
 */
export default function ImportRulesModal({ ruleSetId, onImported, onClose }) {
  const [rawJson, setRawJson] = React.useState('');
  const [autoExtract, setAutoExtract] = React.useState(true);
  const [replaceExisting, setReplaceExisting] = React.useState(false);
  const [preview, setPreview] = React.useState(null);
  const [parsedPayload, setParsedPayload] = React.useState(null);
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState(null);
  const fileRef = React.useRef(null);

  const parseInput = (text) => {
    const data = JSON.parse(text);
    const rules = Array.isArray(data) ? data : Array.isArray(data?.rules) ? data.rules : null;
    if (!rules) throw new Error('JSON must be an array of CanonicalRule objects or an exported promotion bundle ({ rules, lists }).');
    const lists = Array.isArray(data?.lists) ? data.lists : null;
    return { rules, lists };
  };

  const runPreview = async (overrideText, nextAutoExtract = autoExtract) => {
    setError(null);
    let payload;
    try {
      payload = parseInput(overrideText ?? rawJson);
    } catch (e) {
      setError(`Invalid JSON: ${e.message}`);
      return;
    }
    setBusy(true);
    try {
      const res = await api.post(`/rule-sets/${ruleSetId}/import/preview`, {
        rules: payload.rules,
        lists: payload.lists,
        autoExtractOversized: nextAutoExtract,
        replaceExisting
      });
      setParsedPayload(payload);
      setPreview(res);
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  const applyImport = async () => {
    if (!parsedPayload?.rules?.length) return;
    setBusy(true);
    setError(null);
    try {
      const res = await api.post(`/rule-sets/${ruleSetId}/import/apply`, {
        rules: parsedPayload.rules,
        lists: parsedPayload.lists,
        autoExtractOversized: autoExtract,
        replaceExisting
      });
      await onImported(res);
      onClose();
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="rm-modal-backdrop" onClick={onClose}>
      <div className="rm-modal rm-modal--wide" onClick={(e) => e.stopPropagation()}>
        <div className="rm-header" style={{ marginBottom: 10 }}>
          <div>
            <h3 style={{ margin: 0, fontSize: 16, display: 'flex', alignItems: 'center', gap: 8 }}>
              <Upload size={16} /> Import Rules (Generic Pre-Flight Wizard)
            </h3>
            <div style={{ fontSize: 12, color: 'var(--rm-muted)', marginTop: 2 }}>
              Validates variables, operators, and 256-value inline bounds before writing anything into the draft.
            </div>
          </div>
          <button type="button" className="rm-btn rm-btn--sm" onClick={onClose}>Close</button>
        </div>

        {error && <div className="rm-alert rm-alert--error">{error}</div>}

        <div style={{ display: 'flex', gap: 12, alignItems: 'center', marginBottom: 8, flexWrap: 'wrap' }}>
          <input
            ref={fileRef}
            type="file"
            accept=".json,application/json"
            style={{ display: 'none' }}
            onChange={async (e) => {
              const f = e.target.files?.[0];
              if (!f) return;
              const txt = await f.text();
              setRawJson(txt);
              setPreview(null);
              e.target.value = '';
            }}
          />
          <button type="button" className="rm-btn rm-btn--sm" onClick={() => fileRef.current?.click()}>
            <Upload size={12} /> Load JSON file
          </button>
          <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12 }}>
            <input type="checkbox" checked={autoExtract} onChange={(e) => {
              const next = e.target.checked;
              setAutoExtract(next);
              if (preview) runPreview(rawJson, next);
            }} />
            Auto-extract &gt;256 inline values into Managed Lists
          </label>
          <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12 }}>
            <input type="checkbox" checked={replaceExisting} onChange={(e) => setReplaceExisting(e.target.checked)} />
            Replace existing draft rules
          </label>
        </div>

        <textarea
          className="rm-textarea"
          style={{ minHeight: 150, marginBottom: 10 }}
          value={rawJson}
          onChange={(e) => { setRawJson(e.target.value); setPreview(null); }}
          placeholder='Paste CanonicalRule JSON array: [{"name":"Rule 1","conditions":[...],"actions":[...]}]'
        />

        {preview && (
          <div className={`rm-alert ${preview.canImport ? 'rm-alert--ok' : 'rm-alert--warn'}`} style={{ marginBottom: 12 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontWeight: 600 }}>
              {preview.canImport ? <CheckCircle2 size={15} /> : <AlertTriangle size={15} />}
              <span>
                {preview.readyCount} / {preview.totalRules} rules ready
                {preview.bundledLists > 0 ? ` · ${preview.bundledLists} bundled Managed List(s) will be created & linked` : ''}
                {preview.autoExtractableConditions > 0 ? ` · ${preview.autoExtractableConditions} oversized condition(s) will auto-extract into Managed Lists` : ''}
              </span>
            </div>
            {preview.unknownVariables?.length > 0 && (
              <div style={{ fontSize: 12, marginTop: 4 }}>
                Unknown / restricted variables: <code className="rm-mono">{preview.unknownVariables.join(', ')}</code>
              </div>
            )}
            {preview.unsupportedOperators?.length > 0 && (
              <div style={{ fontSize: 12, marginTop: 4 }}>
                Unsupported operators: <code className="rm-mono">{preview.unsupportedOperators.join(', ')}</code>
              </div>
            )}
            {preview.issues?.length > 0 && (
              <div style={{ marginTop: 6, maxHeight: 130, overflowY: 'auto', fontSize: 12 }}>
                {preview.issues.map((it, idx) => (
                  <div key={idx}>
                    #{it.index} <strong>{it.name}</strong>:{' '}
                    {it.errors ? it.errors.join('; ') : `will create ${it.autoExtractLists} managed list(s)`}
                  </div>
                ))}
              </div>
            )}
          </div>
        )}

        <div className="rm-actions" style={{ justifyContent: 'flex-end' }}>
          <button type="button" className="rm-btn" disabled={busy || !rawJson.trim()} onClick={() => runPreview()}>
            Validate / Pre-flight check
          </button>
          <button
            type="button"
            className="rm-btn rm-btn--primary"
            disabled={busy || !preview?.canImport}
            onClick={applyImport}
          >
            Import {preview?.readyCount || 0} rule(s) into draft
          </button>
        </div>
      </div>
    </div>
  );
}
