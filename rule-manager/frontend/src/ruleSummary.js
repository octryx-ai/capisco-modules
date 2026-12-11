import { resolveRuleDecision } from './decisionMeaning.js';

const OP_PHRASE = {
  EQUALS: 'is',
  NOT_EQUALS: 'is not',
  MATCHES: 'matches',
  NOT_MATCHES: 'does not match',
  CONTAINS: 'contains',
  NOT_CONTAINS: 'does not contain',
  STARTS_WITH: 'starts with',
  NOT_STARTS_WITH: 'does not start with',
  ENDS_WITH: 'ends with',
  NOT_ENDS_WITH: 'does not end with',
  GREATER_THAN: '>',
  GREATER_OR_EQUAL: '>=',
  LESS_THAN: '<',
  LESS_OR_EQUAL: '<=',
  BETWEEN: 'is between',
  NOT_BETWEEN: 'is outside',
  IN: 'is one of',
  NOT_IN: 'is none of',
  IN_LIST: 'is in list',
  NOT_IN_LIST: 'is not in list',
  IS_NULL: 'is absent',
  IS_NOT_NULL: 'is present'
};

const formatValue = (val, varMeta, listMap) => {
  if (!val) return '';
  if (val.kind === 'listRef') {
    const l = listMap?.get(Number(val.listId));
    const name = l?.name || val.listName || `#${val.listId}`;
    return l ? `${name} (${l.matchMode}, ${l.entryCount})` : name;
  }
  if (val.kind === 'number') {
    const r = val.ranges?.[0];
    if (!r) return '';
    const unit = varMeta?.unit ? ` ${varMeta.unit}` : '';
    if (r.low != null && r.high != null && r.low !== r.high) return `${r.low}..${r.high}${unit}`;
    return `${r.low ?? r.high}${unit}`;
  }
  if (val.kind === 'entry') {
    const entries = val.entries || [];
    if (!entries.length) return '—';
    const labels = entries.slice(0, 3).map((e) => {
      const opt = varMeta?.options?.find((o) => String(o.techValue) === String(e.techValue));
      return opt?.label || e.techValue;
    });
    return entries.length > 3 ? `${labels.join(', ')} (+${entries.length - 3})` : labels.join(', ');
  }
  if (val.kind === 'text') {
    const vals = (val.values || []).filter((x) => x != null && x !== '');
    if (!vals.length) return '—';
    if (vals.length === 1) return `"${vals[0]}"`;
    const preview = vals.slice(0, 2).map((s) => `"${s}"`).join(', ');
    return vals.length > 2 ? `${preview} (+${vals.length - 2} more)` : preview;
  }
  return '';
};

/**
 * Generates a deterministic plain-language sentence describing what a rule decides and when.
 */
export const buildRuleSummary = (rule, variables, decisionVariable, lists) => {
  if (!rule) return '';
  const varMap = new Map();
  (variables || []).forEach((v) => varMap.set(String(v.techName).toUpperCase(), v));
  const listMap = new Map();
  (lists || []).forEach((l) => listMap.set(Number(l.id), l));

  const dec = resolveRuleDecision(rule, decisionVariable);
  const head = dec ? dec.label : (rule.actions?.[0]?.variable?.techName || 'Apply rule');
  const prefix = rule.shadowOnly ? '[Shadow only] ' : '';

  const conds = rule.conditions || [];
  if (!conds.length) {
    return `${prefix}${head} unconditionally (fallback for every record reaching this position).`;
  }

  const parts = conds.map((c) => {
    const tech = String(c.variable?.techName || '');
    const meta = varMap.get(tech.toUpperCase());
    const label = meta?.name || tech || 'field';
    const op = OP_PHRASE[String(c.operator || '').toUpperCase()] || String(c.operator || '').toLowerCase();
    const valStr = formatValue(c.value, meta, listMap);
    const absentNote = c.matchesWhenAbsent ? ' (or absent)' : '';
    return valStr ? `${label} ${op} ${valStr}${absentNote}` : `${label} ${op}${absentNote}`;
  });

  return `${prefix}${head} when ${parts.join(' and ')}.`;
};

const csvCell = (raw) => {
  const s = String(raw ?? '');
  return (s.includes(',') || s.includes('"') || s.includes('\n'))
    ? `"${s.replace(/"/g, '""')}"`
    : s;
};

/** Exports all rules as a generic RFC-4180 Audit CSV report with plain-language summaries. */
export const buildAuditCsv = (displayRules, variables, decisionVariable, lists) => {
  const lines = ['position,rule_number,name,group,external_ref,mode,review_by,decision,plain_summary'];
  for (const item of (displayRules || [])) {
    const r = item.rule || {};
    const dec = resolveRuleDecision(r, decisionVariable);
    const mode = item.active === false ? 'INACTIVE' : r.shadowOnly ? 'SHADOW' : 'ACTIVE';
    const summary = buildRuleSummary(r, variables, decisionVariable, lists);
    lines.push([
      item.position,
      item.ruleNumber ?? '',
      item.name ?? '',
      r.group ?? '',
      r.externalRef ?? '',
      mode,
      r.reviewBy ?? '',
      dec?.label ?? '',
      summary
    ].map(csvCell).join(','));
  }
  return lines.join('\n');
};

/** Computes expiry status badge metadata for an optional ISO YYYY-MM-DD reviewBy date. */
export const expiryStatus = (reviewBy, todayIso) => {
  if (!reviewBy) return null;
  const target = new Date(`${String(reviewBy).slice(0, 10)}T00:00:00Z`);
  if (Number.isNaN(target.getTime())) return null;
  const nowStr = todayIso || new Date().toISOString().slice(0, 10);
  const today = new Date(`${nowStr}T00:00:00Z`);
  const days = Math.round((target - today) / 86400000);
  if (days < 0) return { tone: 'rm-badge--danger', label: `Expired (${Math.abs(days)}d ago)`, days };
  if (days === 0) return { tone: 'rm-badge--warn', label: 'Review today', days: 0 };
  if (days <= 7) return { tone: 'rm-badge--warn', label: `Review in ${days}d`, days };
  return { tone: '', label: `Review ${String(reviewBy).slice(0, 10)}`, days };
};
