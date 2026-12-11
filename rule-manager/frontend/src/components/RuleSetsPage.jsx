import React from 'react';
import { Plus, Search, ShieldCheck, ArrowRight, RefreshCw, LayoutGrid, List } from 'lucide-react';
import { api } from '../api';
import { fuzzyMatchCandidates } from '../fuzzy';

export default function RuleSetsPage({ navigate }) {
  const [ruleSets, setRuleSets] = React.useState([]);
  const [templates, setTemplates] = React.useState([]);
  const [tenants, setTenants] = React.useState([]);
  const [health, setHealth] = React.useState(null);
  const [search, setSearch] = React.useState('');
  const [tenantFilter, setTenantFilter] = React.useState('');
  const [viewMode, setViewMode] = React.useState('matrix'); // matrix | list
  const [onlyWithRuleSet, setOnlyWithRuleSet] = React.useState(true);
  const [loading, setLoading] = React.useState(true);
  const [error, setError] = React.useState(null);
  const [creating, setCreating] = React.useState(false);
  const [form, setForm] = React.useState({
    name: '',
    description: '',
    tenantId: '',
    templateId: '',
    fourEyes: false
  });

  const load = React.useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const [rs, tpls, tns, hs] = await Promise.all([
        api.get('/rule-sets'),
        api.get('/templates'),
        api.get('/tenants'),
        api.get('/health-summary').catch(() => null)
      ]);
      setRuleSets(rs || []);
      setTemplates(tpls || []);
      setTenants(tns || []);
      setHealth(hs);
      setForm((prev) => ({
        ...prev,
        tenantId: prev.tenantId || (tns?.[0]?.key ?? ''),
        templateId: prev.templateId || (tpls?.[0]?.id ? String(tpls[0].id) : '')
      }));
    } catch (e) {
      setError(e.message);
    } finally {
      setLoading(false);
    }
  }, []);

  React.useEffect(() => { load(); }, [load]);

  const filteredRuleSets = React.useMemo(() => {
    const q = search.trim();
    const out = [];
    for (const rs of ruleSets) {
      if (tenantFilter && rs.tenantId !== tenantFilter) continue;
      if (!q) {
        out.push({ rs, score: 100 });
        continue;
      }
      const m = fuzzyMatchCandidates(q, [
        { field: 'name', text: rs.name },
        { field: 'tenant', text: rs.tenantName },
        { field: 'tenantKey', text: rs.tenantId },
        { field: 'template', text: rs.templateName },
        { field: 'desc', text: rs.description }
      ]);
      if (m) out.push({ rs, score: m.score });
    }
    if (q) out.sort((a, b) => b.score - a.score);
    return out.map((x) => x.rs);
  }, [ruleSets, search, tenantFilter]);

  const matrixIndex = React.useMemo(() => {
    const byTenant = new Map();
    for (const rs of ruleSets) {
      if (!byTenant.has(rs.tenantId)) byTenant.set(rs.tenantId, new Map());
      const byTpl = byTenant.get(rs.tenantId);
      if (!byTpl.has(rs.templateId)) byTpl.set(rs.templateId, []);
      byTpl.get(rs.templateId).push(rs);
    }
    return byTenant;
  }, [ruleSets]);

  const visibleMatrixTenants = React.useMemo(() => {
    const q = search.trim();
    return tenants.filter((t) => {
      if (tenantFilter && t.key !== tenantFilter) return false;
      const tenantMap = matrixIndex.get(t.key);
      const hasAny = Boolean(tenantMap && tenantMap.size > 0);
      if (onlyWithRuleSet && !hasAny && ruleSets.length > 0) return false;
      if (!q) return true;
      const cands = [
        { field: 'tenant', text: t.name },
        { field: 'key', text: t.key }
      ];
      if (tenantMap) {
        for (const list of tenantMap.values()) {
          list.forEach((rs) => cands.push({ field: 'ruleSet', text: rs.name }));
        }
      }
      return Boolean(fuzzyMatchCandidates(q, cands));
    });
  }, [tenants, tenantFilter, matrixIndex, onlyWithRuleSet, ruleSets.length, search]);

  const openCreateModal = (presetTenantId, presetTemplateId) => {
    setForm((prev) => ({
      ...prev,
      name: '',
      description: '',
      tenantId: presetTenantId || prev.tenantId || (tenants[0]?.key ?? ''),
      templateId: presetTemplateId ? String(presetTemplateId) : (prev.templateId || (templates[0]?.id ? String(templates[0].id) : '')),
      fourEyes: false
    }));
    setCreating(true);
  };

  const submitCreate = async (e) => {
    e.preventDefault();
    setError(null);
    try {
      const created = await api.post('/rule-sets', {
        name: form.name,
        description: form.description,
        tenantId: form.tenantId,
        templateId: Number(form.templateId),
        fourEyes: form.fourEyes
      });
      setCreating(false);
      navigate(`/rule-manager/rule-sets/${created.id}`);
    } catch (err) {
      setError(err.message);
    }
  };

  const renderStatusLine = (rs) => {
    const parts = [];
    if (rs.activeVersion) parts.push(`active v${rs.activeVersion}`);
    else parts.push('not active yet');
    if (rs.draftId) parts.push('draft open');
    if (rs.pendingReviewCount > 0) parts.push(`${rs.pendingReviewCount} waiting for approval`);
    return parts.join(' · ');
  };

  return (
    <div className="rm-shell">
      <header className="rm-topbar" style={{ paddingBottom: 10 }}>
        <div className="rm-topbar__row">
          <span className="rm-crumb">Rule Manager /</span>
          <h1 className="rm-topbar__title">Rule sets</h1>
          <span className="rm-topbar__meta">
            {ruleSets.length} rule set{ruleSets.length === 1 ? '' : 's'} · {tenants.length} tenant{tenants.length === 1 ? '' : 's'} · {templates.length} template{templates.length === 1 ? '' : 's'}
          </span>
          <div style={{ flex: '1 1 auto' }} />
          <button type="button" className="rm-btn" onClick={load} title="Refresh">
            <RefreshCw size={13} /> Refresh
          </button>
          <button type="button" className="rm-btn" onClick={() => navigate('/rule-manager/templates')}>
            Templates
          </button>
          <button type="button" className="rm-btn" onClick={() => navigate('/rule-manager/lists')}>
            Lists
          </button>
          <button type="button" className="rm-btn rm-btn--primary" onClick={() => openCreateModal()} disabled={templates.length === 0}>
            <Plus size={14} /> Add rule set
          </button>
        </div>
      </header>

      <div className="rm-main" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
        {error && <div className="rm-alert rm-alert--error">{error}</div>}

        {health && health.totalRuleSets > 0 && (
          <div className="rm-kpi-strip">
            <div className="rm-kpi-cell">
              <div className="rm-lbl">Active rules</div>
              <div className="rm-kpi-cell__val">{health.totalActiveRules}</div>
            </div>
            <div className="rm-kpi-cell">
              <div className="rm-lbl">Pending 4-eyes approvals</div>
              <div className="rm-kpi-cell__val" style={{ color: health.pendingApprovalsCount > 0 ? 'var(--cs-warn-ink)' : 'var(--cs-ok-ink)' }}>
                {health.pendingApprovalsCount}
              </div>
            </div>
            <div className="rm-kpi-cell">
              <div className="rm-lbl">Open drafts / shadow</div>
              <div className="rm-kpi-cell__val" style={{ fontSize: 15 }}>
                {health.openDraftsCount} draft{health.openDraftsCount === 1 ? '' : 's'} · {health.shadowRulesCount} shadow
              </div>
            </div>
            <div className="rm-kpi-cell">
              <div className="rm-lbl">Expiring / expired rules</div>
              <div
                className="rm-kpi-cell__val"
                style={{
                  fontSize: 15,
                  color: health.expiredRulesCount > 0
                    ? 'var(--cs-danger-ink)'
                    : health.expiringSoonRulesCount > 0
                      ? 'var(--cs-warn-ink)'
                      : 'var(--cs-ok-ink)'
                }}
              >
                {health.expiredRulesCount} expired · {health.expiringSoonRulesCount} due &le;7d
              </div>
            </div>
          </div>
        )}

        {!loading && templates.length === 0 && (
          <div className="rm-alert rm-alert--warn">
            No templates defined yet. Create a template with input and output variables first.{' '}
            <button type="button" className="rm-btn rm-btn--xs" style={{ marginLeft: 8 }} onClick={() => navigate('/rule-manager/templates')}>
              Open Templates
            </button>
          </div>
        )}

        <section className="rm-panel">
          <div className="rm-panel__head" style={{ padding: '10px 12px', gap: 10 }}>
            <div style={{ position: 'relative', flex: '1 1 240px', maxWidth: 380 }}>
              <Search size={13} style={{ position: 'absolute', left: 8, top: 8, color: 'var(--cs-muted)' }} />
              <input
                type="search"
                className="rm-input"
                style={{ paddingLeft: 26 }}
                placeholder="Search tenant, rule set, or template…"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
              />
            </div>

            <select className="rm-select" style={{ width: 200 }} value={tenantFilter} onChange={(e) => setTenantFilter(e.target.value)}>
              <option value="">All visible tenants ({tenants.length})</option>
              {tenants.map((t) => (
                <option key={t.key} value={t.key}>{t.name} ({t.key})</option>
              ))}
            </select>

            {viewMode === 'matrix' && (
              <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--cs-muted)', cursor: 'pointer' }}>
                <input type="checkbox" checked={onlyWithRuleSet}
                  onChange={(e) => setOnlyWithRuleSet(e.target.checked)} />
                Only tenants with a rule set
              </label>
            )}

            <div style={{ flex: '1 1 auto' }} />
            <span style={{ fontSize: 12, color: 'var(--cs-muted)', fontVariantNumeric: 'tabular-nums' }}>
              {viewMode === 'matrix'
                ? `${visibleMatrixTenants.length} of ${tenants.length} tenants`
                : `${filteredRuleSets.length} of ${ruleSets.length} rule sets`}
            </span>
            <div className="rm-seg" role="group" aria-label="View mode">
              <button type="button" aria-pressed={String(viewMode === 'matrix')} onClick={() => setViewMode('matrix')}>
                <LayoutGrid size={12} /> Matrix
              </button>
              <button type="button" aria-pressed={String(viewMode === 'list')} onClick={() => setViewMode('list')}>
                <List size={12} /> List
              </button>
            </div>
          </div>

          {viewMode === 'matrix' ? (
            <div style={{ overflowX: 'auto' }}>
              <table className="rm-table">
                <thead>
                  <tr>
                    <th style={{ minWidth: 200 }}>Tenant</th>
                    {templates.map((tpl) => (
                      <th key={tpl.id} style={{ minWidth: 210 }}>
                        <div>{tpl.name}</div>
                        <div className="rm-mono" style={{ fontSize: 10, fontWeight: 400, textTransform: 'none', color: 'var(--cs-muted)' }}>
                          {tpl.techName}{tpl.purpose ? ` · ${tpl.purpose}` : ''}
                        </div>
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {loading && (
                    <tr><td colSpan={templates.length + 1} style={{ textAlign: 'center', padding: 24 }}>Loading rule sets…</td></tr>
                  )}
                  {!loading && visibleMatrixTenants.length === 0 && (
                    <tr>
                      <td colSpan={templates.length + 1} style={{ textAlign: 'center', padding: 24, color: 'var(--cs-muted)' }}>
                        No matching tenants. Uncheck &ldquo;Only tenants with a rule set&rdquo; to add a rule set for any tenant.
                      </td>
                    </tr>
                  )}
                  {visibleMatrixTenants.map((tenant) => {
                    const byTpl = matrixIndex.get(tenant.key);
                    return (
                      <tr key={tenant.key}>
                        <td>
                          <div style={{ fontWeight: 600 }}>{tenant.name}</div>
                          <div className="rm-mono" style={{ fontSize: 11, color: 'var(--cs-muted)' }}>{tenant.key}</div>
                        </td>
                        {templates.map((tpl) => {
                          const items = byTpl?.get(tpl.id) || [];
                          if (items.length === 0) {
                            return (
                              <td key={tpl.id} style={{ color: 'var(--cs-muted)' }}>
                                <button
                                  type="button"
                                  className="rm-btn rm-btn--xs"
                                  style={{ opacity: 0.7 }}
                                  title={`Create ${tpl.name} rule set for ${tenant.name}`}
                                  onClick={() => openCreateModal(tenant.key, tpl.id)}
                                >
                                  + Add
                                </button>
                              </td>
                            );
                          }
                          return (
                            <td key={tpl.id}>
                              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                                {items.map((rs) => (
                                  <div key={rs.id} style={{ cursor: 'pointer' }}
                                    onClick={() => navigate(`/rule-manager/rule-sets/${rs.id}`)}>
                                    <div style={{ color: 'var(--cs-accent)', fontWeight: 600, display: 'flex', alignItems: 'center', gap: 5 }}>
                                      {rs.name}
                                      {rs.fourEyes && <ShieldCheck size={12} title="Four-eyes approval enabled" />}
                                    </div>
                                    <div style={{ fontSize: 11, color: rs.pendingReviewCount > 0 ? 'var(--cs-warn-ink)' : 'var(--cs-muted)' }}>
                                      {renderStatusLine(rs)}
                                    </div>
                                  </div>
                                ))}
                              </div>
                            </td>
                          );
                        })}
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          ) : (
            <div style={{ overflowX: 'auto' }}>
              <table className="rm-table">
                <thead>
                  <tr>
                    <th>Rule set</th>
                    <th>Tenant</th>
                    <th>Template</th>
                    <th>Active version</th>
                    <th>Draft / review</th>
                    <th>Governance</th>
                    <th />
                  </tr>
                </thead>
                <tbody>
                  {loading && (
                    <tr><td colSpan={7} style={{ textAlign: 'center', padding: 24 }}>Loading rule sets…</td></tr>
                  )}
                  {!loading && filteredRuleSets.length === 0 && (
                    <tr><td colSpan={7} style={{ textAlign: 'center', padding: 24, color: 'var(--cs-muted)' }}>No rule sets found.</td></tr>
                  )}
                  {filteredRuleSets.map((rs) => (
                    <tr key={rs.id} style={{ cursor: 'pointer' }} onClick={() => navigate(`/rule-manager/rule-sets/${rs.id}`)}>
                      <td>
                        <div style={{ fontWeight: 600 }}>{rs.name}</div>
                        {rs.description && <div style={{ fontSize: 12, color: 'var(--cs-muted)' }}>{rs.description}</div>}
                      </td>
                      <td><span className="rm-badge">{rs.tenantName || rs.tenantId}</span></td>
                      <td>{rs.templateName}</td>
                      <td>
                        {rs.activeVersion
                          ? <span className="rm-badge rm-badge--ok">v{rs.activeVersion} · {rs.activeRuleCount} rules</span>
                          : <span className="rm-badge">Not published</span>}
                      </td>
                      <td>
                        <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                          {rs.draftId && <span className="rm-badge rm-badge--accent">Draft ({rs.draftRuleCount})</span>}
                          {rs.pendingReviewCount > 0 && (
                            <span className="rm-badge rm-badge--warn">{rs.pendingReviewCount} pending review</span>
                          )}
                          {!rs.draftId && !rs.pendingReviewCount && <span style={{ color: 'var(--cs-muted)' }}>—</span>}
                        </div>
                      </td>
                      <td>
                        {rs.fourEyes
                          ? <span className="rm-badge rm-badge--accent"><ShieldCheck size={11} /> Four-eyes</span>
                          : <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>Direct</span>}
                      </td>
                      <td style={{ textAlign: 'right' }}>
                        <button type="button" className="rm-btn rm-btn--xs" onClick={(e) => { e.stopPropagation(); navigate(`/rule-manager/rule-sets/${rs.id}`); }}>
                          Open <ArrowRight size={12} />
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>
      </div>

      {creating && (
        <div className="rm-modal-backdrop" onClick={() => setCreating(false)}>
          <div className="rm-modal" onClick={(e) => e.stopPropagation()}>
            <h2 style={{ margin: '0 0 12px', fontSize: 16 }}>Create Rule Set</h2>
            <form onSubmit={submitCreate} className="rm-grid">
              <div>
                <label className="rm-label">Name *</label>
                <input className="rm-input" required value={form.name}
                  onChange={(e) => setForm({ ...form, name: e.target.value })}
                  placeholder="e.g. Screening Rules" />
              </div>
              <div>
                <label className="rm-label">Description</label>
                <input className="rm-input" value={form.description}
                  onChange={(e) => setForm({ ...form, description: e.target.value })}
                  placeholder="Short operational summary" />
              </div>
              <div className="rm-grid rm-grid--2">
                <div>
                  <label className="rm-label">Tenant *</label>
                  <select className="rm-select" required value={form.tenantId}
                    onChange={(e) => setForm({ ...form, tenantId: e.target.value })}>
                    <option value="">Select tenant…</option>
                    {tenants.map((t) => (
                      <option key={t.key} value={t.key}>{t.name} ({t.key})</option>
                    ))}
                  </select>
                </div>
                <div>
                  <label className="rm-label">Template *</label>
                  <select className="rm-select" required value={form.templateId}
                    onChange={(e) => setForm({ ...form, templateId: e.target.value })}>
                    <option value="">Select template…</option>
                    {templates.map((t) => (
                      <option key={t.id} value={t.id}>{t.name} ({t.curatedCount}/{t.variableCount} vars)</option>
                    ))}
                  </select>
                </div>
              </div>
              <label style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 13 }}>
                <input type="checkbox" checked={form.fourEyes}
                  onChange={(e) => setForm({ ...form, fourEyes: e.target.checked })} />
                Require four-eyes approval (a second reviewer must activate published versions)
              </label>
              <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 8 }}>
                <button type="button" className="rm-btn" onClick={() => setCreating(false)}>Cancel</button>
                <button type="submit" className="rm-btn rm-btn--primary">Create</button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
}
