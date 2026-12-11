import React from 'react';
import { Plus, RefreshCw, Trash2, Search, Shield, AlertTriangle, Pencil, Database, Upload, Save } from 'lucide-react';
import { api, platformApi, splitLines } from '../api';
import { fuzzyMatchCandidates } from '../fuzzy';
import { parseSchemaInput } from '../schemaParser';
import OutputsTab from './OutputsTab';

const VIS_BADGE = {
  GLOBAL: { cls: 'rm-badge--ok', label: 'GLOBAL' },
  RESTRICTED: { cls: 'rm-badge--accent', label: 'RESTRICTED' },
  HIDDEN: { cls: '', label: 'HIDDEN' }
};

export default function TemplatesPage() {
  const initialParams = React.useMemo(() => {
    try {
      const sp = new URLSearchParams(window.location.search);
      return {
        templateId: sp.get('templateId') ? Number(sp.get('templateId')) : null,
        tab: sp.get('tab') || null
      };
    } catch {
      return { templateId: null, tab: null };
    }
  }, []);

  const [templates, setTemplates] = React.useState([]);
  const [tenants, setTenants] = React.useState([]);
  const [selected, setSelected] = React.useState(null);
  const [subTab, setSubTab] = React.useState(
    initialParams.tab && ['catalogue', 'packs', 'outputs', 'preview'].includes(initialParams.tab)
      ? initialParams.tab
      : 'catalogue'
  ); // catalogue | packs | outputs | preview

  // Filters & bulk selection for 2,000+ variable catalogues
  const [search, setSearch] = React.useState('');
  const [visFilter, setVisFilter] = React.useState('ALL'); // ALL | HIDDEN | GLOBAL | RESTRICTED | DEPRECATED
  const [checkedIds, setCheckedIds] = React.useState(() => new Set());
  const [bulkCategory, setBulkCategory] = React.useState('');
  const [bulkTenant, setBulkTenant] = React.useState('');
  const [bulkPackId, setBulkPackId] = React.useState('');

  // Tenant preview & impact check
  const [previewTenant, setPreviewTenant] = React.useState('');
  const [previewData, setPreviewData] = React.useState(null);
  const [usageModal, setUsageModal] = React.useState(null);
  const [tenantModalVar, setTenantModalVar] = React.useState(null);

  // Modals
  const [creating, setCreating] = React.useState(false);
  const [addingVar, setAddingVar] = React.useState(false);
  const [editingVar, setEditingVar] = React.useState(null); // { techName, name, description, category, unit, ioType, valueType, visibility, optionsText, usage }
  const [sqlModal, setSqlModal] = React.useState(null); // { datasourceKey, columnDsId, eventDsId, eventTable, eventIdColumn, eventTimeColumn, columnQuery, eventQuery, eventByIdQuery, paramRows, syncTenantId }
  const [dsInfo, setDsInfo] = React.useState({ moduleNeeds: [], capiscoSources: [], capiscoBindings: [], adminEditable: false });
  const [importModal, setImportModal] = React.useState(null); // { rawText, overrides: {} }
  const [creatingPack, setCreatingPack] = React.useState(false);
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState(null);
  const [msg, setMsg] = React.useState(null);

  const [tplForm, setTplForm] = React.useState({
    name: '', techName: '', purpose: '', description: '',
    eventTable: '', eventIdColumn: '', eventTimeColumn: '', columnQuery: ''
  });

  const [varForm, setVarForm] = React.useState({
    techName: '', name: '', description: '', category: '', unit: '',
    ioType: 'INPUT', valueType: 'TEXT', visibility: 'GLOBAL',
    optionsText: 'ALLOW=Allow\nREVIEW=Review\nBLOCK=Block'
  });

  const [packForm, setPackForm] = React.useState({ name: '', description: '' });

  const openTemplate = React.useCallback(async (id) => {
    setError(null);
    setMsg(null);
    setCheckedIds(new Set());
    try {
      const full = await api.get(`/templates/${id}`);
      setSelected(full);
    } catch (e) {
      setError(e.message);
    }
  }, []);

  const load = React.useCallback(async () => {
    try {
      const [list, tns] = await Promise.all([api.get('/templates'), api.get('/tenants')]);
      const nextList = list || [];
      setTemplates(nextList);
      setTenants(tns || []);
      if (tns?.length && !previewTenant) setPreviewTenant(tns[0].key);
      if (nextList.length > 0) {
        setSelected((prev) => {
          if (prev && nextList.some((x) => x.id === prev.id)) return prev;
          const requested = initialParams.templateId && nextList.find((x) => x.id === initialParams.templateId);
          openTemplate((requested || nextList[0]).id);
          return prev;
        });
      }
    } catch (e) {
      setError(e.message);
    }
  }, [previewTenant, openTemplate]);

  React.useEffect(() => { load(); }, [load]);

  React.useEffect(() => {
    if (subTab === 'preview' && selected && previewTenant) {
      api.get(`/templates/${selected.id}/preview?tenantId=${encodeURIComponent(previewTenant)}`)
        .then(setPreviewData)
        .catch((e) => setError(e.message));
    }
  }, [subTab, selected, previewTenant]);

  const packs = selected?.fieldPacks || [];
  const allVars = selected?.variables || [];

  const packNameById = React.useMemo(() => {
    const m = {};
    for (const p of packs) m[p.id] = p.name;
    return m;
  }, [packs]);

  const visCounts = React.useMemo(() => {
    const c = { ALL: allVars.length, HIDDEN: 0, GLOBAL: 0, RESTRICTED: 0, DEPRECATED: 0 };
    for (const v of allVars) {
      if (v.visibility === 'HIDDEN') c.HIDDEN++;
      else if (v.visibility === 'GLOBAL') c.GLOBAL++;
      else if (v.visibility === 'RESTRICTED') c.RESTRICTED++;
      if (v.deprecated) c.DEPRECATED++;
    }
    return c;
  }, [allVars]);

  const filteredVars = React.useMemo(() => {
    const q = search.trim();
    const out = [];
    for (const v of allVars) {
      if (visFilter === 'DEPRECATED') {
        if (!v.deprecated) continue;
      } else if (visFilter !== 'ALL' && v.visibility !== visFilter) {
        continue;
      }
      if (!q) {
        out.push({ v, score: 100 });
        continue;
      }
      const m = fuzzyMatchCandidates(q, [
        { field: 'techName', text: v.techName },
        { field: 'name', text: v.name },
        { field: 'category', text: v.category },
        { field: 'description', text: v.description },
        ...(v.sampleValues || []).map((s) => ({ field: 'sample', text: s }))
      ]);
      if (m) out.push({ v, score: m.score });
    }
    if (q) out.sort((a, b) => b.score - a.score);
    return out;
  }, [allVars, search, visFilter]);

  const tenantMatrix = React.useMemo(() => {
    const globalCount = allVars.filter((v) => v.visibility === 'GLOBAL').length;
    const shownPacks = packs.slice(0, 3);
    return {
      shownPacks,
      rows: tenants.map((t) => {
        const packIdsForTenant = new Set(
          packs.filter((p) => (p.tenantIds || []).includes(t.key)).map((p) => p.id)
        );
        let singleCount = 0;
        let visibleTotal = globalCount;
        for (const v of allVars) {
          if (v.visibility !== 'RESTRICTED') continue;
          const direct = (v.entitledTenants || []).includes(t.key);
          const viaPack = (v.fieldPackIds || []).some((pid) => packIdsForTenant.has(pid));
          if (direct && !viaPack) singleCount++;
          if (direct || viaPack) visibleTotal++;
        }
        return {
          tenant: t,
          hasGlobal: globalCount > 0,
          packFlags: shownPacks.map((p) => packIdsForTenant.has(p.id)),
          singleCount,
          visibleTotal
        };
      })
    };
  }, [allVars, packs, tenants]);

  const toggleCheck = (id) => {
    setCheckedIds((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };

  const toggleSelectAllFiltered = () => {
    if (checkedIds.size === filteredVars.length && filteredVars.length > 0) {
      setCheckedIds(new Set());
    } else {
      setCheckedIds(new Set(filteredVars.map((x) => x.v.id)));
    }
  };

  const runBulk = async (payload, label) => {
    if (!selected || checkedIds.size === 0) return;
    setError(null);
    setMsg(null);
    try {
      const res = await api.post(`/templates/${selected.id}/variables/bulk`, {
        variableIds: Array.from(checkedIds),
        ...payload
      });
      setSelected(res.template);
      setCheckedIds(new Set());
      setMsg(`${label} applied to ${res.updatedCount} variable(s).`);
      await load();
    } catch (e) {
      setError(e.message);
    }
  };

  const createTemplate = async (e) => {
    e.preventDefault();
    setError(null);
    try {
      const created = await api.post('/templates', {
        ...tplForm,
        variables: [
          {
            techName: 'DECISION',
            name: 'Decision',
            description: 'Default output action',
            category: 'Decision',
            ioType: 'OUTPUT',
            valueType: 'OPTION',
            visibility: 'GLOBAL',
            outputRole: 'DECISION',
            required: true,
            options: [
              { techValue: 'ALLOW', label: 'Allow', meaning: 'PASS' },
              { techValue: 'REVIEW', label: 'Review', meaning: 'CHECK' },
              { techValue: 'BLOCK', label: 'Block', meaning: 'STOP' }
            ]
          }
        ]
      });
      setCreating(false);
      setTplForm({ name: '', techName: '', purpose: '', description: '', eventTable: '', eventIdColumn: '', eventTimeColumn: '', columnQuery: '' });
      await load();
      setSelected(created);
    } catch (err) {
      setError(err.message);
    }
  };

  const addVariable = async (e) => {
    e.preventDefault();
    if (!selected) return;
    setError(null);
    try {
      const options = varForm.valueType === 'OPTION'
        ? splitLines(varForm.optionsText).map((line) => {
            const [techValue, label] = line.split('=');
            return { techValue: (techValue || '').trim(), label: (label || techValue || '').trim() };
          })
        : null;
      const updated = await api.post(`/templates/${selected.id}/variables`, {
        techName: varForm.techName,
        name: varForm.name || varForm.techName,
        description: varForm.description,
        category: varForm.category,
        unit: varForm.unit,
        ioType: varForm.ioType,
        valueType: varForm.valueType,
        visibility: varForm.visibility,
        options
      });
      setSelected(updated);
      setAddingVar(false);
      setVarForm({ techName: '', name: '', description: '', category: '', unit: '', ioType: 'INPUT', valueType: 'TEXT', visibility: 'GLOBAL', optionsText: 'ALLOW=Allow\nREVIEW=Review\nBLOCK=Block' });
      await load();
      setMsg('Variable added.');
    } catch (err) {
      setError(err.message);
    }
  };

  const saveVariableTenants = async (techName, tenantIds) => {
    setError(null);
    try {
      const updated = await api.put(`/templates/${selected.id}/variables/${encodeURIComponent(techName)}/tenants`, tenantIds);
      setSelected(updated);
      setTenantModalVar(null);
      setMsg(`Updated tenant access for ${techName}.`);
    } catch (e) {
      setError(e.message);
    }
  };

  const checkUsage = async (techName) => {
    try {
      const res = await api.get(`/templates/${selected.id}/variables/${encodeURIComponent(techName)}/usage`);
      setUsageModal(res);
    } catch (e) {
      setError(e.message);
    }
  };

  const createPack = async (e) => {
    e.preventDefault();
    if (!selected) return;
    setError(null);
    try {
      await api.post(`/templates/${selected.id}/packs`, {
        name: packForm.name,
        description: packForm.description,
        variableIds: Array.from(checkedIds)
      });
      setCreatingPack(false);
      setPackForm({ name: '', description: '' });
      await openTemplate(selected.id);
      await load();
      setMsg('Field pack created.');
    } catch (err) {
      setError(err.message);
    }
  };

  const togglePackTenant = async (pack, tenantKey) => {
    const cur = new Set(pack.tenantIds || []);
    if (cur.has(tenantKey)) cur.delete(tenantKey);
    else cur.add(tenantKey);
    try {
      await api.put(`/templates/${selected.id}/packs/${pack.id}/tenants`, Array.from(cur));
      await openTemplate(selected.id);
    } catch (e) {
      setError(e.message);
    }
  };

  const deletePack = async (packId) => {
    if (!window.confirm('Delete this field pack?')) return;
    await api.del(`/templates/${selected.id}/packs/${packId}`);
    await openTemplate(selected.id);
    await load();
  };

  const deleteVariable = async (techName) => {
    if (!selected || !window.confirm(`Delete variable ${techName}?`)) return;
    try {
      await api.del(`/templates/${selected.id}/variables/${encodeURIComponent(techName)}`);
      await openTemplate(selected.id);
      await load();
    } catch (err) {
      setError(err.message);
    }
  };

  const refreshColumns = async () => {
    if (!selected) return;
    setError(null);
    setBusy(true);
    try {
      const res = await api.post(`/templates/${selected.id}/columns/refresh`, {
        tenantId: previewTenant || null,
        datasourceKey: selected.datasourceKey || null
      });
      await openTemplate(selected.id);
      await load();
      setMsg(`Discovered ${res.columns?.length || 0} column(s) via ${res.datasourceName || 'datasource'} (${res.mode || 'sql'}), added ${res.added} new HIDDEN variable(s).`);
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  const openEditVariable = async (v) => {
    setError(null);
    const optionsText = (v.options || []).map((o) => `${o.techValue}=${o.label || o.techValue}`).join('\n');
    setEditingVar({
      techName: v.techName,
      name: v.name || '',
      description: v.description || '',
      category: v.category || '',
      unit: v.unit || '',
      ioType: v.ioType || 'INPUT',
      valueType: v.valueType || 'TEXT',
      originalValueType: v.valueType || 'TEXT',
      visibility: v.visibility || 'GLOBAL',
      optionsText,
      usage: null
    });
    try {
      const usage = await api.get(`/templates/${selected.id}/variables/${encodeURIComponent(v.techName)}/usage`);
      setEditingVar((prev) => (prev && prev.techName === v.techName ? { ...prev, usage } : prev));
    } catch {
      // non-fatal
    }
  };

  const saveEditedVariable = async (e) => {
    e.preventDefault();
    if (!selected || !editingVar) return;
    setBusy(true);
    setError(null);
    try {
      const options = (editingVar.valueType === 'OPTION' || (editingVar.valueType === 'LIST' && editingVar.optionsText.trim()))
        ? splitLines(editingVar.optionsText).map((line) => {
            const eq = line.indexOf('=');
            const techValue = eq >= 0 ? line.slice(0, eq).trim() : line.trim();
            const label = eq >= 0 ? line.slice(eq + 1).trim() : techValue;
            return { techValue, label: label || techValue };
          }).filter((o) => o.techValue)
        : null;
      const updated = await api.put(`/templates/${selected.id}/variables/${encodeURIComponent(editingVar.techName)}`, {
        techName: editingVar.techName,
        name: editingVar.name || editingVar.techName,
        description: editingVar.description,
        category: editingVar.category,
        unit: editingVar.unit,
        ioType: editingVar.ioType,
        valueType: editingVar.valueType,
        visibility: editingVar.visibility,
        options
      });
      setSelected(updated);
      setEditingVar(null);
      await load();
      setMsg(`Updated variable ${editingVar.techName} (${editingVar.valueType}).`);
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  const openSqlModal = async () => {
    if (!selected) return;
    const qp = selected.queryParams || {};
    const paramRows = Object.entries(qp).map(([key, value]) => ({ key, value: String(value ?? '') }));
    setSqlModal({
      datasourceKey: selected.datasourceKey || 'rule-manager-columns',
      columnDsId: '',
      eventDsId: '',
      eventTable: selected.eventTable || '',
      eventIdColumn: selected.eventIdColumn || '',
      eventTimeColumn: selected.eventTimeColumn || '',
      columnQuery: selected.columnQuery || '',
      eventQuery: selected.eventQuery || '',
      eventByIdQuery: selected.eventByIdQuery || '',
      paramRows: paramRows.length ? paramRows : [{ key: 'limit', value: '50' }],
      syncTenantId: previewTenant || (tenants[0]?.key || '')
    });
    try {
      const moduleNeeds = await api.get('/templates/datasources').catch(() => []);
      let capiscoSources = [];
      let capiscoBindings = [];
      let adminEditable = false;
      try {
        const [srcs, binds] = await Promise.all([
          platformApi.get('/datasources'),
          platformApi.get('/module-datasources')
        ]);
        capiscoSources = Array.isArray(srcs) ? srcs : [];
        capiscoBindings = Array.isArray(binds) ? binds : [];
        adminEditable = true;
      } catch {
        // Non-admin or standalone host: show read-only binding status from moduleNeeds
      }
      setDsInfo({ moduleNeeds: moduleNeeds || [], capiscoSources, capiscoBindings, adminEditable });
      if (adminEditable) {
        const colBind = capiscoBindings.find((b) => b.key === 'rule-manager-columns');
        const evtBind = capiscoBindings.find((b) => b.key === 'rule-manager-events');
        setSqlModal((prev) => prev ? ({
          ...prev,
          columnDsId: colBind?.dataSourceId ? String(colBind.dataSourceId) : '',
          eventDsId: evtBind?.dataSourceId ? String(evtBind.dataSourceId) : ''
        }) : prev);
      }
    } catch {
      // non-fatal
    }
  };

  const saveSqlSource = async (andSync) => {
    if (!selected || !sqlModal) return;
    setBusy(true);
    setError(null);
    try {
      // Bind selected Capisco datasources if admin picked them
      if (dsInfo.adminEditable) {
        if (sqlModal.columnDsId) {
          await platformApi.put('/module-datasources/rule-manager-columns', { dataSourceId: Number(sqlModal.columnDsId) });
        }
        if (sqlModal.eventDsId) {
          await platformApi.put('/module-datasources/rule-manager-events', { dataSourceId: Number(sqlModal.eventDsId) });
        }
      }
      const queryParams = {};
      for (const r of (sqlModal.paramRows || [])) {
        if (r.key && r.key.trim()) queryParams[r.key.trim()] = r.value ?? '';
      }
      const updated = await api.put(`/templates/${selected.id}`, {
        name: selected.name,
        purpose: selected.purpose,
        description: selected.description,
        datasourceKey: sqlModal.datasourceKey || 'rule-manager-columns',
        eventTable: sqlModal.eventTable,
        eventIdColumn: sqlModal.eventIdColumn,
        eventTimeColumn: sqlModal.eventTimeColumn,
        columnQuery: sqlModal.columnQuery,
        eventQuery: sqlModal.eventQuery,
        eventByIdQuery: sqlModal.eventByIdQuery,
        queryParams
      });
      setSelected(updated);
      if (andSync && sqlModal.columnQuery.trim()) {
        const res = await api.post(`/templates/${selected.id}/columns/refresh`, {
          tenantId: sqlModal.syncTenantId || null,
          params: queryParams,
          datasourceKey: sqlModal.datasourceKey || null
        });
        await openTemplate(selected.id);
        setMsg(`Saved SQL source & discovered ${res.columns?.length || 0} column(s) via ${res.datasourceName || 'datasource'} (${res.added} new HIDDEN).`);
      } else {
        setMsg('Saved datasource, multi-tenant SQL queries, and parameters.');
      }
      setSqlModal(null);
      await load();
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  const parsedSchema = React.useMemo(
    () => (importModal ? parseSchemaInput(importModal.rawText) : { format: 'empty', columns: [] }),
    [importModal?.rawText]
  );

  const existingTechSet = React.useMemo(
    () => new Set(allVars.map((v) => String(v.techName || '').toUpperCase())),
    [allVars]
  );

  const runSchemaImport = async () => {
    if (!selected || !importModal) return;
    const toImport = parsedSchema.columns
      .filter((c) => !existingTechSet.has(c.techName.toUpperCase()))
      .map((c) => ({
        ...c,
        valueType: importModal.overrides?.[c.techName] || c.valueType
      }));
    if (!toImport.length) return;
    setBusy(true);
    setError(null);
    try {
      const res = await api.post(`/templates/${selected.id}/variables/import`, toImport);
      setSelected(res.template);
      setImportModal(null);
      await load();
      setMsg(`Imported ${res.added} new HIDDEN column(s) from ${parsedSchema.format}` + (res.skipped ? ` (${res.skipped} already existed).` : '.'));
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  const outputCount = allVars.filter((v) => v.ioType === 'OUTPUT').length;
  const previewTenantName = tenants.find((t) => t.key === previewTenant)?.name || previewTenant || 'tenant';

  return (
    <div className="rm-shell">
      {/* Flush Foundry Top Header + Attached Underline Tabs */}
      <header className="rm-topbar">
        <div className="rm-topbar__row">
          <span className="rm-crumb">Rule Manager / Templates /</span>
          {templates.length > 0 ? (
            <select
              className="rm-select"
              style={{ width: 'auto', minWidth: 200, fontWeight: 600, fontSize: 14, height: 30 }}
              value={selected?.id || ''}
              onChange={(e) => openTemplate(Number(e.target.value))}
              aria-label="Select template"
            >
              {templates.map((t) => (
                <option key={t.id} value={t.id}>{t.name}</option>
              ))}
            </select>
          ) : (
            <h1 className="rm-topbar__title">Templates</h1>
          )}
          {selected && (
            <>
              <span className="rm-badge">{selected.variableCount} SOURCE COLUMNS</span>
              <span className="rm-topbar__meta">
                {selected.curatedCount} curated · {selected.hiddenCount} hidden
              </span>
            </>
          )}
          <div style={{ flex: '1 1 auto' }} />
          {selected && (
            <>
              <button type="button" className="rm-btn rm-btn--sm" onClick={openSqlModal} title="Configure Capisco datasource and multi-tenant SQL queries">
                <Database size={12} /> SQL source
              </button>
              {selected.columnQuery && (
                <button type="button" className="rm-btn rm-btn--sm" disabled={busy} onClick={refreshColumns}>
                  <RefreshCw size={12} /> Sync
                </button>
              )}
              <button type="button" className="rm-btn rm-btn--sm" onClick={() => setImportModal({ rawText: '', overrides: {} })} title="Import columns from SQL DDL, CSV header, or JSON sample">
                <Upload size={12} /> Import
              </button>
              <button type="button" className="rm-btn rm-btn--sm" onClick={() => setAddingVar(true)}>
                <Plus size={12} /> Variable
              </button>
            </>
          )}
          <button type="button" className="rm-btn rm-btn--sm" onClick={() => setCreating(true)}>
            New template
          </button>
          {selected && tenants.length > 0 && (
            <button
              type="button"
              className="rm-btn rm-btn--sm rm-btn--primary"
              onClick={() => setSubTab('preview')}
            >
              Preview as {previewTenantName}
            </button>
          )}
        </div>

        {selected && (
          <nav className="rm-tabs" aria-label="Template sections">
            <button type="button" className={`rm-tab ${subTab === 'catalogue' ? 'rm-tab--active' : ''}`} onClick={() => setSubTab('catalogue')}>
              Field catalogue
            </button>
            <button type="button" className={`rm-tab ${subTab === 'packs' ? 'rm-tab--active' : ''}`} onClick={() => setSubTab('packs')}>
              Field packs ({packs.length})
            </button>
            <button type="button" className={`rm-tab ${subTab === 'outputs' ? 'rm-tab--active' : ''}`} onClick={() => setSubTab('outputs')}>
              Outputs &amp; actions ({outputCount})
            </button>
            <button type="button" className={`rm-tab ${subTab === 'preview' ? 'rm-tab--active' : ''}`} onClick={() => setSubTab('preview')}>
              Preview as tenant
            </button>
          </nav>
        )}
      </header>

      <div className="rm-main">
        {error && <div className="rm-alert rm-alert--error">{error}</div>}
        {msg && <div className="rm-alert rm-alert--ok">{msg}</div>}

        {!selected ? (
          <div className="rm-panel" style={{ padding: 36, textAlign: 'center', color: 'var(--cs-muted)' }}>
            No templates yet. Click <strong>New template</strong> to define a variable catalogue.
          </div>
        ) : (
          <>
            {/* SCREEN 5: FIELD CATALOGUE (Foundry 2-column Expert grid) */}
            {subTab === 'catalogue' && (
              <div className="rm-expert-grid">
                <section className="rm-panel" aria-label="Fields">
                  {/* Visibility segmented filter + Search bar */}
                  <div className="rm-panel__head" style={{ padding: '10px 12px', gap: 8 }}>
                    <div className="rm-seg" role="group" aria-label="Visibility filter">
                      {[
                        ['ALL', 'All', visCounts.ALL],
                        ['HIDDEN', 'Hidden', visCounts.HIDDEN],
                        ['GLOBAL', 'Global', visCounts.GLOBAL],
                        ['RESTRICTED', 'Restricted', visCounts.RESTRICTED],
                        ['DEPRECATED', 'Deprecated', visCounts.DEPRECATED]
                      ].map(([k, lbl, n]) => (
                        <button
                          key={k}
                          type="button"
                          aria-pressed={String(visFilter === k)}
                          onClick={() => setVisFilter(k)}
                        >
                          {lbl} <span style={{ fontVariantNumeric: 'tabular-nums', opacity: 0.72, marginLeft: 3 }}>{n}</span>
                        </button>
                      ))}
                    </div>
                    <div style={{ position: 'relative', flex: '1 1 200px', minWidth: 160 }}>
                      <Search size={13} style={{ position: 'absolute', left: 8, top: 8, color: 'var(--cs-muted)' }} />
                      <input
                        type="search"
                        className="rm-input"
                        style={{ paddingLeft: 26 }}
                        placeholder={`Search ${allVars.length} columns, labels, categories, samples`}
                        value={search}
                        onChange={(e) => setSearch(e.target.value)}
                      />
                    </div>
                  </div>

                  {/* Inline bulk bar when rows are checked */}
                  {checkedIds.size > 0 && (
                    <div
                      style={{
                        padding: '8px 12px',
                        borderBottom: '1px solid var(--cs-border)',
                        background: 'var(--cs-accent-soft)',
                        display: 'flex',
                        flexWrap: 'wrap',
                        gap: 6,
                        alignItems: 'center'
                      }}
                    >
                      <strong style={{ fontSize: 12 }}>{checkedIds.size} selected</strong>
                      <button type="button" className="rm-btn rm-btn--xs" onClick={() => runBulk({ visibility: 'GLOBAL' }, 'Set Global')}>Make Global</button>
                      <button type="button" className="rm-btn rm-btn--xs" onClick={() => runBulk({ visibility: 'RESTRICTED' }, 'Set Restricted')}>Make Restricted</button>
                      <button type="button" className="rm-btn rm-btn--xs" onClick={() => runBulk({ visibility: 'HIDDEN' }, 'Hide')}>Hide</button>
                      <input className="rm-input" style={{ width: 115, height: 24, fontSize: 12 }} placeholder="Category…"
                        value={bulkCategory} onChange={(e) => setBulkCategory(e.target.value)} />
                      <button type="button" className="rm-btn rm-btn--xs" disabled={!bulkCategory.trim()}
                        onClick={() => runBulk({ category: bulkCategory.trim() }, 'Category')}>Set category</button>
                      {tenants.length > 0 && (
                        <>
                          <select className="rm-select" style={{ width: 125, height: 24, fontSize: 12 }} value={bulkTenant} onChange={(e) => setBulkTenant(e.target.value)}>
                            <option value="">Grant tenant…</option>
                            {tenants.map((t) => <option key={t.key} value={t.key}>{t.name}</option>)}
                          </select>
                          <button type="button" className="rm-btn rm-btn--xs" disabled={!bulkTenant}
                            onClick={() => runBulk({ visibility: 'RESTRICTED', addTenants: [bulkTenant] }, `Grant to ${bulkTenant}`)}>Grant</button>
                        </>
                      )}
                      {packs.length > 0 && (
                        <>
                          <select className="rm-select" style={{ width: 125, height: 24, fontSize: 12 }} value={bulkPackId} onChange={(e) => setBulkPackId(e.target.value)}>
                            <option value="">Add to pack…</option>
                            {packs.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
                          </select>
                          <button type="button" className="rm-btn rm-btn--xs" disabled={!bulkPackId}
                            onClick={() => runBulk({ visibility: 'RESTRICTED', addToPackId: Number(bulkPackId) }, 'Add to pack')}>Add</button>
                        </>
                      )}
                      <button type="button" className="rm-btn rm-btn--xs" onClick={() => runBulk({ deprecated: true }, 'Deprecate')}>Deprecate</button>
                    </div>
                  )}

                  <div style={{ overflowX: 'auto' }}>
                    <table className="rm-table">
                      <thead>
                        <tr>
                          <th style={{ width: 28 }}>
                            <input
                              type="checkbox"
                              aria-label="Select all visible columns"
                              checked={filteredVars.length > 0 && checkedIds.size === filteredVars.length}
                              onChange={toggleSelectAllFiltered}
                            />
                          </th>
                          <th>Source column</th>
                          <th>Business label</th>
                          <th>Category</th>
                          <th>Type</th>
                          <th>Samples</th>
                          <th>Visibility</th>
                          {packs.length > 0 && <th>Packs</th>}
                          <th style={{ width: 108 }} />
                        </tr>
                      </thead>
                      <tbody>
                        {filteredVars.slice(0, 300).map(({ v }) => {
                          const vb = v.deprecated
                            ? { cls: 'rm-badge--warn', label: 'DEPRECATED' }
                            : (VIS_BADGE[v.visibility] || VIS_BADGE.GLOBAL);
                          const checked = checkedIds.has(v.id);
                          const packNames = (v.fieldPackIds || []).map((pid) => packNameById[pid]).filter(Boolean);
                          return (
                            <tr key={v.id} style={checked ? { background: 'var(--cs-accent-soft)' } : undefined}>
                              <td>
                                <input type="checkbox" checked={checked} onChange={() => toggleCheck(v.id)} aria-label={`Select ${v.techName}`} />
                              </td>
                              <td className="rm-mono" style={{ maxWidth: 195, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }} title={v.techName}>{v.techName}</td>
                              <td style={{ fontWeight: 500 }}>{v.name || '–'}</td>
                              <td style={{ color: 'var(--cs-muted)' }}>{v.category || 'Unsorted'}</td>
                              <td>
                                <button
                                  type="button"
                                  onClick={() => openEditVariable(v)}
                                  title="Click to edit variable type, label, category or options"
                                  style={{
                                    fontSize: 10, fontWeight: 600, padding: '1px 5px',
                                    border: '1px solid var(--cs-border-strong)', borderRadius: 2,
                                    color: 'var(--cs-ink)', background: 'var(--cs-surface)', cursor: 'pointer'
                                  }}
                                >
                                  {v.valueType}
                                </button>
                              </td>
                              <td className="rm-mono" style={{ color: 'var(--cs-muted)', maxWidth: 110, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                                {v.sampleValues?.length ? v.sampleValues.slice(0, 3).join(' · ') : '–'}
                              </td>
                              <td>
                                <span className={`rm-badge ${vb.cls}`}>{vb.label}</span>
                              </td>
                              {packs.length > 0 && (
                                <td style={{ color: 'var(--cs-muted)', fontSize: 12 }}>
                                  {packNames.length > 0
                                    ? packNames.join(', ')
                                    : (v.visibility === 'RESTRICTED' && (v.entitledTenants || []).length > 0
                                      ? `${v.entitledTenants.length} tenant(s)`
                                      : '–')}
                                </td>
                              )}
                              <td style={{ textAlign: 'right', whiteSpace: 'nowrap' }}>
                                <div style={{ display: 'inline-flex', gap: 3 }}>
                                  <button type="button" className="rm-btn rm-btn--xs" style={{ padding: '0 5px' }} title="Edit variable (type, label, category, options)"
                                    onClick={() => openEditVariable(v)}>
                                    <Pencil size={11} />
                                  </button>
                                  <button type="button" className="rm-btn rm-btn--xs" style={{ padding: '0 5px' }} title="Direct tenant grants"
                                    onClick={() => setTenantModalVar({ ...v, draftTenants: new Set(v.entitledTenants || []) })}>
                                    <Shield size={11} />
                                  </button>
                                  <button type="button" className="rm-btn rm-btn--xs" style={{ padding: '0 5px' }} title="Check rule usage impact"
                                    onClick={() => checkUsage(v.techName)}>
                                    <AlertTriangle size={11} />
                                  </button>
                                  <button type="button" className="rm-btn rm-btn--xs rm-btn--danger" style={{ padding: '0 5px' }} title="Delete variable"
                                    onClick={() => deleteVariable(v.techName)}>
                                    <Trash2 size={11} />
                                  </button>
                                </div>
                              </td>
                            </tr>
                          );
                        })}
                        {filteredVars.length === 0 && (
                          <tr>
                            <td colSpan={9} style={{ textAlign: 'center', color: 'var(--cs-muted)', padding: 20 }}>
                              No fields match the current filter.
                            </td>
                          </tr>
                        )}
                      </tbody>
                    </table>
                  </div>

                  <div style={{ padding: '8px 12px', fontSize: 12, color: 'var(--cs-muted)', display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                    <span>Showing {Math.min(filteredVars.length, 300)} of {filteredVars.length}</span>
                    <div style={{ flex: '1 1 auto' }} />
                    <span>Hidden by default: new columns never reach business users without a decision.</span>
                  </div>
                </section>

                {/* RIGHT RAIL: Field packs + Release per tenant matrix */}
                <aside style={{ display: 'flex', flexDirection: 'column', gap: 12 }} aria-label="Packs and tenants">
                  <div className="rm-panel">
                    <div className="rm-panel__head">
                      <span className="rm-panel__title">Field packs</span>
                      <div style={{ flex: '1 1 auto' }} />
                      <button type="button" className="rm-btn rm-btn--xs" onClick={() => setCreatingPack(true)}>
                        New pack
                      </button>
                    </div>
                    <div style={{ padding: '8px 12px', borderBottom: '1px solid var(--cs-border)', display: 'flex', flexDirection: 'column', gap: 2 }}>
                      <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                        <strong>Global standard</strong>
                        <span style={{ fontSize: 11, color: 'var(--cs-muted)', fontVariantNumeric: 'tabular-nums' }}>{visCounts.GLOBAL} fields</span>
                      </div>
                      <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>Visibility GLOBAL: every tenant of this template.</span>
                    </div>
                    {packs.map((p) => (
                      <div key={p.id} style={{ padding: '8px 12px', borderBottom: '1px solid var(--cs-border)', display: 'flex', flexDirection: 'column', gap: 2 }}>
                        <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                          <strong>{p.name}</strong>
                          <span style={{ fontSize: 11, color: 'var(--cs-muted)', fontVariantNumeric: 'tabular-nums' }}>{p.variableCount} fields</span>
                        </div>
                        {p.description && <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>{p.description}</span>}
                      </div>
                    ))}
                    {packs.length === 0 && (
                      <div style={{ padding: '10px 12px', fontSize: 12, color: 'var(--cs-muted)' }}>
                        Create packs to grant groups of restricted fields to specific tenants.
                      </div>
                    )}
                  </div>

                  <div className="rm-panel" style={{ overflowX: 'auto' }}>
                    <div className="rm-panel__head">
                      <span className="rm-panel__title">Release per tenant</span>
                    </div>
                    <table className="rm-table" style={{ fontSize: 12 }}>
                      <thead>
                        <tr>
                          <th style={{ padding: '6px 6px' }}>Tenant</th>
                          <th style={{ padding: '6px 5px', textAlign: 'center' }}>Global</th>
                          {tenantMatrix.shownPacks.map((p) => (
                            <th key={p.id} style={{ padding: '6px 5px', textAlign: 'center', maxWidth: 56, overflow: 'hidden', textOverflow: 'ellipsis' }} title={p.name}>
                              {p.name.split(/\s+/)[0]}
                            </th>
                          ))}
                          <th className="num" style={{ padding: '6px 5px' }}>Single</th>
                          <th className="num" style={{ padding: '6px 6px' }}>Total</th>
                        </tr>
                      </thead>
                      <tbody>
                        {tenantMatrix.rows.map((r) => (
                          <tr key={r.tenant.key}>
                            <td style={{ fontWeight: 500 }}>{r.tenant.name}</td>
                            <td style={{ textAlign: 'center' }}>
                              <span className={r.hasGlobal ? 'rm-badge rm-badge--ok' : ''} style={{ minWidth: 22, justifyContent: 'center' }}>
                                {r.hasGlobal ? '✓' : '–'}
                              </span>
                            </td>
                            {tenantMatrix.shownPacks.map((p, idx) => {
                              const on = r.packFlags[idx];
                              return (
                                <td key={p.id} style={{ textAlign: 'center' }}>
                                  <button
                                    type="button"
                                    onClick={() => togglePackTenant(p, r.tenant.key)}
                                    title={`Toggle ${p.name} for ${r.tenant.name}`}
                                    style={{
                                      border: 0,
                                      cursor: 'pointer',
                                      minWidth: 22,
                                      fontSize: 12,
                                      fontWeight: 600,
                                      padding: '1px 5px',
                                      borderRadius: 3,
                                      background: on ? 'var(--cs-ok-soft)' : 'transparent',
                                      color: on ? 'var(--cs-ok-ink)' : 'var(--cs-muted)'
                                    }}
                                  >
                                    {on ? '✓' : '–'}
                                  </button>
                                </td>
                              );
                            })}
                            <td className="num">{r.singleCount}</td>
                            <td className="num" style={{ fontWeight: 600 }}>{r.visibleTotal}</td>
                          </tr>
                        ))}
                        {tenantMatrix.rows.length === 0 && (
                          <tr>
                            <td colSpan={4 + tenantMatrix.shownPacks.length} style={{ textAlign: 'center', color: 'var(--cs-muted)', padding: 14 }}>
                              No tenants configured.
                            </td>
                          </tr>
                        )}
                      </tbody>
                    </table>
                    <div style={{ padding: '8px 12px', fontSize: 12, color: 'var(--cs-muted)' }}>
                      Click any pack cell to release or withdraw it for a tenant.
                    </div>
                  </div>
                </aside>
              </div>
            )}

            {/* FIELD PACKS DETAIL TAB */}
            {subTab === 'packs' && (
              <div className="rm-panel">
                <div className="rm-panel__head">
                  <span className="rm-panel__title">Field packs ({packs.length})</span>
                  <span style={{ fontSize: 12, color: 'var(--cs-muted)' }}>
                    Bundle restricted fields into reusable packs and release them to tenants with one click.
                  </span>
                  <div style={{ flex: '1 1 auto' }} />
                  <button type="button" className="rm-btn rm-btn--primary rm-btn--sm" onClick={() => setCreatingPack(true)}>
                    <Plus size={13} /> New pack
                  </button>
                </div>
                <div className="rm-panel__body">
                  {packs.length === 0 && (
                    <div style={{ padding: 20, textAlign: 'center', color: 'var(--cs-muted)', fontSize: 13 }}>
                      No field packs yet. Create a pack and assign variables from the Field catalogue tab.
                    </div>
                  )}
                  <div className="rm-grid">
                    {packs.map((p) => (
                      <div key={p.id} style={{ border: '1px solid var(--cs-border)', borderRadius: 4, padding: 12, background: 'var(--cs-raised)' }}>
                        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 }}>
                          <div>
                            <strong>{p.name}</strong>{' '}
                            <span className="rm-badge">{p.variableCount} field(s)</span>
                            {p.description && <div style={{ fontSize: 12, color: 'var(--cs-muted)' }}>{p.description}</div>}
                          </div>
                          <button type="button" className="rm-btn rm-btn--xs rm-btn--danger" onClick={() => deletePack(p.id)}>
                            <Trash2 size={12} />
                          </button>
                        </div>
                        <div className="rm-lbl" style={{ marginTop: 8, marginBottom: 6 }}>Assigned tenants</div>
                        <div className="rm-chip-list">
                          {tenants.map((t) => {
                            const active = (p.tenantIds || []).includes(t.key);
                            return (
                              <button key={t.key} type="button"
                                className={`rm-btn rm-btn--xs ${active ? 'rm-btn--primary' : ''}`}
                                onClick={() => togglePackTenant(p, t.key)}>
                                {t.name} ({t.key})
                              </button>
                            );
                          })}
                        </div>
                      </div>
                    ))}
                  </div>
                </div>
              </div>
            )}

            {/* SCREEN 6: OUTPUTS & ACTIONS (Full-width Foundry 3-column layout) */}
            {subTab === 'outputs' && (
              <OutputsTab
                template={selected}
                onTemplateUpdated={(updated) => { setSelected(updated); load(); }}
                onOpenAddOutput={() => {
                  setVarForm((prev) => ({ ...prev, ioType: 'OUTPUT', valueType: 'OPTION' }));
                  setAddingVar(true);
                }}
              />
            )}

            {/* PREVIEW AS TENANT TAB */}
            {subTab === 'preview' && (
              <div className="rm-panel">
                <div className="rm-panel__head">
                  <span className="rm-panel__title">Preview analyst view for tenant</span>
                  <select className="rm-select" style={{ width: 240, height: 28 }} value={previewTenant}
                    onChange={(e) => setPreviewTenant(e.target.value)}>
                    {tenants.map((t) => <option key={t.key} value={t.key}>{t.name} ({t.key})</option>)}
                  </select>
                </div>
                <div className="rm-panel__body">
                  {previewData && (
                    <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
                      <div className="rm-kpi-strip" style={{ gridTemplateColumns: 'repeat(3, minmax(0, 1fr))' }}>
                        <div className="rm-kpi-cell">
                          <div className="rm-lbl">Visible to analyst</div>
                          <div className="rm-kpi-cell__val">{previewData.visibleCount} / {previewData.totalCatalogVariables}</div>
                        </div>
                        <div className="rm-kpi-cell">
                          <div className="rm-lbl">Global standard fields</div>
                          <div className="rm-kpi-cell__val">{previewData.globalCount}</div>
                        </div>
                        <div className="rm-kpi-cell">
                          <div className="rm-lbl">Tenant-entitled fields</div>
                          <div className="rm-kpi-cell__val">{previewData.tenantSpecificCount}</div>
                        </div>
                      </div>
                      <table className="rm-table">
                        <thead>
                          <tr><th>Field</th><th>Category</th><th>Type</th><th>Access source</th></tr>
                        </thead>
                        <tbody>
                          {(previewData.variables || []).map((v) => (
                            <tr key={v.id}>
                              <td><strong>{v.name}</strong> <code className="rm-mono" style={{ color: 'var(--cs-muted)' }}>({v.techName})</code></td>
                              <td>{v.category || 'General'}</td>
                              <td><span className="rm-badge">{v.ioType} · {v.valueType}</span></td>
                              <td><span className="rm-badge rm-badge--accent">{v.grantSource}</span></td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                </div>
              </div>
            )}
          </>
        )}
      </div>

      {/* MODALS */}
      {tenantModalVar && (
        <div className="rm-modal-backdrop" onClick={() => setTenantModalVar(null)}>
          <div className="rm-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 8px' }}>Direct Tenant Grants — {tenantModalVar.name}</h3>
            <p style={{ fontSize: 12, color: 'var(--cs-muted)', margin: '0 0 12px' }}>
              Applies when visibility is <strong>RESTRICTED</strong>. Tenants can also inherit access via Field Packs.
            </p>
            <div className="rm-chip-list" style={{ marginBottom: 16 }}>
              {tenants.map((t) => {
                const on = tenantModalVar.draftTenants.has(t.key);
                return (
                  <button key={t.key} type="button"
                    className={`rm-btn rm-btn--xs ${on ? 'rm-btn--primary' : ''}`}
                    onClick={() => {
                      const next = new Set(tenantModalVar.draftTenants);
                      if (next.has(t.key)) next.delete(t.key);
                      else next.add(t.key);
                      setTenantModalVar({ ...tenantModalVar, draftTenants: next });
                    }}>
                    {t.name} ({t.key})
                  </button>
                );
              })}
            </div>
            <div className="rm-actions" style={{ justifyContent: 'flex-end' }}>
              <button type="button" className="rm-btn" onClick={() => setTenantModalVar(null)}>Cancel</button>
              <button type="button" className="rm-btn rm-btn--primary"
                onClick={() => saveVariableTenants(tenantModalVar.techName, Array.from(tenantModalVar.draftTenants))}>
                Save Grants
              </button>
            </div>
          </div>
        </div>
      )}

      {usageModal && (
        <div className="rm-modal-backdrop" onClick={() => setUsageModal(null)}>
          <div className="rm-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 8px' }}>Impact Check — <code className="rm-mono">{usageModal.techName}</code></h3>
            {!usageModal.inUse ? (
              <div className="rm-alert rm-alert--ok">Not referenced by any active publication or open draft. Safe to hide or revoke.</div>
            ) : (
              <div className="rm-alert rm-alert--warn">
                Referenced in <strong>{usageModal.activePublications?.length || 0}</strong> active publication(s) and{' '}
                <strong>{usageModal.draftRules?.length || 0}</strong> draft rule(s). Consider marking it <em>Deprecated</em> instead of removing.
              </div>
            )}
            <div className="rm-actions" style={{ justifyContent: 'flex-end' }}>
              <button type="button" className="rm-btn rm-btn--primary" onClick={() => setUsageModal(null)}>Close</button>
            </div>
          </div>
        </div>
      )}

      {creatingPack && (
        <div className="rm-modal-backdrop" onClick={() => setCreatingPack(false)}>
          <div className="rm-modal" style={{ maxWidth: 460 }} onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 10px' }}>Create Field Pack</h3>
            <form onSubmit={createPack} className="rm-grid">
              <div>
                <label className="rm-label">Pack Name *</label>
                <input className="rm-input" required value={packForm.name}
                  onChange={(e) => setPackForm({ ...packForm, name: e.target.value })}
                  placeholder="e.g. Extended Signals" />
              </div>
              <div>
                <label className="rm-label">Description</label>
                <input className="rm-input" value={packForm.description}
                  onChange={(e) => setPackForm({ ...packForm, description: e.target.value })} />
              </div>
              <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 8 }}>
                <button type="button" className="rm-btn" onClick={() => setCreatingPack(false)}>Cancel</button>
                <button type="submit" className="rm-btn rm-btn--primary">Create Pack</button>
              </div>
            </form>
          </div>
        </div>
      )}

      {creating && (
        <div className="rm-modal-backdrop" onClick={() => setCreating(false)}>
          <div className="rm-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 12px' }}>Create Template</h3>
            <form onSubmit={createTemplate} className="rm-grid">
              <div className="rm-grid rm-grid--2">
                <div>
                  <label className="rm-label">Name *</label>
                  <input className="rm-input" required value={tplForm.name}
                    onChange={(e) => setTplForm({ ...tplForm, name: e.target.value })}
                    placeholder="e.g. Event Decisioning" />
                </div>
                <div>
                  <label className="rm-label">Technical Name (optional)</label>
                  <input className="rm-input" value={tplForm.techName}
                    onChange={(e) => setTplForm({ ...tplForm, techName: e.target.value })}
                    placeholder="Auto-generated if empty" />
                </div>
              </div>
              <div>
                <label className="rm-label">Purpose</label>
                <input className="rm-input" value={tplForm.purpose}
                  onChange={(e) => setTplForm({ ...tplForm, purpose: e.target.value })} />
              </div>
              <div className="rm-grid rm-grid--3">
                <div>
                  <label className="rm-label">Event Table (optional)</label>
                  <input className="rm-input" value={tplForm.eventTable}
                    onChange={(e) => setTplForm({ ...tplForm, eventTable: e.target.value })} />
                </div>
                <div>
                  <label className="rm-label">Record ID Column</label>
                  <input className="rm-input" value={tplForm.eventIdColumn}
                    onChange={(e) => setTplForm({ ...tplForm, eventIdColumn: e.target.value })} />
                </div>
                <div>
                  <label className="rm-label">Timestamp Column</label>
                  <input className="rm-input" value={tplForm.eventTimeColumn}
                    onChange={(e) => setTplForm({ ...tplForm, eventTimeColumn: e.target.value })} />
                </div>
              </div>
              <div>
                <label className="rm-label">SQL Column Discovery Query (optional)</label>
                <textarea className="rm-textarea" rows={3} value={tplForm.columnQuery}
                  onChange={(e) => setTplForm({ ...tplForm, columnQuery: e.target.value })}
                  placeholder="SELECT * FROM my_events LIMIT 50  — or —  SELECT column_name, data_type FROM information_schema.columns WHERE table_name = 'my_events'" />
              </div>
              <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 8 }}>
                <button type="button" className="rm-btn" onClick={() => setCreating(false)}>Cancel</button>
                <button type="submit" className="rm-btn rm-btn--primary">Create Template</button>
              </div>
            </form>
          </div>
        </div>
      )}

      {addingVar && (
        <div className="rm-modal-backdrop" onClick={() => setAddingVar(false)}>
          <div className="rm-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 12px' }}>Add Variable</h3>
            <form onSubmit={addVariable} className="rm-grid">
              <div className="rm-grid rm-grid--2">
                <div>
                  <label className="rm-label">Technical Name *</label>
                  <input className="rm-input" required value={varForm.techName}
                    onChange={(e) => setVarForm({ ...varForm, techName: e.target.value })}
                    placeholder="e.g. ENTITY_NAME" />
                </div>
                <div>
                  <label className="rm-label">Display Name</label>
                  <input className="rm-input" value={varForm.name}
                    onChange={(e) => setVarForm({ ...varForm, name: e.target.value })}
                    placeholder="e.g. Entity Name" />
                </div>
              </div>
              <div className="rm-grid rm-grid--4">
                <div>
                  <label className="rm-label">Direction</label>
                  <select className="rm-select" value={varForm.ioType}
                    onChange={(e) => setVarForm({ ...varForm, ioType: e.target.value })}>
                    <option value="INPUT">INPUT</option>
                    <option value="OUTPUT">OUTPUT</option>
                    <option value="SCORE">SCORE</option>
                  </select>
                </div>
                <div>
                  <label className="rm-label">Value Type</label>
                  <select className="rm-select" value={varForm.valueType}
                    onChange={(e) => setVarForm({ ...varForm, valueType: e.target.value })}>
                    <option value="TEXT">TEXT</option>
                    <option value="NUMBER">NUMBER</option>
                    <option value="OPTION">OPTION</option>
                    <option value="LIST">LIST</option>
                    <option value="SCORE">SCORE</option>
                  </select>
                </div>
                <div>
                  <label className="rm-label">Visibility</label>
                  <select className="rm-select" value={varForm.visibility}
                    onChange={(e) => setVarForm({ ...varForm, visibility: e.target.value })}>
                    <option value="GLOBAL">Global</option>
                    <option value="RESTRICTED">Restricted</option>
                    <option value="HIDDEN">Hidden</option>
                  </select>
                </div>
                <div>
                  <label className="rm-label">Category</label>
                  <input className="rm-input" value={varForm.category}
                    onChange={(e) => setVarForm({ ...varForm, category: e.target.value })} />
                </div>
              </div>
              {varForm.valueType === 'OPTION' && (
                <div>
                  <label className="rm-label">Options (CODE=Label per line)</label>
                  <textarea className="rm-textarea" rows={4} value={varForm.optionsText}
                    onChange={(e) => setVarForm({ ...varForm, optionsText: e.target.value })} />
                </div>
              )}
              <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 8 }}>
                <button type="button" className="rm-btn" onClick={() => setAddingVar(false)}>Cancel</button>
                <button type="submit" className="rm-btn rm-btn--primary">Add Variable</button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* EDIT EXISTING VARIABLE MODAL (type, direction, label, category, unit, visibility, options) */}
      {editingVar && (
        <div className="rm-modal-backdrop" onClick={() => setEditingVar(null)}>
          <div className="rm-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 6px' }}>
              Edit variable — <code className="rm-mono">{editingVar.techName}</code>
            </h3>
            {editingVar.usage?.inUse && editingVar.valueType !== editingVar.originalValueType && (
              <div className="rm-alert rm-alert--warn" style={{ fontSize: 12 }}>
                <AlertTriangle size={13} style={{ verticalAlign: 'middle', marginRight: 5 }} />
                Used in <strong>{editingVar.usage.activePublications?.length || 0}</strong> active publication(s) and{' '}
                <strong>{editingVar.usage.draftRules?.length || 0}</strong> draft rule(s). Review existing rules after changing the type from{' '}
                <code className="rm-mono">{editingVar.originalValueType}</code> to <code className="rm-mono">{editingVar.valueType}</code>.
              </div>
            )}
            <form onSubmit={saveEditedVariable} className="rm-grid">
              <div className="rm-grid rm-grid--2">
                <div>
                  <label className="rm-label">Business Label *</label>
                  <input className="rm-input" required value={editingVar.name}
                    onChange={(e) => setEditingVar({ ...editingVar, name: e.target.value })} />
                </div>
                <div>
                  <label className="rm-label">Category</label>
                  <input className="rm-input" value={editingVar.category}
                    onChange={(e) => setEditingVar({ ...editingVar, category: e.target.value })}
                    placeholder="e.g. Location, Metrics…" />
                </div>
              </div>
              <div className="rm-grid rm-grid--4">
                <div>
                  <label className="rm-label">Direction</label>
                  <select className="rm-select" value={editingVar.ioType}
                    onChange={(e) => setEditingVar({ ...editingVar, ioType: e.target.value })}>
                    <option value="INPUT">INPUT</option>
                    <option value="OUTPUT">OUTPUT</option>
                    <option value="SCORE">SCORE</option>
                  </select>
                </div>
                <div>
                  <label className="rm-label">Value Type</label>
                  <select className="rm-select" value={editingVar.valueType}
                    onChange={(e) => setEditingVar({ ...editingVar, valueType: e.target.value })}>
                    <option value="TEXT">TEXT</option>
                    <option value="NUMBER">NUMBER</option>
                    <option value="OPTION">OPTION</option>
                    <option value="LIST">LIST</option>
                    <option value="SCORE">SCORE</option>
                  </select>
                </div>
                <div>
                  <label className="rm-label">Visibility</label>
                  <select className="rm-select" value={editingVar.visibility}
                    onChange={(e) => setEditingVar({ ...editingVar, visibility: e.target.value })}>
                    <option value="GLOBAL">Global</option>
                    <option value="RESTRICTED">Restricted</option>
                    <option value="HIDDEN">Hidden</option>
                  </select>
                </div>
                <div>
                  <label className="rm-label">Unit</label>
                  <input className="rm-input" value={editingVar.unit}
                    onChange={(e) => setEditingVar({ ...editingVar, unit: e.target.value })}
                    placeholder="e.g. EUR, kg, ms" />
                </div>
              </div>
              <div>
                <label className="rm-label">Description</label>
                <input className="rm-input" value={editingVar.description}
                  onChange={(e) => setEditingVar({ ...editingVar, description: e.target.value })}
                  placeholder="Short explanation for business analysts" />
              </div>
              {(editingVar.valueType === 'OPTION' || editingVar.valueType === 'LIST') && (
                <div>
                  <label className="rm-label">
                    Options (CODE=Label per line{editingVar.valueType === 'LIST' ? ' — optional' : ' *'})
                  </label>
                  <textarea className="rm-textarea" rows={5} value={editingVar.optionsText}
                    onChange={(e) => setEditingVar({ ...editingVar, optionsText: e.target.value })}
                    placeholder="CODE_1=Label 1&#10;CODE_2=Label 2" />
                </div>
              )}
              <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 6 }}>
                <button type="button" className="rm-btn" onClick={() => setEditingVar(null)}>Cancel</button>
                <button type="submit" className="rm-btn rm-btn--primary" disabled={busy}>
                  <Save size={13} /> Save variable
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* SQL SOURCE, DATASOURCE & MULTI-TENANT QUERIES MODAL */}
      {sqlModal && (
        <div className="rm-modal-backdrop" onClick={() => setSqlModal(null)}>
          <div className="rm-modal rm-modal--wide" style={{ maxHeight: '90vh', overflowY: 'auto' }} onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 6px' }}>Datasource &amp; Multi-Tenant SQL Queries</h3>
            <p style={{ fontSize: 12, color: 'var(--cs-muted)', margin: '0 0 12px' }}>
              Select the Capisco datasource and define parameterized read-only SQL queries for automatic column discovery and simulation replay.
              Built-in multi-tenant parameters (<code className="rm-mono">:tenantId</code>, <code className="rm-mono">:tenantKey</code>,{' '}
              <code className="rm-mono">:limit</code>, <code className="rm-mono">:recordId</code>) and your custom parameters are bound safely as SQL parameters.
            </p>
            <div className="rm-grid">
              {/* Datasource Picker */}
              <div style={{ padding: 10, border: '1px solid var(--cs-border)', borderRadius: 4, background: 'var(--cs-raised)' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, flexWrap: 'wrap', gap: 6 }}>
                  <strong style={{ fontSize: 12 }}>Capisco Datasources</strong>
                  <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                    {(dsInfo.moduleNeeds || []).map((n) => (
                      <span key={n.needKey} className={`rm-badge ${n.bound ? 'rm-badge--ok' : ''}`} style={{ fontSize: 11 }}>
                        {n.needKey}: {n.bound ? n.dataSourceName : 'unbound'}
                      </span>
                    ))}
                  </div>
                </div>
                {dsInfo.adminEditable ? (
                  <div className="rm-grid rm-grid--3">
                    <div>
                      <label className="rm-label">Column Discovery Datasource</label>
                      <select className="rm-select" value={sqlModal.columnDsId}
                        onChange={(e) => setSqlModal({ ...sqlModal, columnDsId: e.target.value })}>
                        <option value="">-- Select Capisco datasource --</option>
                        {dsInfo.capiscoSources.map((ds) => (
                          <option key={ds.id} value={String(ds.id)}>
                            {ds.name}{ds.schema ? ` (${ds.schema})` : ''}
                          </option>
                        ))}
                      </select>
                    </div>
                    <div>
                      <label className="rm-label">Events / Simulation Datasource</label>
                      <select className="rm-select" value={sqlModal.eventDsId}
                        onChange={(e) => setSqlModal({ ...sqlModal, eventDsId: e.target.value })}>
                        <option value="">-- Select Capisco datasource --</option>
                        {dsInfo.capiscoSources.map((ds) => (
                          <option key={ds.id} value={String(ds.id)}>
                            {ds.name}{ds.schema ? ` (${ds.schema})` : ''}
                          </option>
                        ))}
                      </select>
                    </div>
                    <div>
                      <label className="rm-label">Primary Need Binding</label>
                      <select className="rm-select" value={sqlModal.datasourceKey}
                        onChange={(e) => setSqlModal({ ...sqlModal, datasourceKey: e.target.value })}>
                        <option value="rule-manager-columns">rule-manager-columns</option>
                        <option value="rule-manager-events">rule-manager-events</option>
                      </select>
                    </div>
                  </div>
                ) : (
                  <div className="rm-grid rm-grid--2">
                    <div>
                      <label className="rm-label">Datasource Binding</label>
                      <select className="rm-select" value={sqlModal.datasourceKey}
                        onChange={(e) => setSqlModal({ ...sqlModal, datasourceKey: e.target.value })}>
                        <option value="rule-manager-columns">rule-manager-columns (Column Discovery)</option>
                        <option value="rule-manager-events">rule-manager-events (Events &amp; Replay)</option>
                      </select>
                    </div>
                    <div style={{ fontSize: 11.5, color: 'var(--cs-muted)', alignSelf: 'end', paddingBottom: 4 }}>
                      Administrators manage Capisco datasource bindings under Data Management → Data Sources.
                    </div>
                  </div>
                )}
              </div>

              {/* Column Discovery SQL */}
              <div>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 4, flexWrap: 'wrap', gap: 6 }}>
                  <label className="rm-label" style={{ marginBottom: 0 }}>1. Column Discovery SQL (adds new fields as HIDDEN)</label>
                  <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap' }}>
                    <button type="button" className="rm-btn rm-btn--xs" onClick={() => setSqlModal((p) => ({
                      ...p,
                      columnQuery: `SELECT * FROM ${p.eventTable || 'events'} WHERE tenant_id = :tenantId LIMIT :limit`
                    }))}>
                      Multi-tenant data sample
                    </button>
                    <button type="button" className="rm-btn rm-btn--xs" onClick={() => setSqlModal((p) => ({
                      ...p,
                      columnQuery: `SELECT column_name, data_type FROM information_schema.columns WHERE table_name = :table_name ORDER BY ordinal_position`,
                      paramRows: (p.paramRows || []).some((r) => r.key === 'table_name')
                        ? p.paramRows
                        : [...(p.paramRows || []), { key: 'table_name', value: (p.eventTable || 'events').replace(/^.*\./, '') }]
                    }))}>
                      information_schema (:table_name)
                    </button>
                  </div>
                </div>
                <textarea className="rm-textarea" rows={3} value={sqlModal.columnQuery}
                  onChange={(e) => setSqlModal({ ...sqlModal, columnQuery: e.target.value })}
                  placeholder="SELECT * FROM events WHERE tenant_id = :tenantId LIMIT :limit" />
              </div>

              {/* Events Replay SQL + Record by ID SQL */}
              <div className="rm-grid rm-grid--2">
                <div>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 4 }}>
                    <label className="rm-label" style={{ marginBottom: 0 }}>2. Replay &amp; Telemetry SQL (optional)</label>
                    <button type="button" className="rm-btn rm-btn--xs" onClick={() => setSqlModal((p) => ({
                      ...p,
                      eventQuery: `SELECT * FROM ${p.eventTable || 'events'} WHERE tenant_id = :tenantId ORDER BY ${p.eventTimeColumn || 'created_at'} DESC LIMIT :limit`
                    }))}>
                      Insert preset
                    </button>
                  </div>
                  <textarea className="rm-textarea" rows={3} value={sqlModal.eventQuery}
                    onChange={(e) => setSqlModal({ ...sqlModal, eventQuery: e.target.value })}
                    placeholder="SELECT * FROM events WHERE tenant_id = :tenantId ORDER BY created_at DESC LIMIT :limit" />
                </div>
                <div>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 4 }}>
                    <label className="rm-label" style={{ marginBottom: 0 }}>3. Record-by-ID Lookup SQL (optional)</label>
                    <button type="button" className="rm-btn rm-btn--xs" onClick={() => setSqlModal((p) => ({
                      ...p,
                      eventByIdQuery: `SELECT * FROM ${p.eventTable || 'events'} WHERE tenant_id = :tenantId AND ${p.eventIdColumn || 'event_id'} = :recordId`
                    }))}>
                      Insert preset
                    </button>
                  </div>
                  <textarea className="rm-textarea" rows={3} value={sqlModal.eventByIdQuery}
                    onChange={(e) => setSqlModal({ ...sqlModal, eventByIdQuery: e.target.value })}
                    placeholder="SELECT * FROM events WHERE tenant_id = :tenantId AND event_id = :recordId" />
                </div>
              </div>

              {/* Multi-Tenant Named Parameters */}
              <div style={{ padding: 10, border: '1px solid var(--cs-border)', borderRadius: 4 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6, flexWrap: 'wrap', gap: 6 }}>
                  <strong style={{ fontSize: 12 }}>Named SQL Parameters (Multi-Tenant Safe)</strong>
                  <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap', alignItems: 'center' }}>
                    <span style={{ fontSize: 11, color: 'var(--cs-muted)' }}>Built-in:</span>
                    {[':tenantId', ':tenantKey', ':limit', ':recordId'].map((tok) => (
                      <code key={tok} className="rm-mono" style={{ fontSize: 11, padding: '1px 5px', background: 'var(--cs-raised)', border: '1px solid var(--cs-border)', borderRadius: 3 }}>
                        {tok}
                      </code>
                    ))}
                  </div>
                </div>
                <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                  {(sqlModal.paramRows || []).map((row, idx) => (
                    <div key={idx} style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                      <input className="rm-input rm-mono" style={{ width: '40%', height: 28 }} placeholder="param_name (without :)"
                        value={row.key}
                        onChange={(e) => {
                          const next = [...sqlModal.paramRows];
                          next[idx] = { ...row, key: e.target.value };
                          setSqlModal({ ...sqlModal, paramRows: next });
                        }} />
                      <input className="rm-input rm-mono" style={{ flex: 1, height: 28 }} placeholder="Default value"
                        value={row.value}
                        onChange={(e) => {
                          const next = [...sqlModal.paramRows];
                          next[idx] = { ...row, value: e.target.value };
                          setSqlModal({ ...sqlModal, paramRows: next });
                        }} />
                      <button type="button" className="rm-btn rm-btn--xs"
                        onClick={() => setSqlModal({ ...sqlModal, paramRows: sqlModal.paramRows.filter((_, i) => i !== idx) })}>
                        ×
                      </button>
                    </div>
                  ))}
                  <div>
                    <button type="button" className="rm-btn rm-btn--xs"
                      onClick={() => setSqlModal({ ...sqlModal, paramRows: [...(sqlModal.paramRows || []), { key: '', value: '' }] })}>
                      <Plus size={11} /> Add parameter
                    </button>
                  </div>
                </div>
              </div>

              {/* Optional table fallback */}
              <details style={{ fontSize: 12 }}>
                <summary style={{ cursor: 'pointer', color: 'var(--cs-muted)' }}>
                  Simple table fallback (used only when Replay / Lookup SQL above is empty)
                </summary>
                <div className="rm-grid rm-grid--3" style={{ marginTop: 8 }}>
                  <div>
                    <label className="rm-label">Event Table</label>
                    <input className="rm-input rm-mono" value={sqlModal.eventTable}
                      onChange={(e) => setSqlModal({ ...sqlModal, eventTable: e.target.value })}
                      placeholder="e.g. public.events" />
                  </div>
                  <div>
                    <label className="rm-label">Record ID Column</label>
                    <input className="rm-input rm-mono" value={sqlModal.eventIdColumn}
                      onChange={(e) => setSqlModal({ ...sqlModal, eventIdColumn: e.target.value })}
                      placeholder="e.g. event_id" />
                  </div>
                  <div>
                    <label className="rm-label">Timestamp Column</label>
                    <input className="rm-input rm-mono" value={sqlModal.eventTimeColumn}
                      onChange={(e) => setSqlModal({ ...sqlModal, eventTimeColumn: e.target.value })}
                      placeholder="e.g. created_at" />
                  </div>
                </div>
              </details>

              <div className="rm-actions" style={{ justifyContent: 'space-between', alignItems: 'center', marginTop: 6, flexWrap: 'wrap', gap: 8 }}>
                {tenants.length > 0 ? (
                  <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12 }}>
                    <span style={{ color: 'var(--cs-muted)' }}>Sync as tenant:</span>
                    <select className="rm-select" style={{ width: 170, height: 28, fontSize: 12 }} value={sqlModal.syncTenantId}
                      onChange={(e) => setSqlModal({ ...sqlModal, syncTenantId: e.target.value })}>
                      {tenants.map((t) => <option key={t.key} value={t.key}>{t.name} ({t.key})</option>)}
                    </select>
                  </div>
                ) : <span />}
                <div style={{ display: 'flex', gap: 6 }}>
                  <button type="button" className="rm-btn" onClick={() => setSqlModal(null)}>Cancel</button>
                  <button type="button" className="rm-btn" disabled={busy} onClick={() => saveSqlSource(false)}>
                    Save settings
                  </button>
                  <button type="button" className="rm-btn rm-btn--primary" disabled={busy || !sqlModal.columnQuery.trim()} onClick={() => saveSqlSource(true)}>
                    <RefreshCw size={13} /> Save &amp; Sync columns
                  </button>
                </div>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* IMPORT SCHEMA MODAL (SQL CREATE TABLE DDL, JSON Sample, or CSV / Column List) */}
      {importModal && (
        <div className="rm-modal-backdrop" onClick={() => setImportModal(null)}>
          <div className="rm-modal rm-modal--wide" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 6px' }}>Import Columns from SQL DDL, JSON, or CSV</h3>
            <p style={{ fontSize: 12, color: 'var(--cs-muted)', margin: '0 0 10px' }}>
              Paste a <code className="rm-mono">CREATE TABLE (…)</code> statement, a JSON sample record, or a CSV/column list.
              Existing fields are kept untouched; new columns are imported safely as <strong>HIDDEN</strong> for curation.
            </p>
            <textarea
              className="rm-textarea"
              rows={6}
              autoFocus
              value={importModal.rawText}
              onChange={(e) => setImportModal({ ...importModal, rawText: e.target.value })}
              placeholder={`CREATE TABLE events (\n  event_id BIGINT,\n  region_code VARCHAR(16),\n  amount NUMERIC(12, 2)\n);\n\n-- or paste JSON: {"REGION":"EU","AMOUNT":120.5}\n-- or CSV: column_name,data_type,category`}
            />

            {parsedSchema.columns.length > 0 && (
              <div style={{ marginTop: 10 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 6, fontSize: 12 }}>
                  <span className="rm-badge rm-badge--accent">{parsedSchema.format}</span>
                  <span>
                    Detected <strong>{parsedSchema.columns.length}</strong> column(s) —{' '}
                    <strong>{parsedSchema.columns.filter((c) => !existingTechSet.has(c.techName.toUpperCase())).length}</strong> new,{' '}
                    {parsedSchema.columns.filter((c) => existingTechSet.has(c.techName.toUpperCase())).length} already in template
                  </span>
                </div>
                <div style={{ maxHeight: 230, overflowY: 'auto', border: '1px solid var(--cs-border)', borderRadius: 4 }}>
                  <table className="rm-table">
                    <thead>
                      <tr>
                        <th>Source column</th>
                        <th>Business label</th>
                        <th>Type</th>
                        <th>Status</th>
                      </tr>
                    </thead>
                    <tbody>
                      {parsedSchema.columns.slice(0, 200).map((c) => {
                        const exists = existingTechSet.has(c.techName.toUpperCase());
                        const curType = importModal.overrides?.[c.techName] || c.valueType;
                        return (
                          <tr key={c.techName} style={exists ? { opacity: 0.55 } : undefined}>
                            <td className="rm-mono">{c.techName}</td>
                            <td>{c.name}</td>
                            <td>
                              <select
                                className="rm-select"
                                disabled={exists}
                                style={{ height: 24, fontSize: 11.5, width: 100 }}
                                value={curType}
                                onChange={(e) => setImportModal((p) => ({
                                  ...p,
                                  overrides: { ...(p.overrides || {}), [c.techName]: e.target.value }
                                }))}
                              >
                                <option value="TEXT">TEXT</option>
                                <option value="NUMBER">NUMBER</option>
                                <option value="OPTION">OPTION</option>
                                <option value="LIST">LIST</option>
                              </select>
                            </td>
                            <td>
                              <span className={`rm-badge ${exists ? '' : 'rm-badge--ok'}`}>
                                {exists ? 'EXISTS' : 'NEW (HIDDEN)'}
                              </span>
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </div>
            )}

            <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 12 }}>
              <button type="button" className="rm-btn" onClick={() => setImportModal(null)}>Cancel</button>
              <button
                type="button"
                className="rm-btn rm-btn--primary"
                disabled={busy || parsedSchema.columns.filter((c) => !existingTechSet.has(c.techName.toUpperCase())).length === 0}
                onClick={runSchemaImport}
              >
                <Upload size={13} /> Import {parsedSchema.columns.filter((c) => !existingTechSet.has(c.techName.toUpperCase())).length} new column(s)
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
