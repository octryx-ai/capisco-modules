import React from 'react';
import {
  Plus, Search, Copy, Trash2, ArrowUpDown, ArrowUp, ArrowDown, RotateCcw, Save, Sparkles, GripVertical, CalendarClock,
  AlertTriangle, CheckSquare, Folder, FolderOpen, ChevronRight, ChevronDown, ListOrdered,
  Pencil, Layers, History, Upload, Wand2, Download, Table2, Eye, X
} from 'lucide-react';
import { api, splitLines } from '../api';
import { fuzzyMatchCandidates, extractRuleCandidates } from '../fuzzy';
import { meaningBadgeClass, resolveRuleDecision, sortedDecisionOptions } from '../decisionMeaning';
import { buildRuleSummary, buildAuditCsv, expiryStatus } from '../ruleSummary';
import { validateTextValues, MAX_INLINE_VALUES } from '../inlineValidation';
import { buildGenericRecipes, OPERATOR_HELP } from '../ruleRecipes';
import { buildGroupFolders, describePositionMove, normalizeGroupName, UNGROUPED_KEY } from '../ruleGroups';
import { FieldIcon, stripEmoji } from '../categoryIcons';
import { HighlightedText, FieldsInUsePanel } from './RulesSidePanel';
import MoveRuleModal from './MoveRuleModal';
import HelpTip from './HelpTip';
import RuleHistoryModal from './RuleHistoryModal';
import ImportRulesModal from './ImportRulesModal';
import DecisionTableView from './DecisionTableView';
import FieldPicker from './FieldPicker';
import OptionMultiPicker from './OptionMultiPicker';
import ListConditionCell from './ListConditionCell';

const OPERATORS_BY_TYPE = {
  TEXT: [
    ['EQUALS', 'is one of'], ['NOT_EQUALS', 'is none of'],
    ['MATCHES', 'matches wildcard'], ['NOT_MATCHES', 'does not match wildcard'],
    ['CONTAINS', 'contains'], ['NOT_CONTAINS', 'contains none of'],
    ['STARTS_WITH', 'starts with'], ['NOT_STARTS_WITH', 'does not start with'],
    ['ENDS_WITH', 'ends with'], ['NOT_ENDS_WITH', 'does not end with'],
    ['IN_LIST', 'is in list'], ['NOT_IN_LIST', 'is not in list'],
    ['IS_NULL', 'is absent'], ['IS_NOT_NULL', 'is present']
  ],
  NUMBER: [
    ['EQUALS', '='], ['NOT_EQUALS', '!='],
    ['GREATER_THAN', '>'], ['GREATER_OR_EQUAL', '>='],
    ['LESS_THAN', '<'], ['LESS_OR_EQUAL', '<='],
    ['BETWEEN', 'between'], ['NOT_BETWEEN', 'outside'],
    ['IS_NULL', 'is absent'], ['IS_NOT_NULL', 'is present']
  ],
  OPTION: [
    ['IN', 'is one of'], ['NOT_IN', 'is none of'],
    ['IN_LIST', 'is in list'], ['NOT_IN_LIST', 'is not in list'],
    ['IS_NULL', 'is absent'], ['IS_NOT_NULL', 'is present']
  ],
  LIST: [
    ['IN', 'is one of'], ['NOT_IN', 'is none of'],
    ['IN_LIST', 'is in list'], ['NOT_IN_LIST', 'is not in list'],
    ['IS_NULL', 'is absent'], ['IS_NOT_NULL', 'is present']
  ]
};

const LOGIC_LETTERS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ';

const emptyRule = (inputVars, outputVars, decisionVariable) => {
  const out = decisionVariable || outputVars[0];
  return {
    name: '',
    description: '',
    number: null,
    active: true,
    defaultRule: false,
    pinned: false,
    reviewBy: null,
    group: null,
    shadowOnly: false,
    externalRef: null,
    conditions: inputVars[0] ? [{
      variable: { techName: inputVars[0].techName, type: inputVars[0].valueType, listId: inputVars[0].listId || null },
      operator: inputVars[0].valueType === 'NUMBER' ? 'GREATER_OR_EQUAL' : 'EQUALS',
      matchesWhenAbsent: false,
      value: inputVars[0].valueType === 'NUMBER'
        ? { kind: 'number', ranges: [{ low: 0, high: null }] }
        : { kind: 'text', values: [''] }
    }] : [],
    actions: out ? [{
      variable: { techName: out.techName, type: out.valueType, listId: out.listId || null },
      value: out.options?.length
        ? { kind: 'entry', option: true, entries: [{ listId: out.listId || null, techValue: out.options[0].techValue }] }
        : { kind: 'text', values: [''] }
    }] : [],
    scores: []
  };
};

/**
 * Foundry-style inline value chips: displays first 8 values as crisp chips, flags >256 inline
 * with "N INLINE · LIMIT 256" + "Move to list...", and expands an inline filterable / bulk editor on demand.
 */
function FoundryTextValueCell({ values, wildcardMode, isDraftMode, onChange, onPromoteToList }) {
  const safeValues = (values || []).filter((v) => v != null);
  const nonEmpty = safeValues.filter((v) => v !== '');
  const [expanded, setExpanded] = React.useState(false);
  const [filter, setFilter] = React.useState('');
  const [rawText, setRawText] = React.useState(safeValues.join('\n'));

  React.useEffect(() => { setRawText(safeValues.join('\n')); }, [safeValues.join('\n')]);

  const validation = React.useMemo(() => validateTextValues(safeValues, true), [safeValues]);
  const escapeErrors = wildcardMode ? validation.invalidLines : [];
  const preview = nonEmpty.slice(0, 8);
  const remaining = nonEmpty.length - preview.length;

  const cleanHygiene = () => {
    const seen = new Set();
    const cleaned = [];
    for (const v of safeValues) {
      const t = v.trim();
      if (!t) continue;
      const k = t.toLowerCase();
      if (!seen.has(k)) { seen.add(k); cleaned.push(t); }
    }
    onChange(cleaned);
  };

  const hygieneDupes = React.useMemo(() => {
    const seen = new Set();
    let d = 0; let sp = 0;
    for (const v of safeValues) {
      if (v !== v.trim()) sp++;
      const k = v.trim().toLowerCase();
      if (seen.has(k)) d++; else seen.add(k);
    }
    return { d, sp };
  }, [safeValues]);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 5, minWidth: 0 }}>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4, alignItems: 'center' }}>
        {preview.length === 0 && !isDraftMode && <span style={{ color: 'var(--rm-muted)', fontSize: 12 }}>—</span>}
        {preview.map((v, i) => (
          <span key={i} className="rm-val-chip" title={v}>{v}</span>
        ))}
        {validation.overInlineCap && (
          <span className="rm-badge rm-badge--warn">{nonEmpty.length} INLINE · LIMIT {MAX_INLINE_VALUES}</span>
        )}
        {nonEmpty.length >= 3 && onPromoteToList && (
          <button type="button" onClick={() => onPromoteToList(nonEmpty)}
            style={{ border: 0, background: 'transparent', color: 'var(--rm-accent)', fontSize: 12, fontWeight: 500, cursor: 'pointer', padding: '0 2px' }}>
            Move to list…
          </button>
        )}
        {(remaining > 0 || isDraftMode) && (
          <button type="button" onClick={() => setExpanded((e) => !e)}
            style={{ border: 0, background: 'transparent', color: 'var(--rm-accent)', fontSize: 12, fontWeight: 500, cursor: 'pointer', padding: '0 2px' }}>
            {expanded ? 'Hide editor' : remaining > 0 ? `All ${nonEmpty.length} values` : 'Edit values'}
          </button>
        )}
      </div>

      {escapeErrors.length > 0 && (
        <div className="rm-alert rm-alert--error" style={{ padding: '4px 8px', margin: 0, fontSize: 11.5 }}>
          {escapeErrors[0].message}{escapeErrors.length > 1 ? ` (+${escapeErrors.length - 1} more)` : ''}
        </div>
      )}

      {expanded && (
        <div style={{ borderTop: '1px solid var(--rm-border)', paddingTop: 7, display: 'flex', flexDirection: 'column', gap: 6 }}>
          {isDraftMode ? (
            <>
              <div style={{ display: 'flex', gap: 6, alignItems: 'center', flexWrap: 'wrap' }}>
                <span style={{ fontSize: 11, color: 'var(--rm-muted)' }}>One value per line (commas preserved)</span>
                {(hygieneDupes.d > 0 || hygieneDupes.sp > 0) && (
                  <button type="button" className="rm-btn rm-btn--sm" style={{ height: 22, fontSize: 11 }} onClick={cleanHygiene}>
                    Clean ({hygieneDupes.d} dupes, {hygieneDupes.sp} spaces)
                  </button>
                )}
              </div>
              <textarea
                className="rm-textarea"
                style={{ minHeight: 78 }}
                value={rawText}
                onChange={(e) => { setRawText(e.target.value); onChange(splitLines(e.target.value)); }}
                placeholder="One value or wildcard pattern (* ? #) per line..."
              />
            </>
          ) : (
            <>
              <input className="rm-input" style={{ height: 26, fontSize: 12 }} placeholder={`Filter ${nonEmpty.length} values...`}
                value={filter} onChange={(e) => setFilter(e.target.value)} />
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4, maxHeight: 170, overflowY: 'auto' }}>
                {nonEmpty.filter((v) => !filter || v.toLowerCase().includes(filter.toLowerCase())).slice(0, 200).map((v, i) => (
                  <span key={i} className="rm-val-chip" title={v}>{v}</span>
                ))}
              </div>
            </>
          )}
        </div>
      )}
    </div>
  );
}

function InlinePositionBadge({
  uuid,
  position,
  total,
  displayRules,
  editable,
  variant = 'row', // 'row' | 'header'
  onCommit
}) {
  const [editing, setEditing] = React.useState(false);
  const [val, setVal] = React.useState(String(position));

  React.useEffect(() => {
    if (!editing) setVal(String(position));
  }, [position, editing]);

  const preview = React.useMemo(
    () => (editing ? describePositionMove(position, val, displayRules) : null),
    [editing, position, val, displayRules]
  );

  const commit = () => {
    setEditing(false);
    if (preview?.valid && preview.changed) {
      onCommit(uuid, preview.clampedPos);
    }
  };

  if (!editable) {
    return variant === 'header' ? (
      <span className="rm-mono" style={{ fontSize: 12, color: 'var(--rm-muted)' }}>Pos {position}/{total}</span>
    ) : (
      <span className="rm-mono" style={{ fontSize: 11, color: 'var(--rm-muted)', width: 24, textAlign: 'right', flexShrink: 0 }} title="Execution order position">
        {position}.
      </span>
    );
  }

  if (editing) {
    return (
      <span
        style={{ display: 'inline-flex', alignItems: 'center', gap: 5, flexShrink: 0 }}
        onClick={(e) => e.stopPropagation()}
      >
        <input
          className="rm-pos-input"
          type="number"
          min={1}
          max={total}
          value={val}
          autoFocus
          aria-label="New execution position"
          onFocus={(e) => e.target.select()}
          onChange={(e) => setVal(e.target.value)}
          onBlur={() => setEditing(false)}
          onKeyDown={(e) => {
            if (e.key === 'Escape') { e.preventDefault(); setEditing(false); }
            if (e.key === 'Enter') { e.preventDefault(); commit(); }
          }}
        />
        {variant === 'header' && preview?.previewText && (
          <span
            style={{
              fontSize: 11,
              color: preview.valid ? 'var(--rm-accent)' : 'var(--rm-danger)',
              whiteSpace: 'nowrap',
              maxWidth: 260,
              overflow: 'hidden',
              textOverflow: 'ellipsis'
            }}
            title={preview.previewText}
          >
            {preview.previewText}
          </span>
        )}
      </span>
    );
  }

  return (
    <button
      type="button"
      className={`rm-pos-pill ${variant === 'header' ? 'rm-pos-pill--header' : ''}`}
      title={`Position ${position} of ${total} — click to jump to another position (or Alt+↑/↓)`}
      onClick={(e) => {
        e.stopPropagation();
        setVal(String(position));
        setEditing(true);
      }}
    >
      {variant === 'header' ? `Pos ${position}/${total}` : position}
    </button>
  );
}

function GroupAssignButton({
  currentGroup,
  availableGroups = [],
  isDraftMode,
  isNew,
  onAssign
}) {
  const [open, setOpen] = React.useState(false);
  const [newName, setNewName] = React.useState('');
  const [placeInBlock, setPlaceInBlock] = React.useState(true);
  const ref = React.useRef(null);

  React.useEffect(() => {
    if (!open) return undefined;
    const onDown = (e) => {
      if (ref.current && !ref.current.contains(e.target)) setOpen(false);
    };
    document.addEventListener('mousedown', onDown);
    return () => document.removeEventListener('mousedown', onDown);
  }, [open]);

  if (!isDraftMode) {
    if (!currentGroup) return null;
    return (
      <span className="rm-badge" style={{ textTransform: 'none', fontSize: 11 }}>
        <Folder size={10} /> {currentGroup}
      </span>
    );
  }

  const pick = (groupName) => {
    setOpen(false);
    setNewName('');
    onAssign(groupName, placeInBlock);
  };

  return (
    <div ref={ref} className="rm-combo" style={{ display: 'inline-block' }}>
      <button
        type="button"
        className="rm-btn rm-btn--sm"
        aria-expanded={String(open)}
        onClick={() => setOpen((o) => !o)}
        title="Assign this rule to a group folder"
      >
        <Folder size={12} style={{ color: currentGroup ? 'var(--rm-accent)' : 'var(--rm-muted)' }} />
        <span>{currentGroup || 'Assign group'}</span>
        <ChevronDown size={11} style={{ color: 'var(--rm-muted)' }} />
      </button>

      {open && (
        <div className="rm-combo__popover" style={{ minWidth: 250, right: 0, left: 'auto' }}>
          <div style={{ padding: '7px 10px', borderBottom: '1px solid var(--rm-border)', background: 'var(--rm-raised)', fontSize: 11, fontWeight: 600, color: 'var(--rm-muted)', textTransform: 'uppercase', letterSpacing: '0.04em' }}>
            Assign rule to group
          </div>
          <div className="rm-combo__list" style={{ maxHeight: 210 }}>
            <button
              type="button"
              className={`rm-combo__item ${!currentGroup ? 'rm-combo__item--selected' : ''}`}
              onClick={() => pick(null)}
            >
              <span style={{ flex: 1, fontStyle: 'italic', color: 'var(--rm-muted)', fontSize: 12 }}>Ungrouped (no folder)</span>
            </button>
            {availableGroups.map((g) => (
              <button
                key={g.name}
                type="button"
                className={`rm-combo__item ${currentGroup === g.name ? 'rm-combo__item--selected' : ''}`}
                onClick={() => pick(g.name)}
              >
                <Folder size={12} style={{ color: 'var(--rm-muted)' }} />
                <span style={{ flex: 1, fontSize: 12.5, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{g.name}</span>
                <span className="rm-badge">{g.count}</span>
              </button>
            ))}
          </div>
          <div style={{ padding: 8, borderTop: '1px solid var(--rm-border)', background: 'var(--rm-raised)', display: 'flex', flexDirection: 'column', gap: 6 }}>
            <div style={{ display: 'flex', gap: 4 }}>
              <input
                className="rm-input"
                style={{ height: 26, fontSize: 12 }}
                placeholder="New group name…"
                value={newName}
                onChange={(e) => setNewName(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' && newName.trim()) {
                    e.preventDefault();
                    pick(newName.trim());
                  }
                }}
              />
              <button type="button" className="rm-btn rm-btn--primary rm-btn--xs" disabled={!newName.trim()} onClick={() => pick(newName.trim())}>
                Add
              </button>
            </div>
            {!isNew && (
              <label style={{ display: 'flex', alignItems: 'center', gap: 5, fontSize: 11, color: 'var(--rm-muted)', cursor: 'pointer' }}>
                <input type="checkbox" checked={placeInBlock} onChange={(e) => setPlaceInBlock(e.target.checked)} />
                Also place into this group&apos;s execution block
              </label>
            )}
          </div>
        </div>
      )}
    </div>
  );
}

export default function RulesTab({ workspace, onReload, onOpenTemplateOutputs }) {
  const ruleSetId = workspace.id;
  const variables = workspace.variables || [];
  const inputVars = React.useMemo(() => variables.filter((v) => v.ioType === 'INPUT'), [variables]);
  const outputVars = React.useMemo(() => variables.filter((v) => v.ioType === 'OUTPUT'), [variables]);
  const decisionVariable = workspace.decisionVariable || null;
  const lists = workspace.lists || [];

  const draft = workspace.draft;
  const activePub = workspace.activePublication;
  const isDraftMode = Boolean(draft);

  const displayRules = React.useMemo(() => {
    if (draft) return draft.rules || [];
    return (activePub?.rules || []).map((r) => ({
      uuid: r.uuid,
      position: r.position,
      ruleNumber: r.rule?.number,
      name: r.rule?.name,
      active: r.rule?.active !== false,
      rule: r.rule,
      version: 1
    }));
  }, [draft, activePub]);

  const [selectedUuid, setSelectedUuid] = React.useState(null);
  const [editingRule, setEditingRule] = React.useState(null);
  const [baselineJson, setBaselineJson] = React.useState('');
  const [editingVersion, setEditingVersion] = React.useState(null);
  const [isNew, setIsNew] = React.useState(false);

  const [search, setSearch] = React.useState('');
  const [deepHits, setDeepHits] = React.useState(null);
  const [actionFilter, setActionFilter] = React.useState('');
  const [varFilter, setVarFilter] = React.useState('');
  const [groupFilter, setGroupFilter] = React.useState('');
  const [statusFilter, setStatusFilter] = React.useState('all');
  const [viewMode, setViewMode] = React.useState('editor'); // editor | table
  const [listLayout, setListLayout] = React.useState('sequential'); // sequential | groups
  const [openFolders, setOpenFolders] = React.useState(() => new Set());
  const [customGroups, setCustomGroups] = React.useState([]);
  const [creatingGroup, setCreatingGroup] = React.useState(false);
  const [newGroupName, setNewGroupName] = React.useState('');
  const [dragOverFolder, setDragOverFolder] = React.useState(null);
  const [renderLimit, setRenderLimit] = React.useState(120);
  const [bulkMode, setBulkMode] = React.useState(false);
  const [selectedSet, setSelectedSet] = React.useState(() => new Set());
  const [bulkGroupText, setBulkGroupText] = React.useState('');
  const [bulkPosText, setBulkPosText] = React.useState('');
  const [folderMoveKey, setFolderMoveKey] = React.useState(null);
  const [folderMovePos, setFolderMovePos] = React.useState('1');
  const [lastOrderUndo, setLastOrderUndo] = React.useState(null); // { previousUuids, label }
  const [staleConflict, setStaleConflict] = React.useState(null);
  const [detailsOpen, setDetailsOpen] = React.useState(false);

  // Resizable rule list rail width (default 420px, persisted in localStorage)
  const [railWidth, setRailWidth] = React.useState(() => {
    try {
      const saved = Number(localStorage.getItem('rm_rules_rail_w'));
      if (Number.isFinite(saved) && saved >= 320 && saved <= 640) return saved;
    } catch { /* ignore */ }
    return 420;
  });
  const [resizingRail, setResizingRail] = React.useState(false);
  const [hoverRuleTip, setHoverRuleTip] = React.useState(null); // { name, position, ruleNumber, group, dec, x, y }

  const startRailResize = (e) => {
    e.preventDefault();
    const startX = e.clientX;
    const startW = railWidth;
    setResizingRail(true);
    const onMove = (mv) => {
      const next = Math.max(320, Math.min(640, startW + (mv.clientX - startX)));
      setRailWidth(next);
    };
    const onUp = () => {
      setResizingRail(false);
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
      try { localStorage.setItem('rm_rules_rail_w', String(railWidthRef.current)); } catch { /* ignore */ }
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  };
  const railWidthRef = React.useRef(railWidth);
  railWidthRef.current = railWidth;

  const showRuleHoverTip = (e, item, dec) => {
    if (!item?.name) return;
    const rect = e.currentTarget.getBoundingClientRect();
    const maxW = 460;
    const vw = typeof window !== 'undefined' ? window.innerWidth : 1440;
    const vh = typeof window !== 'undefined' ? window.innerHeight : 900;
    const x = Math.min(rect.right + 10, vw - maxW - 12);
    const y = Math.max(12, Math.min(rect.top, vh - 90));
    setHoverRuleTip({
      name: item.name,
      position: item.position,
      ruleNumber: item.ruleNumber,
      group: item.rule?.group || null,
      dec: dec || null,
      x,
      y
    });
  };

  const searchRef = React.useRef(null);
  const saveRuleRef = React.useRef(null);
  const moveRuleRef = React.useRef(null);

  const isDirty = React.useMemo(
    () => Boolean(editingRule) && JSON.stringify(editingRule) !== baselineJson,
    [editingRule, baselineJson]
  );

  const plainSummary = React.useMemo(
    () => buildRuleSummary(editingRule, variables, decisionVariable, lists),
    [editingRule, variables, decisionVariable, lists]
  );

  React.useEffect(() => {
    const q = search.trim();
    if (q.length < 2) { setDeepHits(null); return undefined; }
    let cancelled = false;
    const timer = setTimeout(() => {
      api.get(`/rule-sets/${ruleSetId}/search?q=${encodeURIComponent(q)}`)
        .then((rows) => {
          if (cancelled) return;
          const map = new Map();
          (rows || []).forEach((row) => map.set(row.uuid, row));
          setDeepHits(map);
        })
        .catch(() => { if (!cancelled) setDeepHits(null); });
    }, 140);
    return () => { cancelled = true; clearTimeout(timer); };
  }, [ruleSetId, search]);

  const varDisplayMap = React.useMemo(() => {
    const m = new Map();
    variables.forEach((v) => m.set(String(v.techName).toUpperCase(), stripEmoji(v.name)));
    return m;
  }, [variables]);

  const [busy, setBusy] = React.useState(false);
  const [message, setMessage] = React.useState(null);
  const [error, setError] = React.useState(null);
  const [moveModal, setMoveModal] = React.useState(null);
  const [promoteModal, setPromoteModal] = React.useState(null);
  const [historyOpen, setHistoryOpen] = React.useState(false);
  const [importOpen, setImportOpen] = React.useState(false);
  const [recipeOpen, setRecipeOpen] = React.useState(false);
  const [shadowWarnings, setShadowWarnings] = React.useState([]);
  const [dragUuid, setDragUuid] = React.useState(null);

  const genericRecipes = React.useMemo(
    () => buildGenericRecipes(inputVars, outputVars, decisionVariable, lists),
    [inputVars, outputVars, decisionVariable, lists]
  );

  React.useEffect(() => {
    if (!editingRule || editingRule.active === false) { setShadowWarnings([]); return undefined; }
    let cancelled = false;
    const timer = setTimeout(() => {
      const pos = isNew
        ? displayRules.length + 1
        : (displayRules.find((r) => r.uuid === selectedUuid)?.position || displayRules.length + 1);
      api.post(`/rule-sets/${ruleSetId}/draft/check-rule`, {
        ruleUuid: isNew ? null : selectedUuid,
        position: pos,
        rule: editingRule
      })
        .then((res) => { if (!cancelled) setShadowWarnings(res?.warnings || []); })
        .catch(() => { if (!cancelled) setShadowWarnings([]); });
    }, 260);
    return () => { cancelled = true; clearTimeout(timer); };
  }, [ruleSetId, editingRule, selectedUuid, isNew, displayRules.length]);

  // Action chip counts driven dynamically by the template's DECISION output options
  const actionChips = React.useMemo(() => {
    const counts = new Map();
    displayRules.forEach((item) => {
      const dec = resolveRuleDecision(item.rule, decisionVariable);
      if (!dec) return;
      const key = String(dec.techValue);
      const cur = counts.get(key) || { techValue: key, label: dec.label, count: 0 };
      cur.count += 1;
      counts.set(key, cur);
    });
    const ordered = sortedDecisionOptions(decisionVariable);
    if (ordered.length > 0) {
      return ordered
        .map((o) => ({ techValue: String(o.techValue), label: o.label || o.techValue, count: counts.get(String(o.techValue))?.count || 0 }))
        .filter((x) => x.count > 0);
    }
    return Array.from(counts.values());
  }, [displayRules, decisionVariable]);

  const availableGroups = React.useMemo(() => {
    const counts = new Map();
    displayRules.forEach((item) => {
      const g = item.rule?.group?.trim();
      if (g) counts.set(g, (counts.get(g) || 0) + 1);
    });
    return Array.from(counts.entries())
      .map(([name, count]) => ({ name, count }))
      .sort((a, b) => b.count - a.count || a.name.localeCompare(b.name));
  }, [displayRules]);

  const filteredRules = React.useMemo(() => {
    const q = search.trim();
    const out = [];
    for (const item of displayRules) {
      const r = item.rule || {};
      const dec = resolveRuleDecision(r, decisionVariable);
      const active = item.active !== false;
      if (statusFilter === 'active' && !active) continue;
      if (statusFilter === 'inactive' && active) continue;
      if (groupFilter === '__ungrouped__' && r.group) continue;
      if (groupFilter && groupFilter !== '__ungrouped__' && r.group !== groupFilter) continue;
      if (actionFilter && (!dec || String(dec.techValue) !== actionFilter)) continue;
      if (varFilter && !(r.conditions || []).some((c) => c.variable?.techName === varFilter)) continue;
      if (!q) { out.push({ item, dec, score: 100, matches: [] }); continue; }
      const deep = deepHits?.get(item.uuid);
      if (deep) { out.push({ item, dec, score: deep.score, matches: deep.matches || [] }); continue; }
      const local = fuzzyMatchCandidates(q, extractRuleCandidates(item, varDisplayMap));
      if (local) out.push({ item, dec, score: local.score, matches: local.matches });
    }
    if (q) out.sort((a, b) => b.score - a.score || a.item.position - b.item.position);
    return out;
  }, [displayRules, search, deepHits, statusFilter, groupFilter, actionFilter, varFilter, varDisplayMap, decisionVariable]);

  React.useEffect(() => { setRenderLimit(120); }, [search, statusFilter, groupFilter, actionFilter, varFilter]);
  const renderedRules = React.useMemo(() => filteredRules.slice(0, renderLimit), [filteredRules, renderLimit]);

  const filteredByUuid = React.useMemo(() => {
    const m = new Map();
    for (const entry of filteredRules) m.set(entry.item.uuid, entry);
    return m;
  }, [filteredRules]);

  const groupFolders = React.useMemo(
    () => buildGroupFolders(filteredRules.map((x) => x.item), displayRules, customGroups),
    [filteredRules, displayRules, customGroups]
  );

  // When switching into Groups view, auto-open the folder containing the selected rule (or the first folder)
  React.useEffect(() => {
    if (listLayout !== 'groups' || groupFolders.length === 0) return;
    setOpenFolders((prev) => {
      if (prev.size > 0) return prev;
      const selEntry = displayRules.find((r) => r.uuid === selectedUuid);
      const selGroup = normalizeGroupName(selEntry?.rule?.group);
      const selKey = selGroup ? selGroup.toLowerCase() : UNGROUPED_KEY;
      const target = groupFolders.find((f) => f.key === selKey) || groupFolders[0];
      return new Set([target.key]);
    });
  }, [listLayout, groupFolders, selectedUuid, displayRules]);

  const selectItem = React.useCallback((item) => {
    const cloned = JSON.parse(JSON.stringify(item.rule));
    setSelectedUuid(item.uuid);
    setEditingRule(cloned);
    setBaselineJson(JSON.stringify(cloned));
    setEditingVersion(item.version);
    setIsNew(false);
    setError(null);
    setMessage(null);
    setStaleConflict(null);
  }, []);

  React.useEffect(() => {
    if (!editingRule && !isNew && displayRules.length > 0) selectItem(displayRules[0]);
  }, [displayRules, editingRule, isNew, selectItem]);

  const startNewRule = () => {
    const fresh = emptyRule(inputVars, outputVars, decisionVariable);
    setSelectedUuid(null);
    setEditingRule(fresh);
    setBaselineJson(JSON.stringify(fresh));
    setEditingVersion(null);
    setIsNew(true);
    setDetailsOpen(true);
  };

  const saveRule = async (e, forceOverwrite = false) => {
    if (e?.preventDefault) e.preventDefault();
    if (!editingRule || !isDraftMode) return;
    setBusy(true);
    setError(null);
    setMessage(null);
    setStaleConflict(null);
    try {
      if (isNew) {
        const res = await api.post(`/rule-sets/${ruleSetId}/draft/rules`, { rule: editingRule });
        const last = res.rules?.[res.rules.length - 1];
        setIsNew(false);
        if (last) {
          const cloned = JSON.parse(JSON.stringify(last.rule));
          setSelectedUuid(last.uuid);
          setEditingRule(cloned);
          setBaselineJson(JSON.stringify(cloned));
          setEditingVersion(last.version);
        }
        setMessage('Rule added to draft.');
      } else {
        const res = await api.put(`/rule-sets/${ruleSetId}/draft/rules/${selectedUuid}`, {
          rule: editingRule,
          expectedVersion: forceOverwrite ? null : editingVersion
        });
        const updated = res.rules?.find((r) => r.uuid === selectedUuid);
        if (updated) setEditingVersion(updated.version);
        setBaselineJson(JSON.stringify(editingRule));
        setMessage(forceOverwrite ? 'Rule saved (overwrote newer version).' : 'Rule saved.');
      }
      await onReload();
    } catch (err) {
      if (err.status === 409 || /modified by another session/i.test(err.message || '')) {
        setStaleConflict(err.message || 'This rule was modified by another session.');
      } else {
        setError(err.message);
      }
    } finally {
      setBusy(false);
    }
  };
  saveRuleRef.current = saveRule;

  // Power-user keyboard navigation: / or Cmd/Ctrl+K search, Up/Down navigate rules, Cmd/Ctrl+S save
  React.useEffect(() => {
    const onKeyDown = (e) => {
      const tag = e.target?.tagName;
      const inInput = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || e.target?.isContentEditable;
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault(); searchRef.current?.focus(); searchRef.current?.select(); return;
      }
      if (e.key === '/' && !inInput && !e.metaKey && !e.ctrlKey && !e.altKey) {
        e.preventDefault(); searchRef.current?.focus(); return;
      }
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 's' && isDraftMode && editingRule) {
        e.preventDefault(); saveRuleRef.current?.(); return;
      }
      if (e.altKey && (e.key === 'ArrowUp' || e.key === 'ArrowDown') && isDraftMode && selectedUuid && !isNew) {
        e.preventDefault();
        moveRuleRef.current?.(selectedUuid, e.key === 'ArrowUp' ? 'UP' : 'DOWN', null);
        return;
      }
      if ((e.key === 'ArrowDown' || e.key === 'ArrowUp') && !inInput && !e.altKey && !isDirty && filteredRules.length > 0) {
        e.preventDefault();
        const curIdx = filteredRules.findIndex((x) => x.item.uuid === selectedUuid);
        const delta = e.key === 'ArrowDown' ? 1 : -1;
        const nextIdx = curIdx === -1 ? 0 : Math.max(0, Math.min(filteredRules.length - 1, curIdx + delta));
        if (filteredRules[nextIdx]) selectItem(filteredRules[nextIdx].item);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [filteredRules, selectedUuid, selectItem, isDraftMode, editingRule, isDirty, isNew]);

  const duplicateRule = async (uuid) => {
    setBusy(true); setError(null);
    try { await api.post(`/rule-sets/${ruleSetId}/draft/rules/${uuid}/duplicate`); await onReload(); setMessage('Rule duplicated.'); }
    catch (err) { setError(err.message); } finally { setBusy(false); }
  };

  const deleteRule = async (uuid) => {
    if (!window.confirm('Remove this rule from the draft?')) return;
    setBusy(true); setError(null);
    try {
      await api.del(`/rule-sets/${ruleSetId}/draft/rules/${uuid}`);
      if (selectedUuid === uuid) { setSelectedUuid(null); setEditingRule(null); }
      await onReload();
      setMessage('Rule removed.');
    } catch (err) { setError(err.message); } finally { setBusy(false); }
  };

  const moveRule = async (uuid, direction, targetPosition) => {
    const prevUuids = displayRules.map((r) => r.uuid);
    const cur = displayRules.find((r) => r.uuid === uuid);
    const fromPos = cur?.position;
    const toPos = direction === 'UP'
      ? Math.max(1, (fromPos || 1) - 1)
      : direction === 'DOWN'
        ? Math.min(displayRules.length, (fromPos || 1) + 1)
        : Math.max(1, Math.min(displayRules.length, Number(targetPosition) || 1));
    if (fromPos != null && toPos === fromPos) {
      setMoveModal(null);
      return;
    }
    setBusy(true); setError(null); setMessage(null);
    try {
      await api.post(`/rule-sets/${ruleSetId}/draft/move`, { ruleUuid: uuid, direction, targetPosition: toPos });
      setMoveModal(null);
      await onReload();
      const label = `Moved "${cur?.name || 'Rule'}" from pos ${fromPos} → ${toPos}.`;
      setLastOrderUndo({ previousUuids: prevUuids, label });
      setMessage(label);
    } catch (err) { setError(err.message); } finally { setBusy(false); }
  };
  moveRuleRef.current = moveRule;

  const moveBlock = async (uuids, targetPosition, blockLabel) => {
    if (!uuids?.length) return;
    const prevUuids = displayRules.map((r) => r.uuid);
    const clamped = Math.max(1, Math.min(displayRules.length, Number(targetPosition) || 1));
    setBusy(true); setError(null); setMessage(null);
    try {
      await api.post(`/rule-sets/${ruleSetId}/draft/move-block`, {
        ruleUuids: uuids,
        targetPosition: clamped
      });
      setFolderMoveKey(null);
      setBulkPosText('');
      await onReload();
      const label = `Moved ${blockLabel || `${uuids.length} rule(s)`} as a block to pos ${clamped}.`;
      setLastOrderUndo({ previousUuids: prevUuids, label });
      setMessage(label);
    } catch (err) { setError(err.message); } finally { setBusy(false); }
  };

  const undoLastOrder = async () => {
    if (!lastOrderUndo?.previousUuids?.length) return;
    setBusy(true); setError(null);
    try {
      await api.post(`/rule-sets/${ruleSetId}/draft/reorder`, {
        orderedRuleUuids: lastOrderUndo.previousUuids
      });
      setLastOrderUndo(null);
      await onReload();
      setMessage('Restored previous rule order.');
    } catch (err) { setError(err.message); } finally { setBusy(false); }
  };

  const moveRuleToGroup = async (uuid, groupName, placeInGroupBlock = true) => {
    setBusy(true); setError(null); setMessage(null);
    const clean = normalizeGroupName(groupName);
    try {
      await api.post(`/rule-sets/${ruleSetId}/draft/move-to-group`, {
        ruleUuid: uuid,
        group: clean,
        placeInGroupBlock
      });
      setMoveModal(null);
      if (clean) {
        setOpenFolders((prev) => new Set([...prev, clean.toLowerCase()]));
      }
      await onReload();
      setMessage(clean ? `Moved rule to group "${clean}".` : 'Moved rule to Ungrouped.');
    } catch (err) { setError(err.message); } finally { setBusy(false); }
  };

  const gatherGroup = async (groupName) => {
    const prevUuids = displayRules.map((r) => r.uuid);
    setBusy(true); setError(null); setMessage(null);
    try {
      await api.post(`/rule-sets/${ruleSetId}/draft/groups/gather`, { group: groupName });
      await onReload();
      const label = `Gathered all rules of "${groupName}" into one contiguous execution block.`;
      setLastOrderUndo({ previousUuids: prevUuids, label });
      setMessage(label);
    } catch (err) { setError(err.message); } finally { setBusy(false); }
  };

  const renameGroup = async (folder) => {
    const next = window.prompt(`Rename group "${folder.name}" to:`, folder.name);
    if (!next || !next.trim() || next.trim() === folder.name) return;
    const clean = next.trim();
    const uuids = displayRules
      .filter((r) => normalizeGroupName(r.rule?.group)?.toLowerCase() === folder.key)
      .map((r) => r.uuid);
    if (uuids.length === 0) {
      setCustomGroups((prev) => prev.map((g) => (g.toLowerCase() === folder.key ? clean : g)));
      return;
    }
    setBusy(true); setError(null); setMessage(null);
    try {
      await api.post(`/rule-sets/${ruleSetId}/draft/bulk`, { ruleUuids: uuids, action: 'SET_GROUP', group: clean });
      setOpenFolders((prev) => {
        const n = new Set(prev);
        n.delete(folder.key);
        n.add(clean.toLowerCase());
        return n;
      });
      await onReload();
      setMessage(`Renamed group "${folder.name}" to "${clean}" (${uuids.length} rules).`);
    } catch (err) { setError(err.message); } finally { setBusy(false); }
  };

  const toggleFolder = (key) => {
    setOpenFolders((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key); else next.add(key);
      return next;
    });
  };

  const addCustomGroup = (e) => {
    e.preventDefault();
    const clean = normalizeGroupName(newGroupName);
    if (!clean) return;
    setCustomGroups((prev) => (prev.some((g) => g.toLowerCase() === clean.toLowerCase()) ? prev : [...prev, clean]));
    setOpenFolders((prev) => new Set([...prev, clean.toLowerCase()]));
    setNewGroupName('');
    setCreatingGroup(false);
    setMessage(`Group "${clean}" created. Drag any rule onto it or use Move → Group.`);
  };

  const toggleSelectUuid = (uuid) => {
    setSelectedSet((prev) => {
      const next = new Set(prev);
      if (next.has(uuid)) next.delete(uuid); else next.add(uuid);
      return next;
    });
  };

  const runBulkAction = async (action, groupOverride) => {
    const uuids = Array.from(selectedSet);
    if (!uuids.length) return;
    if (action === 'DELETE' && !window.confirm(`Remove ${uuids.length} selected rule(s)?`)) return;
    setBusy(true); setError(null); setMessage(null);
    try {
      const res = await api.post(`/rule-sets/${ruleSetId}/draft/bulk`, { ruleUuids: uuids, action, group: groupOverride ?? null });
      setSelectedSet(new Set());
      if (action === 'DELETE' && selectedUuid && uuids.includes(selectedUuid)) { setSelectedUuid(null); setEditingRule(null); }
      await onReload();
      setMessage(`Updated ${res.affectedCount} rule(s).`);
    } catch (err) { setError(err.message); } finally { setBusy(false); }
  };

  const updateCondition = (idx, patch) => {
    setEditingRule((prev) => {
      const next = [...prev.conditions];
      next[idx] = { ...next[idx], ...patch };
      return { ...prev, conditions: next };
    });
  };

  const handlePromoteToList = async (e) => {
    e.preventDefault();
    if (!promoteModal) return;
    setBusy(true); setError(null);
    try {
      const created = await api.post('/lists', {
        tenantId: workspace.tenantId,
        name: promoteModal.name,
        matchMode: promoteModal.matchMode,
        values: promoteModal.values
      });
      updateCondition(promoteModal.condIndex, {
        operator: 'IN_LIST',
        value: { kind: 'listRef', listId: created.id, listName: created.name }
      });
      setPromoteModal(null);
      await onReload();
      setMessage(`Created managed list "${created.name}" and linked condition.`);
    } catch (err) { setError(err.message); } finally { setBusy(false); }
  };

  const downloadFile = (filename, content, mime) => {
    const blob = new Blob([content], { type: mime });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url; a.download = filename; a.click();
    URL.revokeObjectURL(url);
  };

  const exportPromotionBundle = async () => {
    try {
      const bundle = await api.get(`/rule-sets/${ruleSetId}/export?draft=${isDraftMode}`);
      const slug = String(workspace.name || 'rule-set').toLowerCase().replace(/[^a-z0-9]+/g, '-');
      downloadFile(`${slug}-bundle.json`, JSON.stringify(bundle, null, 2), 'application/json;charset=utf-8');
      setMessage(`Exported promotion bundle (${bundle.ruleCount} rules, ${bundle.listCount} list(s)).`);
    } catch (err) { setError(err.message); }
  };

  const exportAuditCsv = () => {
    const csv = buildAuditCsv(displayRules, variables, decisionVariable, lists);
    const slug = String(workspace.name || 'rule-set').toLowerCase().replace(/[^a-z0-9]+/g, '-');
    downloadFile(`${slug}-audit.csv`, csv, 'text/csv;charset=utf-8');
    setMessage(`Exported audit CSV (${displayRules.length} rules).`);
  };

  const selectedEntry = displayRules.find((r) => r.uuid === selectedUuid);
  const selectedDec = editingRule ? resolveRuleDecision(editingRule, decisionVariable) : null;
  const condCount = (editingRule?.conditions || []).length;
  const logicFormula = condCount === 0
    ? 'ALWAYS (FALLBACK)'
    : Array.from({ length: Math.min(condCount, 8) }, (_, i) => LOGIC_LETTERS[i]).join(' AND ')
      + (condCount > 8 ? ` AND … (+${condCount - 8})` : '');

  return (
    <div>
      {error && <div className="rm-alert rm-alert--error">{error}</div>}
      {message && (
        <div className="rm-alert rm-alert--ok" style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
          <span>{message}</span>
          {lastOrderUndo && isDraftMode && (
            <button type="button" className="rm-btn rm-btn--xs" disabled={busy} onClick={undoLastOrder}>
              <RotateCcw size={11} /> Undo order
            </button>
          )}
        </div>
      )}
      {staleConflict && (
        <div className="rm-alert rm-alert--warn" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
          <span><strong>Version conflict:</strong> {staleConflict}</span>
          <div className="rm-actions">
            <button type="button" className="rm-btn rm-btn--sm" onClick={async () => { setStaleConflict(null); await onReload(); }}>Reload latest</button>
            <button type="button" className="rm-btn rm-btn--sm rm-btn--danger" onClick={() => saveRule(null, true)}>Force overwrite</button>
          </div>
        </div>
      )}

      {isDraftMode && bulkMode && (
        <div className="rm-bulk-bar">
          <strong>{selectedSet.size} selected</strong>
          <button type="button" className="rm-btn rm-btn--sm" onClick={() => setSelectedSet(new Set(filteredRules.map((x) => x.item.uuid)))}>
            Select filtered ({filteredRules.length})
          </button>
          <button type="button" className="rm-btn rm-btn--sm" onClick={() => setSelectedSet(new Set())}>Clear</button>
          <button type="button" className="rm-btn rm-btn--sm" disabled={busy || !selectedSet.size} onClick={() => runBulkAction('ACTIVATE')}>Activate</button>
          <button type="button" className="rm-btn rm-btn--sm" disabled={busy || !selectedSet.size} onClick={() => runBulkAction('DEACTIVATE')}>Deactivate</button>
          <button type="button" className="rm-btn rm-btn--sm" disabled={busy || !selectedSet.size} onClick={() => runBulkAction('SET_SHADOW')}><Eye size={12} /> Shadow</button>
          <button type="button" className="rm-btn rm-btn--sm" disabled={busy || !selectedSet.size} onClick={() => runBulkAction('CLEAR_SHADOW')}>Enforce</button>
          <input className="rm-input" style={{ width: 120, height: 26, fontSize: 12 }} list="rm-rule-groups" placeholder="Group…"
            value={bulkGroupText} onChange={(e) => setBulkGroupText(e.target.value)} />
          <button type="button" className="rm-btn rm-btn--sm" disabled={busy || !selectedSet.size} onClick={() => runBulkAction('SET_GROUP', bulkGroupText)}>
            <Folder size={12} /> Set group
          </button>
          <input
            className="rm-input"
            type="number"
            min={1}
            max={displayRules.length}
            style={{ width: 72, height: 26, fontSize: 12 }}
            placeholder="Pos…"
            value={bulkPosText}
            onChange={(e) => setBulkPosText(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && bulkPosText && selectedSet.size) {
                e.preventDefault();
                moveBlock(Array.from(selectedSet), Number(bulkPosText));
              }
            }}
          />
          <button
            type="button"
            className="rm-btn rm-btn--sm"
            disabled={busy || !selectedSet.size || !bulkPosText}
            onClick={() => moveBlock(Array.from(selectedSet), Number(bulkPosText))}
          >
            <ArrowUpDown size={12} /> Move block
          </button>
          <button type="button" className="rm-btn rm-btn--sm rm-btn--danger" disabled={busy || !selectedSet.size} onClick={() => runBulkAction('DELETE')}>
            <Trash2 size={12} /> Delete
          </button>
        </div>
      )}

      <datalist id="rm-rule-groups">
        {availableGroups.map((g) => <option key={g.name} value={g.name} />)}
      </datalist>

      {viewMode === 'table' ? (
        <div>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, gap: 8, flexWrap: 'wrap' }}>
            <div className="rm-search-wrap" style={{ width: 320 }}>
              <Search size={13} style={{ color: 'var(--rm-muted)' }} />
              <input ref={searchRef} placeholder="Search rules, values, fields, #number..." value={search} onChange={(e) => setSearch(e.target.value)} />
              <span className="rm-mono" style={{ fontSize: 11, color: 'var(--rm-muted)' }}>{filteredRules.length}/{displayRules.length}</span>
            </div>
            <div className="rm-actions">
              <div className="rm-seg" role="group">
                <button type="button" aria-pressed={false} onClick={() => setViewMode('editor')}>Editor</button>
                <button type="button" aria-pressed={true} onClick={() => setViewMode('table')}><Table2 size={12} /> Table</button>
              </div>
              <button type="button" className="rm-btn rm-btn--sm" onClick={exportPromotionBundle}><Download size={12} /> Bundle</button>
              <button type="button" className="rm-btn rm-btn--sm" onClick={exportAuditCsv}><Download size={12} /> Audit CSV</button>
            </div>
          </div>
          <DecisionTableView
            filteredRules={filteredRules}
            variables={inputVars}
            lists={lists}
            isDraftMode={isDraftMode}
            totalRules={displayRules.length}
            onOpenRule={(item) => { selectItem(item); setViewMode('editor'); }}
            onMoveToPosition={(uuid, targetPos) => moveRule(uuid, 'TO_POSITION', targetPos)}
          />
        </div>
      ) : (
        /* Foundry Screen 1: 3-Column Master / Rule / Fields-in-use */
        <div className="rm-rules-grid" style={{ '--rm-rules-rail-w': `${railWidth}px` }}>
          {/* LEFT RAIL: Search + Action Filter Chips + Hairline Rule List */}
          <section className="rm-panel rm-panel--flush" aria-label="Rules">
            <div
              className={`rm-rail-resizer ${resizingRail ? 'rm-rail-resizer--active' : ''}`}
              onMouseDown={startRailResize}
              onDoubleClick={() => {
                setRailWidth(420);
                try { localStorage.setItem('rm_rules_rail_w', '420'); } catch { /* ignore */ }
              }}
              title="Drag to resize rule list width (double-click to reset)"
            />
            <div className="rm-panel-head" style={{ flexDirection: 'column', alignItems: 'stretch', gap: 7 }}>
              <div className="rm-search-wrap">
                <Search size={13} style={{ color: 'var(--rm-muted)', flexShrink: 0 }} />
                <input ref={searchRef} placeholder="Search names, values, fields…"
                  value={search} onChange={(e) => setSearch(e.target.value)} />
                <span className="rm-mono" style={{ fontSize: 11, color: 'var(--rm-muted)', whiteSpace: 'nowrap' }}>
                  {filteredRules.length} of {displayRules.length}
                </span>
              </div>

              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4, alignItems: 'center' }}>
                <button type="button" className={`rm-pill ${!actionFilter ? 'rm-pill--active' : ''}`}
                  onClick={() => setActionFilter('')}>
                  All <span style={{ opacity: 0.7 }}>{displayRules.length}</span>
                </button>
                {actionChips.map((a) => (
                  <button key={a.techValue} type="button"
                    className={`rm-pill ${actionFilter === a.techValue ? 'rm-pill--active' : ''}`}
                    onClick={() => setActionFilter(actionFilter === a.techValue ? '' : a.techValue)}>
                    {a.label} <span style={{ opacity: 0.7 }}>{a.count}</span>
                  </button>
                ))}
                {actionChips.length > 0 && (
                  <HelpTip
                    title="Decision filter (template-driven)"
                    text={`Generated automatically from this template's Decision output ("${decisionVariable?.name || 'Decision'}"). Edit options, labels and colours in Templates → Outputs & actions.`}
                  />
                )}
              </div>

              <div style={{ display: 'flex', alignItems: 'center', gap: 5, flexWrap: 'wrap' }}>
                <div className="rm-seg" role="group" aria-label="Rule list layout">
                  <button
                    type="button"
                    style={{ height: 22, padding: '0 6px', fontSize: 11 }}
                    aria-pressed={String(listLayout === 'sequential')}
                    onClick={() => setListLayout('sequential')}
                    title="Sequential execution order (1..N)"
                  >
                    <ListOrdered size={11} /> 1..N
                  </button>
                  <button
                    type="button"
                    style={{ height: 22, padding: '0 6px', fontSize: 11 }}
                    aria-pressed={String(listLayout === 'groups')}
                    onClick={() => setListLayout('groups')}
                    title="Group by folder"
                  >
                    <Folder size={11} /> Groups
                  </button>
                </div>
                <div className="rm-seg" role="group" aria-label="Status filter">
                  <button type="button" style={{ height: 22, padding: '0 5px', fontSize: 11 }} aria-pressed={String(statusFilter === 'all')} onClick={() => setStatusFilter('all')}>All</button>
                  <button type="button" style={{ height: 22, padding: '0 5px', fontSize: 11 }} aria-pressed={String(statusFilter === 'active')} onClick={() => setStatusFilter('active')}>Active</button>
                  <button type="button" style={{ height: 22, padding: '0 5px', fontSize: 11 }} aria-pressed={String(statusFilter === 'inactive')} onClick={() => setStatusFilter('inactive')}>Off</button>
                </div>
                {listLayout === 'sequential' && availableGroups.length > 0 && (
                  <select className="rm-select" style={{ height: 22, fontSize: 11, width: 'auto', flex: '1 1 84px', padding: '0 5px' }}
                    value={groupFilter} onChange={(e) => setGroupFilter(e.target.value)}>
                    <option value="">All groups</option>
                    {availableGroups.map((g) => <option key={g.name} value={g.name}>{g.name} ({g.count})</option>)}
                    <option value="__ungrouped__">Ungrouped</option>
                  </select>
                )}
                <button type="button" className="rm-btn rm-btn--sm" style={{ height: 22, padding: '0 6px', fontSize: 11 }}
                  onClick={() => setViewMode('table')} title="Decision table view">
                  <Table2 size={11} /> Table
                </button>
                {isDraftMode && (
                  <button type="button" className={`rm-btn rm-btn--sm ${bulkMode ? 'rm-pill--active' : ''}`}
                    style={{ height: 22, padding: '0 6px', fontSize: 11 }}
                    onClick={() => { setBulkMode((b) => !b); setSelectedSet(new Set()); }}>
                    <CheckSquare size={11} /> Bulk
                  </button>
                )}
              </div>
            </div>

            {listLayout === 'groups' && (
              <div className="rm-folder-bar">
                <span style={{ color: 'var(--rm-muted)', fontVariantNumeric: 'tabular-nums' }}>
                  {groupFolders.length} folder{groupFolders.length === 1 ? '' : 's'}
                </span>
                <button
                  type="button"
                  className="rm-btn rm-btn--xs"
                  style={{ height: 20, fontSize: 11, padding: '0 6px' }}
                  onClick={() => {
                    const allOpen = groupFolders.length > 0 && groupFolders.every((f) => openFolders.has(f.key));
                    setOpenFolders(allOpen ? new Set() : new Set(groupFolders.map((f) => f.key)));
                  }}
                >
                  {groupFolders.length > 0 && groupFolders.every((f) => openFolders.has(f.key)) ? 'Collapse all' : 'Expand all'}
                </button>
                <div style={{ flex: '1 1 auto' }} />
                {isDraftMode && !creatingGroup && (
                  <button
                    type="button"
                    className="rm-btn rm-btn--xs"
                    style={{ height: 20, fontSize: 11, padding: '0 6px' }}
                    onClick={() => setCreatingGroup(true)}
                  >
                    <Plus size={11} /> New group
                  </button>
                )}
              </div>
            )}

            {listLayout === 'groups' && creatingGroup && isDraftMode && (
              <form
                onSubmit={addCustomGroup}
                style={{ display: 'flex', gap: 4, padding: '6px 10px', borderBottom: '1px solid var(--rm-border)', background: 'var(--rm-accent-soft)' }}
              >
                <input
                  className="rm-input"
                  style={{ height: 24, fontSize: 12 }}
                  placeholder="New group name…"
                  value={newGroupName}
                  onChange={(e) => setNewGroupName(e.target.value)}
                  autoFocus
                />
                <button type="submit" className="rm-btn rm-btn--primary rm-btn--xs">Add</button>
                <button type="button" className="rm-btn rm-btn--xs" onClick={() => { setCreatingGroup(false); setNewGroupName(''); }}>
                  <X size={11} />
                </button>
              </form>
            )}

            <div
              className="rm-flat-list"
              onMouseLeave={() => setHoverRuleTip(null)}
              onScroll={(e) => {
                setHoverRuleTip(null);
                const el = e.currentTarget;
                if (listLayout === 'sequential' && renderLimit < filteredRules.length && el.scrollTop + el.clientHeight >= el.scrollHeight - 160) {
                  setRenderLimit((n) => Math.min(filteredRules.length, n + 120));
                }
              }}
            >
              {filteredRules.length === 0 && customGroups.length === 0 && (
                <div style={{ padding: '24px 14px', color: 'var(--rm-muted)', fontSize: 12 }}>
                  <div style={{ fontWeight: 600, color: 'var(--rm-text)', marginBottom: 2 }}>No rule matches</div>
                  Names, values, fields, references and managed lists were searched.
                </div>
              )}

              {listLayout === 'groups' ? (
                groupFolders.map((folder) => {
                  const isOpen = Boolean(search.trim()) || openFolders.has(folder.key);
                  const isDragOver = dragOverFolder === folder.key;
                  const posRange = folder.minPos == null
                    ? 'empty'
                    : folder.minPos === folder.maxPos
                      ? `pos ${folder.minPos}`
                      : `pos ${folder.minPos}–${folder.maxPos}`;

                  return (
                    <div key={folder.key}>
                      <button
                        type="button"
                        className={`rm-folder-row ${isDragOver ? 'rm-folder-row--dragover' : ''}`}
                        aria-expanded={String(isOpen)}
                        onClick={() => toggleFolder(folder.key)}
                        onDragOver={(e) => {
                          if (!isDraftMode) return;
                          e.preventDefault();
                          if (dragOverFolder !== folder.key) setDragOverFolder(folder.key);
                        }}
                        onDragLeave={() => { if (dragOverFolder === folder.key) setDragOverFolder(null); }}
                        onDrop={(e) => {
                          e.preventDefault();
                          setDragOverFolder(null);
                          if (isDraftMode && dragUuid) {
                            moveRuleToGroup(dragUuid, folder.isUngrouped ? null : folder.name, !folder.isUngrouped);
                            setDragUuid(null);
                          }
                        }}
                      >
                        {isOpen ? <ChevronDown size={13} style={{ color: 'var(--rm-muted)', flexShrink: 0 }} /> : <ChevronRight size={13} style={{ color: 'var(--rm-muted)', flexShrink: 0 }} />}
                        {isOpen ? <FolderOpen size={13} style={{ color: 'var(--rm-accent)', flexShrink: 0 }} /> : <Folder size={13} style={{ color: 'var(--rm-muted)', flexShrink: 0 }} />}
                        <span style={{ flex: 1, minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', fontStyle: folder.isUngrouped ? 'italic' : 'normal' }}>
                          {folder.name}
                        </span>
                        {folder.split && (
                          <span className="rm-badge rm-badge--warn" style={{ fontSize: 9 }} title="Rules in this group appear at non-contiguous execution positions">
                            split
                          </span>
                        )}
                        <span className="rm-mono" style={{ fontSize: 10.5, color: 'var(--rm-muted)', flexShrink: 0 }}>
                          {posRange}
                        </span>
                        <span className="rm-badge" style={{ fontVariantNumeric: 'tabular-nums' }}>
                          {folder.count}
                        </span>
                      </button>

                      {isOpen && (
                        <div>
                          {isDraftMode && (
                            <div className="rm-folder-actions">
                              {folder.items.length > 0 && (
                                <button
                                  type="button"
                                  className="rm-btn rm-btn--xs"
                                  style={{ height: 20, fontSize: 10.5, padding: '0 6px' }}
                                  onClick={() => {
                                    setBulkMode(true);
                                    setSelectedSet((prev) => {
                                      const next = new Set(prev);
                                      folder.items.forEach((it) => next.add(it.uuid));
                                      return next;
                                    });
                                  }}
                                >
                                  <CheckSquare size={10} /> Select ({folder.items.length})
                                </button>
                              )}
                              {!folder.isUngrouped && (
                                <button
                                  type="button"
                                  className="rm-btn rm-btn--xs"
                                  style={{ height: 20, fontSize: 10.5, padding: '0 6px' }}
                                  onClick={() => renameGroup(folder)}
                                >
                                  <Pencil size={10} /> Rename
                                </button>
                              )}
                              {folder.items.length > 0 && (
                                folderMoveKey === folder.key ? (
                                  <span style={{ display: 'inline-flex', alignItems: 'center', gap: 3 }}>
                                    <input
                                      className="rm-pos-input"
                                      type="number"
                                      min={1}
                                      max={displayRules.length}
                                      value={folderMovePos}
                                      autoFocus
                                      onChange={(e) => setFolderMovePos(e.target.value)}
                                      onKeyDown={(e) => {
                                        if (e.key === 'Escape') setFolderMoveKey(null);
                                        if (e.key === 'Enter') {
                                          e.preventDefault();
                                          moveBlock(folder.items.map((it) => it.uuid), Number(folderMovePos), `group "${folder.name}"`);
                                        }
                                      }}
                                    />
                                    <button
                                      type="button"
                                      className="rm-btn rm-btn--primary rm-btn--xs"
                                      style={{ height: 20, fontSize: 10.5, padding: '0 6px' }}
                                      onClick={() => moveBlock(folder.items.map((it) => it.uuid), Number(folderMovePos), `group "${folder.name}"`)}
                                    >
                                      Go
                                    </button>
                                    <button type="button" className="rm-btn rm-btn--xs" style={{ height: 20, padding: '0 4px' }} onClick={() => setFolderMoveKey(null)}>
                                      <X size={10} />
                                    </button>
                                  </span>
                                ) : (
                                  <button
                                    type="button"
                                    className="rm-btn rm-btn--xs"
                                    style={{ height: 20, fontSize: 10.5, padding: '0 6px' }}
                                    onClick={() => { setFolderMoveKey(folder.key); setFolderMovePos(String(folder.minPos || 1)); }}
                                    title="Move all rules of this folder as one block to a target position"
                                  >
                                    <ArrowUpDown size={10} /> To pos
                                  </button>
                                )
                              )}
                              {folder.split && (
                                <button
                                  type="button"
                                  className="rm-btn rm-btn--xs"
                                  style={{ height: 20, fontSize: 10.5, padding: '0 6px', borderColor: 'var(--cs-warn)', color: 'var(--cs-warn-ink)' }}
                                  onClick={() => gatherGroup(folder.name)}
                                  title="Move all rules of this group together into one contiguous execution block"
                                >
                                  <Layers size={10} /> Keep together
                                </button>
                              )}
                              <div style={{ flex: '1 1 auto' }} />
                            </div>
                          )}

                          {folder.items.length === 0 && (
                            <div
                              style={{ padding: '10px 22px', fontSize: 11.5, color: 'var(--rm-muted)', borderBottom: '1px solid var(--rm-border)' }}
                              onDragOver={(e) => { if (isDraftMode) { e.preventDefault(); setDragOverFolder(folder.key); } }}
                              onDrop={(e) => {
                                e.preventDefault();
                                setDragOverFolder(null);
                                if (isDraftMode && dragUuid) {
                                  moveRuleToGroup(dragUuid, folder.isUngrouped ? null : folder.name, !folder.isUngrouped);
                                  setDragUuid(null);
                                }
                              }}
                            >
                              Empty folder — drag any rule onto this group or use Move → Group.
                            </div>
                          )}

                          {folder.items.map((item) => {
                            const entry = filteredByUuid.get(item.uuid);
                            const dec = entry?.dec;
                            const matches = entry?.matches || [];
                            const selected = !isNew && selectedUuid === item.uuid;
                            const checked = selectedSet.has(item.uuid);
                            const bestHit = matches[0];
                            const expiry = expiryStatus(item.rule?.reviewBy);
                            const isTypo = bestHit && bestHit.score < 70;
                            return (
                              <div
                                key={item.uuid}
                                title={item.name}
                                onMouseEnter={(e) => showRuleHoverTip(e, item, dec)}
                                onMouseLeave={() => setHoverRuleTip(null)}
                                draggable={isDraftMode && !bulkMode}
                                onDragStart={() => { setHoverRuleTip(null); setDragUuid(item.uuid); }}
                                onDragEnd={() => { setDragUuid(null); setDragOverFolder(null); }}
                                className={`rm-flat-row rm-flat-row--nested ${selected ? 'rm-flat-row--selected' : ''} ${item.active === false ? 'rm-flat-row--inactive' : ''}`}
                                onClick={() => (bulkMode ? toggleSelectUuid(item.uuid) : selectItem(item))}
                              >
                                <div style={{ display: 'flex', alignItems: 'center', gap: 5, minWidth: 0 }}>
                                  {bulkMode && (
                                    <input type="checkbox" checked={checked} onChange={() => toggleSelectUuid(item.uuid)} onClick={(e) => e.stopPropagation()} />
                                  )}
                                  {isDraftMode && !bulkMode && <GripVertical size={12} style={{ opacity: 0.35, flexShrink: 0 }} />}
                                  <InlinePositionBadge
                                    uuid={item.uuid}
                                    position={item.position}
                                    total={displayRules.length}
                                    displayRules={displayRules}
                                    editable={isDraftMode && !bulkMode}
                                    onCommit={(u, targetPos) => moveRule(u, 'TO_POSITION', targetPos)}
                                  />
                                  {item.ruleNumber != null && (
                                    <span className="rm-mono" style={{ fontSize: 10.5, color: 'var(--rm-muted)', opacity: 0.72, flexShrink: 0 }}>#{item.ruleNumber}</span>
                                  )}
                                  <span title={item.name} style={{ flex: 1, minWidth: 0, fontWeight: 600, fontSize: 12.5, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                                    <HighlightedText text={item.name} query={search} />
                                  </span>
                                  <span style={{ fontSize: 11, color: 'var(--rm-muted)', flexShrink: 0, fontVariantNumeric: 'tabular-nums' }}>
                                    {(item.rule?.conditions || []).length} cond.
                                  </span>
                                  {dec && <span className={`rm-badge ${meaningBadgeClass(dec.meaning)}`}>{dec.label}</span>}
                                </div>

                                {(item.rule?.shadowOnly || expiry) && (
                                  <div style={{ display: 'flex', gap: 4, alignItems: 'center', paddingLeft: 28, flexWrap: 'wrap' }}>
                                    {item.rule?.shadowOnly && <span className="rm-badge rm-badge--accent" style={{ fontSize: 9 }}>Shadow</span>}
                                    {expiry && (
                                      <span className={`rm-badge ${expiry.tone}`} style={{ fontSize: 9 }}>
                                        <CalendarClock size={9} /> {expiry.label}
                                      </span>
                                    )}
                                  </div>
                                )}

                                {bestHit && bestHit.field !== 'name' && (
                                  <div style={{ display: 'flex', alignItems: 'center', gap: 5, paddingLeft: 28, fontSize: 11.5, color: 'var(--rm-muted)', minWidth: 0 }}>
                                    <span style={{ fontSize: 9.5, fontWeight: 600, textTransform: 'uppercase', padding: '0 4px', border: '1px solid var(--rm-border-strong)', borderRadius: 2, flexShrink: 0 }}>
                                      {bestHit.field.split(':')[0]}{isTypo ? ' ≈' : ''}
                                    </span>
                                    <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                                      <HighlightedText text={bestHit.snippet} query={search} />
                                    </span>
                                  </div>
                                )}
                              </div>
                            );
                          })}
                        </div>
                      )}
                    </div>
                  );
                })
              ) : (
                <>
                  {renderedRules.map(({ item, dec, matches }) => {
                    const selected = !isNew && selectedUuid === item.uuid;
                    const checked = selectedSet.has(item.uuid);
                    const bestHit = matches?.[0];
                    const expiry = expiryStatus(item.rule?.reviewBy);
                    const isTypo = bestHit && bestHit.score < 70;
                    return (
                      <div
                        key={item.uuid}
                        title={item.name}
                        onMouseEnter={(e) => showRuleHoverTip(e, item, dec)}
                        onMouseLeave={() => setHoverRuleTip(null)}
                        draggable={isDraftMode && !bulkMode}
                        onDragStart={() => { setHoverRuleTip(null); setDragUuid(item.uuid); }}
                        onDragOver={(e) => { if (isDraftMode && !bulkMode) e.preventDefault(); }}
                        onDrop={() => {
                          if (isDraftMode && !bulkMode && dragUuid && dragUuid !== item.uuid) moveRule(dragUuid, 'TO_POSITION', item.position);
                          setDragUuid(null);
                        }}
                        className={`rm-flat-row ${selected ? 'rm-flat-row--selected' : ''} ${item.active === false ? 'rm-flat-row--inactive' : ''}`}
                        onClick={() => (bulkMode ? toggleSelectUuid(item.uuid) : selectItem(item))}
                      >
                        <div style={{ display: 'flex', alignItems: 'center', gap: 5, minWidth: 0 }}>
                          {bulkMode && (
                            <input type="checkbox" checked={checked} onChange={() => toggleSelectUuid(item.uuid)} onClick={(e) => e.stopPropagation()} />
                          )}
                          {isDraftMode && !bulkMode && <GripVertical size={12} style={{ opacity: 0.35, flexShrink: 0 }} />}
                          <InlinePositionBadge
                            uuid={item.uuid}
                            position={item.position}
                            total={displayRules.length}
                            displayRules={displayRules}
                            editable={isDraftMode && !bulkMode}
                            onCommit={(u, targetPos) => moveRule(u, 'TO_POSITION', targetPos)}
                          />
                          {item.ruleNumber != null && (
                            <span className="rm-mono" style={{ fontSize: 10.5, color: 'var(--rm-muted)', opacity: 0.72, flexShrink: 0 }}>#{item.ruleNumber}</span>
                          )}
                          <span title={item.name} style={{ flex: 1, minWidth: 0, fontWeight: 600, fontSize: 12.5, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            <HighlightedText text={item.name} query={search} />
                          </span>
                          <span style={{ fontSize: 11, color: 'var(--rm-muted)', flexShrink: 0, fontVariantNumeric: 'tabular-nums' }}>
                            {(item.rule?.conditions || []).length} cond.
                          </span>
                          {dec && <span className={`rm-badge ${meaningBadgeClass(dec.meaning)}`}>{dec.label}</span>}
                        </div>

                        {(item.rule?.shadowOnly || expiry || item.rule?.group) && (
                          <div style={{ display: 'flex', gap: 4, alignItems: 'center', paddingLeft: 28, flexWrap: 'wrap' }}>
                            {item.rule?.shadowOnly && <span className="rm-badge rm-badge--accent" style={{ fontSize: 9 }}>Shadow</span>}
                            {expiry && (
                              <span className={`rm-badge ${expiry.tone}`} style={{ fontSize: 9 }}>
                                <CalendarClock size={9} /> {expiry.label}
                              </span>
                            )}
                            {item.rule?.group && <span style={{ fontSize: 10.5, color: 'var(--rm-muted)' }}>{item.rule.group}</span>}
                          </div>
                        )}

                        {bestHit && bestHit.field !== 'name' && (
                          <div style={{ display: 'flex', alignItems: 'center', gap: 5, paddingLeft: 28, fontSize: 11.5, color: 'var(--rm-muted)', minWidth: 0 }}>
                            <span style={{ fontSize: 9.5, fontWeight: 600, textTransform: 'uppercase', padding: '0 4px', border: '1px solid var(--rm-border-strong)', borderRadius: 2, flexShrink: 0 }}>
                              {bestHit.field.split(':')[0]}{isTypo ? ' ≈' : ''}
                            </span>
                            <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                              <HighlightedText text={bestHit.snippet} query={search} />
                            </span>
                          </div>
                        )}
                      </div>
                    );
                  })}
                  {renderLimit < filteredRules.length && (
                    <button type="button" className="rm-btn rm-btn--sm" style={{ margin: 8 }} onClick={() => setRenderLimit(filteredRules.length)}>
                      Show all {filteredRules.length} rules
                    </button>
                  )}
                </>
              )}
            </div>
          </section>

          {hoverRuleTip && !resizingRail && (
            <div
              className="rm-rule-hover-tip"
              role="tooltip"
              style={{ left: hoverRuleTip.x, top: hoverRuleTip.y }}
            >
              <div style={{ display: 'flex', alignItems: 'center', gap: 6, marginBottom: 3, flexWrap: 'wrap' }}>
                <span className="rm-mono" style={{ fontSize: 11, color: 'var(--rm-muted)' }}>
                  Pos {hoverRuleTip.position}{hoverRuleTip.ruleNumber != null ? ` · #${hoverRuleTip.ruleNumber}` : ''}
                </span>
                {hoverRuleTip.dec && (
                  <span className={`rm-badge ${meaningBadgeClass(hoverRuleTip.dec.meaning)}`} style={{ fontSize: 10 }}>
                    {hoverRuleTip.dec.label}
                  </span>
                )}
                {hoverRuleTip.group && (
                  <span style={{ fontSize: 11, color: 'var(--rm-muted)' }}>{hoverRuleTip.group}</span>
                )}
              </div>
              <div style={{ fontWeight: 600, wordBreak: 'break-word' }}>{hoverRuleTip.name}</div>
            </div>
          )}

          {/* CENTER PANEL: Foundry Rule Canvas (Header + IF Condition Cards + AND Dividers + THEN Strip) */}
          <section className="rm-panel rm-panel--flush" aria-label="Rule">
            {!editingRule ? (
              <div style={{ padding: 36, textAlign: 'center', color: 'var(--rm-muted)' }}>
                Select a rule on the left, or click <strong>New rule</strong>.
              </div>
            ) : (
              <form onSubmit={saveRule}>
                {/* Crisp Foundry Rule Header */}
                <div className="rm-panel-head">
                  {selectedEntry && (
                    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 3 }}>
                      <InlinePositionBadge
                        uuid={selectedEntry.uuid}
                        position={selectedEntry.position}
                        total={displayRules.length}
                        displayRules={displayRules}
                        editable={isDraftMode && !isNew}
                        variant="header"
                        onCommit={(u, targetPos) => moveRule(u, 'TO_POSITION', targetPos)}
                      />
                      {isDraftMode && !isNew && (
                        <>
                          <button
                            type="button"
                            className="rm-btn rm-btn--xs"
                            style={{ padding: '0 4px', height: 24 }}
                            disabled={busy || selectedEntry.position <= 1}
                            onClick={() => moveRule(selectedEntry.uuid, 'UP')}
                            title="Move up 1 position (Alt+↑)"
                            aria-label="Move rule up"
                          >
                            <ArrowUp size={11} />
                          </button>
                          <button
                            type="button"
                            className="rm-btn rm-btn--xs"
                            style={{ padding: '0 4px', height: 24 }}
                            disabled={busy || selectedEntry.position >= displayRules.length}
                            onClick={() => moveRule(selectedEntry.uuid, 'DOWN')}
                            title="Move down 1 position (Alt+↓)"
                            aria-label="Move rule down"
                          >
                            <ArrowDown size={11} />
                          </button>
                        </>
                      )}
                    </span>
                  )}
                  {editingRule.number != null && (
                    <span className="rm-mono" style={{ color: 'var(--rm-muted)', fontSize: 11 }} title="Reference rule number">
                      #{editingRule.number}
                    </span>
                  )}
                  <h2 style={{ margin: 0, fontSize: 14.5, fontWeight: 600, minWidth: 0, overflowWrap: 'anywhere' }}>
                    {isNew ? 'New rule' : (editingRule.name || 'Untitled rule')}
                  </h2>
                  {selectedDec && <span className={`rm-badge ${meaningBadgeClass(selectedDec.meaning)}`}>{selectedDec.label}</span>}
                  {editingRule.shadowOnly && <span className="rm-badge rm-badge--accent">SHADOW</span>}
                  {editingRule.active === false && <span className="rm-badge">INACTIVE</span>}
                  {isDraftMode && isDirty && <span className="rm-badge rm-badge--warn">UNSAVED</span>}

                  <div style={{ flex: '1 1 auto' }} />

                  <div className="rm-actions">
                    {!isNew && selectedUuid && (
                      <button type="button" className="rm-btn rm-btn--sm" onClick={() => setHistoryOpen(true)}>
                        <History size={12} /> History
                      </button>
                    )}
                    {isDraftMode ? (
                      <>
                        <GroupAssignButton
                          currentGroup={editingRule?.group || ''}
                          availableGroups={availableGroups}
                          isDraftMode={isDraftMode}
                          isNew={isNew}
                          onAssign={(grp, placeInBlock) => {
                            if (isNew || !selectedUuid) {
                              setEditingRule((prev) => ({ ...prev, group: grp }));
                            } else {
                              setEditingRule((prev) => ({ ...prev, group: grp }));
                              moveRuleToGroup(selectedUuid, grp, placeInBlock);
                            }
                          }}
                        />
                        {!isNew && selectedUuid && (
                          <>
                            <button type="button" className="rm-btn rm-btn--sm" onClick={() => setMoveModal({ uuid: selectedUuid, pos: selectedEntry?.position || 1, group: editingRule?.group || '' })}>
                              <ArrowUpDown size={12} /> Move…
                            </button>
                            <button type="button" className="rm-btn rm-btn--sm" onClick={() => duplicateRule(selectedUuid)}>
                              <Copy size={12} /> Duplicate
                            </button>
                            <button type="button" className="rm-btn rm-btn--sm rm-btn--danger" onClick={() => deleteRule(selectedUuid)} title="Delete rule">
                              <Trash2 size={12} />
                            </button>
                          </>
                        )}
                        <button type="button" className="rm-btn rm-btn--sm" onClick={() => setRecipeOpen(true)} title="Start from generic recipe">
                          <Wand2 size={12} /> Recipes
                        </button>
                        <button type="button" className="rm-btn rm-btn--sm" onClick={startNewRule}>
                          <Plus size={12} /> New
                        </button>
                        <button type="submit" className="rm-btn rm-btn--primary rm-btn--sm" disabled={busy}>
                          <Save size={12} /> {isNew ? 'Add' : 'Save'}
                        </button>
                      </>
                    ) : (
                      <>
                        <button type="button" className="rm-btn rm-btn--sm" onClick={exportPromotionBundle}><Download size={12} /> Bundle</button>
                        <button type="button" className="rm-btn rm-btn--sm" onClick={exportAuditCsv}><Download size={12} /> Audit CSV</button>
                      </>
                    )}
                  </div>
                </div>

                <div className="rm-panel-body" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
                  {/* Plain-language summary + Live Shadowing Check */}
                  {plainSummary && (
                    <div className="rm-summary-box" data-testid="rule-plain-summary">
                      {plainSummary}
                    </div>
                  )}

                  {shadowWarnings.length > 0 && (
                    <div className={`rm-alert ${shadowWarnings.some((w) => w.conflict) ? 'rm-alert--error' : 'rm-alert--warn'}`} style={{ marginBottom: 0 }}>
                      {shadowWarnings.map((w, i) => (
                        <div key={i} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                          <span style={{ fontSize: 12, display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                            <AlertTriangle size={13} /> {w.message}
                          </span>
                          {isDraftMode && !isNew && selectedUuid && w.blockingPosition >= 1 && (
                            <button type="button" className="rm-btn rm-btn--sm" onClick={() => moveRule(selectedUuid, 'TO_POSITION', w.blockingPosition)}>
                              Move before #{w.blockingPosition}
                            </button>
                          )}
                        </div>
                      ))}
                    </div>
                  )}

                  <fieldset disabled={!isDraftMode} style={{ border: 0, padding: 0, margin: 0, display: 'flex', flexDirection: 'column', gap: 12 }}>
                    {/* Editable Rule Name + compact metadata toggle when in draft */}
                    {(isDraftMode || detailsOpen || editingRule.description || editingRule.externalRef || editingRule.reviewBy) && (
                      <div style={{ display: 'flex', flexDirection: 'column', gap: 8, paddingBottom: 8, borderBottom: '1px solid var(--rm-border)' }}>
                        {isDraftMode && (
                          <div className="rm-grid rm-grid--4">
                            <div style={{ gridColumn: 'span 2' }}>
                              <label className="rm-label">Rule name *</label>
                              <input className="rm-input" required value={editingRule.name || ''}
                                onChange={(e) => setEditingRule({ ...editingRule, name: e.target.value })} />
                            </div>
                            <div>
                              <label className="rm-label">Number</label>
                              <input className="rm-input" type="number" value={editingRule.number ?? ''}
                                onChange={(e) => setEditingRule({ ...editingRule, number: e.target.value === '' ? null : Number(e.target.value) })} />
                            </div>
                            <div>
                              <label className="rm-label" style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                Review by
                                <HelpTip title="Scheduled review" text="Optional expiry date for temporary rules; Quality flags rules due within 7 days or past due." />
                              </label>
                              <input className="rm-input" type="date" value={editingRule.reviewBy || ''}
                                onChange={(e) => setEditingRule({ ...editingRule, reviewBy: e.target.value || null })} />
                            </div>
                          </div>
                        )}
                        <div style={{ display: 'flex', gap: 10, alignItems: 'flex-end', flexWrap: 'wrap', fontSize: 12 }}>
                          {isDraftMode ? (
                            <>
                              <div style={{ flex: '2 1 180px' }}>
                                <label className="rm-label">Description</label>
                                <input className="rm-input" style={{ height: 28 }} value={editingRule.description || ''}
                                  onChange={(e) => setEditingRule({ ...editingRule, description: e.target.value })} placeholder="Why this rule exists…" />
                              </div>
                              <div style={{ flex: '1 1 120px' }}>
                                <label className="rm-label">Group</label>
                                <input className="rm-input" style={{ height: 28 }} list="rm-rule-groups" value={editingRule.group || ''}
                                  onChange={(e) => setEditingRule({ ...editingRule, group: e.target.value || null })} placeholder="Folder / group…" />
                              </div>
                              <div style={{ flex: '1 1 100px' }}>
                                <label className="rm-label">External ref</label>
                                <input className="rm-input rm-mono" style={{ height: 28 }} value={editingRule.externalRef || ''}
                                  onChange={(e) => setEditingRule({ ...editingRule, externalRef: e.target.value || null })} placeholder="Ticket / Policy…" />
                              </div>
                              <div style={{ display: 'inline-flex', alignItems: 'center', gap: 10, height: 28 }}>
                                <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                  <input type="checkbox" checked={editingRule.active !== false}
                                    onChange={(e) => setEditingRule({ ...editingRule, active: e.target.checked })} /> Active
                                </label>
                                <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                  <input type="checkbox" checked={Boolean(editingRule.shadowOnly)}
                                    onChange={(e) => setEditingRule({ ...editingRule, shadowOnly: e.target.checked })} /> Shadow
                                  <HelpTip title="Shadow mode (observe only)" text="Records hits in Debugger, Replay, and Telemetry without applying actions or blocking later rules." />
                                </label>
                              </div>
                            </>
                          ) : (
                            <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', color: 'var(--rm-muted)' }}>
                              {editingRule.description && <span>{editingRule.description}</span>}
                              {editingRule.group && <span>Group: <strong style={{ color: 'var(--rm-text)' }}>{editingRule.group}</strong></span>}
                              {editingRule.externalRef && <span className="rm-mono">Ref: {editingRule.externalRef}</span>}
                              {editingRule.reviewBy && <span className="rm-mono">Review: {editingRule.reviewBy}</span>}
                            </div>
                          )}
                        </div>
                      </div>
                    )}

                    {/* IF SECTION — Foundry Main.dc.html Condition Cards + AND Dividers */}
                    <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
                      <div style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 8, marginBottom: 4 }}>
                        <span className="rm-lbl">If</span>
                        <span className="rm-mono" style={{ padding: '1px 7px', borderRadius: 3, background: 'var(--rm-subtle)', color: 'var(--rm-text)' }}>
                          {logicFormula}
                        </span>
                        <span style={{ fontSize: 12, color: 'var(--rm-muted)' }}>
                          {condCount} {condCount === 1 ? 'condition' : 'conditions'}
                        </span>
                      </div>

                      {condCount > 0 && (
                        <div style={{ fontSize: 10.5, fontWeight: 600, letterSpacing: '0.04em', color: 'var(--rm-accent)', marginBottom: 2 }}>
                          GROUP 1 · ALL MUST MATCH
                        </div>
                      )}

                      {(editingRule.conditions || []).map((cond, idx) => {
                        const vMeta = inputVars.find((v) => v.techName === cond.variable?.techName);
                        const vType = vMeta?.valueType || cond.variable?.type || 'TEXT';
                        const rawOps = OPERATORS_BY_TYPE[vType] || OPERATORS_BY_TYPE.TEXT;
                        const ops = vMeta?.allowedOperators?.length
                          ? rawOps.filter(([k]) => vMeta.allowedOperators.includes(k))
                          : rawOps;
                        const isListOp = cond.operator === 'IN_LIST' || cond.operator === 'NOT_IN_LIST';
                        const isNullOp = cond.operator === 'IS_NULL' || cond.operator === 'IS_NOT_NULL';
                        const listMeta = isListOp ? lists.find((l) => l.id === Number(cond.value?.listId)) : null;

                        return (
                          <React.Fragment key={idx}>
                            {idx > 0 && (
                              <div className="rm-and-divider">
                                <span className="rm-and-pill">AND</span>
                                <span className="rm-and-line" />
                              </div>
                            )}
                            <div className="rm-cond-card">
                              <div className="rm-cond-grid">
                                {/* Col 1: Searchable Category-Grouped Field Picker + TECH_NAME · TYPE */}
                                <div style={{ display: 'flex', flexDirection: 'column', gap: 2, minWidth: 0 }}>
                                  <FieldPicker
                                    variables={inputVars}
                                    value={cond.variable?.techName || ''}
                                    disabled={!isDraftMode}
                                    onChange={(chosen) => {
                                      const techName = chosen.techName;
                                      const nextType = chosen.valueType || 'TEXT';
                                      const nextOp = nextType === 'NUMBER' ? 'GREATER_OR_EQUAL' : (nextType === 'OPTION' || nextType === 'LIST') ? 'IN' : 'EQUALS';
                                      const nextVal = nextType === 'NUMBER'
                                        ? { kind: 'number', ranges: [{ low: 0, high: null }] }
                                        : (nextType === 'OPTION' || nextType === 'LIST')
                                          ? { kind: 'entry', option: nextType === 'OPTION', entries: [] }
                                          : { kind: 'text', values: [''] };
                                      updateCondition(idx, {
                                        variable: { techName, type: nextType, listId: chosen.listId || null },
                                        operator: nextOp,
                                        value: nextVal
                                      });
                                    }}
                                  />
                                  <span className="rm-mono" style={{ fontSize: 10.5, color: 'var(--rm-muted)' }}>
                                    {cond.variable?.techName} · {vType}
                                  </span>
                                </div>

                                {/* Col 2: Operator + HelpTip + Match if absent */}
                                <div style={{ display: 'flex', flexDirection: 'column', gap: 3 }}>
                                  <div style={{ display: 'flex', alignItems: 'center', gap: 3 }}>
                                    <select className="rm-select" style={{ height: 28, fontSize: 12 }} value={cond.operator || 'EQUALS'}
                                      onChange={(e) => {
                                        const nextOp = e.target.value;
                                        let nextVal = cond.value;
                                        if (nextOp === 'IN_LIST' || nextOp === 'NOT_IN_LIST') {
                                          const firstList = lists[0];
                                          nextVal = { kind: 'listRef', listId: firstList?.id || 0, listName: firstList?.name || '' };
                                        } else if (nextOp === 'IS_NULL' || nextOp === 'IS_NOT_NULL') {
                                          nextVal = null;
                                        } else if (!nextVal || nextVal.kind === 'listRef') {
                                          nextVal = vType === 'NUMBER'
                                            ? { kind: 'number', ranges: [{ low: 0, high: null }] }
                                            : (vType === 'OPTION' || vType === 'LIST')
                                              ? { kind: 'entry', option: vType === 'OPTION', entries: [] }
                                              : { kind: 'text', values: [''] };
                                        }
                                        updateCondition(idx, { operator: nextOp, value: nextVal });
                                      }}>
                                      {ops.map(([k, lbl]) => <option key={k} value={k}>{lbl}</option>)}
                                    </select>
                                    <HelpTip
                                      title={OPERATOR_HELP[cond.operator]?.title || cond.operator}
                                      text={OPERATOR_HELP[cond.operator]?.text || ''}
                                      examples={vType === 'TEXT' ? ['* any text · ? 1 char · # 1 digit · \\* literal'] : null}
                                    />
                                  </div>
                                  {(isDraftMode || cond.matchesWhenAbsent) && (
                                    <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4, fontSize: 11, color: cond.matchesWhenAbsent ? 'var(--rm-warn)' : 'var(--rm-muted)' }}>
                                      {isDraftMode && (
                                        <input type="checkbox" checked={Boolean(cond.matchesWhenAbsent)}
                                          onChange={(e) => updateCondition(idx, { matchesWhenAbsent: e.target.checked })} />
                                      )}
                                      also when absent
                                      <HelpTip title="Match if absent" text={`Evaluates TRUE when "${stripEmoji(vMeta?.name || cond.variable?.techName)}" is missing or null.`} />
                                    </label>
                                  )}
                                </div>

                                {/* Col 3: Values (Chips / Number / ListRef / Options) + Remove button */}
                                <div style={{ display: 'flex', gap: 6, alignItems: 'flex-start', minWidth: 0 }}>
                                  <div style={{ flex: 1, minWidth: 0 }}>
                                    {!isNullOp && isListOp && (
                                      <ListConditionCell
                                        lists={lists}
                                        tenantId={workspace.tenantId}
                                        value={cond.value}
                                        disabled={!isDraftMode}
                                        onSelectList={(chosen) => updateCondition(idx, {
                                          value: { kind: 'listRef', listId: chosen.id, listName: chosen.name }
                                        })}
                                        onListsChanged={onReload}
                                      />
                                    )}

                                    {!isNullOp && !isListOp && cond.value?.kind === 'number' && (
                                      <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                                        <input className="rm-input rm-mono" style={{ width: 110, height: 28 }} type="number" step="any"
                                          value={cond.value.ranges?.[0]?.low ?? ''}
                                          onChange={(e) => {
                                            const v = e.target.value === '' ? null : Number(e.target.value);
                                            const r = cond.value.ranges?.[0] || { low: null, high: null };
                                            const high = (cond.operator === 'EQUALS' || cond.operator === 'NOT_EQUALS') ? v : r.high;
                                            updateCondition(idx, { value: { kind: 'number', ranges: [{ low: v, high }] } });
                                          }} />
                                        {(cond.operator === 'BETWEEN' || cond.operator === 'NOT_BETWEEN') && (
                                          <>
                                            <span style={{ color: 'var(--rm-muted)' }}>to</span>
                                            <input className="rm-input rm-mono" style={{ width: 110, height: 28 }} type="number" step="any"
                                              value={cond.value.ranges?.[0]?.high ?? ''}
                                              onChange={(e) => {
                                                const v = e.target.value === '' ? null : Number(e.target.value);
                                                const r = cond.value.ranges?.[0] || { low: null, high: null };
                                                updateCondition(idx, { value: { kind: 'number', ranges: [{ low: r.low, high: v }] } });
                                              }} />
                                          </>
                                        )}
                                        {vMeta?.unit && <span style={{ fontSize: 11.5, color: 'var(--rm-muted)' }}>{vMeta.unit}</span>}
                                      </div>
                                    )}

                                    {!isNullOp && !isListOp && cond.value?.kind === 'entry' && (
                                      <OptionMultiPicker
                                        options={vMeta?.options || []}
                                        selectedEntries={cond.value.entries || []}
                                        disabled={!isDraftMode}
                                        onChange={(nextEntries) => updateCondition(idx, {
                                          value: {
                                            ...cond.value,
                                            entries: nextEntries.map((e) => ({ listId: vMeta?.listId || null, techValue: e.techValue }))
                                          }
                                        })}
                                      />
                                    )}

                                    {!isNullOp && !isListOp && cond.value?.kind === 'text' && (
                                      <FoundryTextValueCell
                                        values={cond.value.values || []}
                                        wildcardMode={cond.operator === 'MATCHES' || cond.operator === 'NOT_MATCHES'}
                                        isDraftMode={isDraftMode}
                                        onChange={(nextVals) => updateCondition(idx, { value: { kind: 'text', values: nextVals } })}
                                        onPromoteToList={isDraftMode ? (vals) => setPromoteModal({
                                          condIndex: idx,
                                          name: `${cond.variable?.techName || 'Values'} List`,
                                          matchMode: vals.some((x) => /[*?#]/.test(x)) ? 'WILDCARD' : 'EXACT_IGNORE_CASE',
                                          values: vals
                                        }) : null}
                                      />
                                    )}
                                  </div>

                                  {isDraftMode && (
                                    <button type="button" className="rm-btn rm-btn--sm" style={{ padding: '0 6px', border: 0, color: 'var(--rm-muted)' }}
                                      title="Remove condition"
                                      onClick={() => setEditingRule((prev) => ({ ...prev, conditions: prev.conditions.filter((_, i) => i !== idx) }))}>
                                      <X size={13} />
                                    </button>
                                  )}
                                </div>
                              </div>
                            </div>
                          </React.Fragment>
                        );
                      })}

                      {isDraftMode && (
                        <div style={{ display: 'flex', gap: 8, alignItems: 'center', marginTop: 6 }}>
                          <button type="button" className="rm-btn rm-btn--sm" style={{ color: 'var(--rm-accent)' }}
                            onClick={() => {
                              const first = inputVars[0];
                              setEditingRule((prev) => ({
                                ...prev,
                                conditions: [...(prev.conditions || []), {
                                  variable: first ? { techName: first.techName, type: first.valueType, listId: first.listId || null } : { techName: '', type: 'TEXT' },
                                  operator: first?.valueType === 'NUMBER' ? 'GREATER_OR_EQUAL' : 'EQUALS',
                                  matchesWhenAbsent: false,
                                  value: first?.valueType === 'NUMBER'
                                    ? { kind: 'number', ranges: [{ low: 0, high: null }] }
                                    : { kind: 'text', values: [''] }
                                }]
                              }));
                            }}>
                            <Plus size={12} /> AND condition
                          </button>
                          <button type="button" className="rm-btn rm-btn--sm" onClick={() => setImportOpen(true)}>
                            <Upload size={12} /> Import rules…
                          </button>
                          <button type="button" className="rm-btn rm-btn--sm" onClick={exportPromotionBundle}>
                            <Download size={12} /> Export bundle
                          </button>
                        </div>
                      )}
                    </div>

                    {/* THEN SECTION — Redesigned Generic Modular Output Rows */}
                    <div>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 6, flexWrap: 'wrap' }}>
                        <span className="rm-lbl">Then</span>
                        <span style={{ fontSize: 11.5, color: 'var(--rm-muted)' }}>
                          {(editingRule.actions || []).length} output{(editingRule.actions || []).length === 1 ? '' : 's'}
                        </span>
                        <HelpTip
                          title="Template-defined outputs"
                          text="All THEN outputs (Decision, Outputs, Hints) are defined generically in the rule set's Template under Outputs & actions — nothing is hardcoded."
                        />
                        <div style={{ flex: '1 1 auto' }} />
                        {onOpenTemplateOutputs && (
                          <button
                            type="button"
                            className="rm-btn rm-btn--xs"
                            style={{ border: 0, background: 'transparent', color: 'var(--rm-accent)', fontSize: 11.5 }}
                            onClick={onOpenTemplateOutputs}
                          >
                            Configure outputs in Template →
                          </button>
                        )}
                      </div>

                      <div className="rm-then-list">
                        {(editingRule.actions || []).map((act, idx) => {
                          const outMeta = outputVars.find((v) => v.techName === act.variable?.techName);
                          const role = outMeta?.outputRole || (decisionVariable?.techName === act.variable?.techName ? 'DECISION' : 'OUTPUT');
                          const isDecision = role === 'DECISION';
                          const currentVal = act.value?.kind === 'entry'
                            ? (act.value.entries?.[0]?.techValue || '')
                            : (act.value?.values?.[0] || '');
                          const currentOpt = outMeta?.options?.find((o) => String(o.techValue) === String(currentVal));
                          const optLabel = currentOpt?.label || currentVal;
                          const optMeaning = currentOpt?.effectiveMeaning || currentOpt?.meaning || 'NEUTRAL';
                          const roleCls = isDecision ? 'rm-badge--accent' : role === 'HINT' ? 'rm-badge--warn' : '';

                          const setOptionVal = (techValue) => {
                            const next = [...editingRule.actions];
                            next[idx] = {
                              ...act,
                              value: { kind: 'entry', option: true, entries: [{ listId: outMeta?.listId || null, techValue }] }
                            };
                            setEditingRule({ ...editingRule, actions: next });
                          };

                          return (
                            <div key={idx} className={`rm-then-row ${isDecision ? 'rm-then-row--decision' : ''}`}>
                              {/* Col 1: Output Name + Role Badge + Tech Name */}
                              <div style={{ display: 'flex', flexDirection: 'column', gap: 2, minWidth: 0 }}>
                                <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                                  <span style={{ fontWeight: 600, fontSize: 12.5 }}>{outMeta?.name || act.variable?.techName}</span>
                                  <span className={`rm-badge ${roleCls}`} style={{ fontSize: 9.5 }}>{role}</span>
                                </div>
                                <span className="rm-mono" style={{ fontSize: 10.5, color: 'var(--rm-muted)' }}>
                                  {act.variable?.techName}
                                </span>
                              </div>

                              {/* Col 2: Clean Option Pills (<=6) / Select / Text Input */}
                              <div style={{ minWidth: 0 }}>
                                {isDraftMode ? (
                                  outMeta?.options?.length ? (
                                    outMeta.options.length <= 6 ? (
                                      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4 }}>
                                        {outMeta.options.map((o) => {
                                          const sel = String(o.techValue) === String(currentVal);
                                          const m = o.effectiveMeaning || o.meaning || 'NEUTRAL';
                                          const mCls = sel && isDecision ? meaningBadgeClass(m) : '';
                                          return (
                                            <button
                                              key={o.techValue}
                                              type="button"
                                              className={`rm-pill ${sel ? 'rm-pill--active' : ''} ${mCls}`}
                                              style={sel && isDecision ? { borderColor: 'currentColor', fontWeight: 600 } : undefined}
                                              onClick={() => setOptionVal(o.techValue)}
                                            >
                                              {o.label}
                                            </button>
                                          );
                                        })}
                                      </div>
                                    ) : (
                                      <select className="rm-select" style={{ height: 28, fontWeight: 600 }} value={currentVal}
                                        onChange={(e) => setOptionVal(e.target.value)}>
                                        {outMeta.options.map((o) => <option key={o.techValue} value={o.techValue}>{o.label}</option>)}
                                      </select>
                                    )
                                  ) : (
                                    <input
                                      className="rm-input"
                                      style={{ height: 28 }}
                                      value={currentVal}
                                      placeholder={role === 'HINT' ? 'Optional free-text hint for analysts or downstream rules…' : 'Output value…'}
                                      onChange={(e) => {
                                        const next = [...editingRule.actions];
                                        next[idx] = { ...act, value: { kind: 'text', values: [e.target.value] } };
                                        setEditingRule({ ...editingRule, actions: next });
                                      }}
                                    />
                                  )
                                ) : (
                                  isDecision && currentOpt ? (
                                    <span className={`rm-badge ${meaningBadgeClass(optMeaning)}`} style={{ fontSize: 11.5, padding: '3px 8px' }}>
                                      {optLabel}
                                    </span>
                                  ) : (
                                    <span style={{ fontWeight: 600, fontSize: 13 }}>{optLabel || '—'}</span>
                                  )
                                )}
                              </div>

                              {/* Col 3: Remove optional output (keep required Decision) */}
                              <div>
                                {isDraftMode && !isDecision && !outMeta?.required && (
                                  <button
                                    type="button"
                                    className="rm-btn rm-btn--xs"
                                    style={{ border: 0, color: 'var(--rm-muted)', padding: '0 4px' }}
                                    title={`Remove ${outMeta?.name || act.variable?.techName}`}
                                    onClick={() => setEditingRule((prev) => ({
                                      ...prev,
                                      actions: prev.actions.filter((_, i) => i !== idx)
                                    }))}
                                  >
                                    <X size={13} />
                                  </button>
                                )}
                              </div>
                            </div>
                          );
                        })}
                      </div>

                      {/* + Add optional template output / hint */}
                      {isDraftMode && (() => {
                        const usedTechs = new Set((editingRule.actions || []).map((a) => a.variable?.techName));
                        const unusedOutputs = outputVars.filter((v) => !usedTechs.has(v.techName));
                        if (unusedOutputs.length === 0) return null;
                        return (
                          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 5, alignItems: 'center', marginTop: 7 }}>
                            <span style={{ fontSize: 11.5, color: 'var(--rm-muted)' }}>Add output:</span>
                            {unusedOutputs.map((outVar) => (
                              <button
                                key={outVar.techName}
                                type="button"
                                className="rm-btn rm-btn--xs"
                                style={{ color: 'var(--rm-accent)' }}
                                onClick={() => {
                                  const newAct = {
                                    variable: { techName: outVar.techName, type: outVar.valueType || 'TEXT', listId: outVar.listId || null },
                                    value: outVar.options?.length
                                      ? { kind: 'entry', option: true, entries: [{ listId: outVar.listId || null, techValue: outVar.options[0].techValue }] }
                                      : { kind: 'text', values: [''] }
                                  };
                                  setEditingRule((prev) => ({ ...prev, actions: [...(prev.actions || []), newAct] }));
                                }}
                              >
                                <Plus size={11} /> {outVar.name}
                              </button>
                            ))}
                          </div>
                        );
                      })()}
                    </div>
                  </fieldset>
                </div>
              </form>
            )}
          </section>

          {/* RIGHT RAIL: Foundry Fields in use */}
          <FieldsInUsePanel
            rules={displayRules}
            variables={inputVars}
            activeVar={varFilter}
            onSelectVar={setVarFilter}
          />
        </div>
      )}

      {moveModal && (
        <MoveRuleModal
          moveModal={moveModal}
          displayRules={displayRules}
          availableGroups={availableGroups}
          onClose={() => setMoveModal(null)}
          onMove={moveRule}
          onMoveToGroup={moveRuleToGroup}
        />
      )}

      {historyOpen && selectedUuid && (
        <RuleHistoryModal
          ruleSetId={ruleSetId} ruleUuid={selectedUuid} ruleNumber={editingRule?.number} ruleName={editingRule?.name || 'Rule'}
          variables={variables} decisionVariable={decisionVariable} lists={lists} isDraftMode={isDraftMode}
          onLoadVersion={(hist) => { setEditingRule(JSON.parse(JSON.stringify(hist))); setMessage('Loaded historical version into editor.'); }}
          onClose={() => setHistoryOpen(false)}
        />
      )}

      {importOpen && (
        <ImportRulesModal
          ruleSetId={ruleSetId} onClose={() => setImportOpen(false)}
          onImported={async (res) => { await onReload(); setMessage(`Imported ${res.importedRules} rule(s).`); }}
        />
      )}

      {recipeOpen && (
        <div className="rm-modal-backdrop" onClick={() => setRecipeOpen(false)}>
          <div className="rm-modal" style={{ maxWidth: 500 }} onClick={(e) => e.stopPropagation()}>
            <div className="rm-header" style={{ marginBottom: 10 }}>
              <h3 style={{ margin: 0, fontSize: 15, display: 'flex', alignItems: 'center', gap: 6 }}>
                <Wand2 size={15} /> Generic Rule Recipes
              </h3>
              <button type="button" className="rm-btn rm-btn--sm" onClick={() => setRecipeOpen(false)}>Close</button>
            </div>
            <div className="rm-panel rm-panel--flush">
              {genericRecipes.map((rec) => (
                <button key={rec.id} type="button" className="rm-flat-row"
                  onClick={() => {
                    const built = rec.build();
                    setSelectedUuid(null); setEditingRule(built); setBaselineJson(JSON.stringify(built));
                    setEditingVersion(null); setIsNew(true); setRecipeOpen(false);
                  }}>
                  <strong style={{ fontSize: 13 }}>{rec.title}</strong>
                  <span style={{ fontSize: 12, color: 'var(--rm-muted)' }}>{rec.subtitle}</span>
                </button>
              ))}
            </div>
          </div>
        </div>
      )}

      {promoteModal && (
        <div className="rm-modal-backdrop" onClick={() => setPromoteModal(null)}>
          <div className="rm-modal" style={{ maxWidth: 440 }} onClick={(e) => e.stopPropagation()}>
            <h3 style={{ margin: '0 0 10px', fontSize: 15 }}>Move {promoteModal.values.length} values to a managed list</h3>
            <form onSubmit={handlePromoteToList} className="rm-grid">
              <div>
                <label className="rm-label">List name *</label>
                <input className="rm-input" required value={promoteModal.name}
                  onChange={(e) => setPromoteModal({ ...promoteModal, name: e.target.value })} />
              </div>
              <div>
                <label className="rm-label">Match mode</label>
                <select className="rm-select" value={promoteModal.matchMode}
                  onChange={(e) => setPromoteModal({ ...promoteModal, matchMode: e.target.value })}>
                  <option value="EXACT">Exact (case-sensitive)</option>
                  <option value="EXACT_IGNORE_CASE">Ignore case</option>
                  <option value="WILDCARD">Wildcard (* ? #)</option>
                </select>
              </div>
              <div className="rm-actions" style={{ justifyContent: 'flex-end', marginTop: 6 }}>
                <button type="button" className="rm-btn" onClick={() => setPromoteModal(null)}>Cancel</button>
                <button type="submit" className="rm-btn rm-btn--primary" disabled={busy}>Create &amp; link list</button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
}
