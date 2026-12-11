/**
 * Maps template-defined option meanings to Capisco semantic badge classes.
 * Option values are never inspected as keywords; colour comes strictly from meaning.
 */
const MEANING_CLASSES = {
  PASS: 'rm-meaning--PASS',
  CHECK: 'rm-meaning--CHECK',
  STOP: 'rm-meaning--STOP',
  NEUTRAL: 'rm-meaning--NEUTRAL'
};

export const meaningBadgeClass = (meaning) => {
  const key = String(meaning || 'NEUTRAL').toUpperCase();
  return MEANING_CLASSES[key] || MEANING_CLASSES.NEUTRAL;
};

export const sortedDecisionOptions = (decisionVariable) => {
  const opts = decisionVariable?.options || [];
  return [...opts].sort((a, b) => (a.rank ?? 999) - (b.rank ?? 999));
};

const extractActionValue = (action) => {
  const v = action?.value;
  if (!v) return null;
  if (v.kind === 'entry') return v.entries?.[0]?.techValue ?? null;
  if (v.kind === 'text') return v.values?.[0] ?? null;
  if (v.kind === 'number') {
    const r = v.ranges?.[0];
    return r?.low != null ? String(r.low) : (r?.high != null ? String(r.high) : null);
  }
  return null;
};

/**
 * Resolves a rule's decision badge solely from the template's designated decisionVariable.
 */
export const resolveRuleDecision = (rule, decisionVariable) => {
  const actions = rule?.actions || [];
  if (!actions.length) return null;

  const targetTech = decisionVariable?.techName
    ? String(decisionVariable.techName).toUpperCase()
    : null;
  const act = targetTech
    ? actions.find((a) => String(a.variable?.techName || '').toUpperCase() === targetTech)
    : actions[0];
  if (!act) return null;

  const rawValue = extractActionValue(act);
  if (rawValue == null || rawValue === '') return null;

  const opts = decisionVariable?.options || [];
  const match = opts.find((o) =>
    String(o.techValue).toLowerCase() === String(rawValue).toLowerCase()
    || String(o.label).toLowerCase() === String(rawValue).toLowerCase()
  );

  if (match) {
    return {
      techValue: match.techValue,
      label: match.label || match.techValue,
      meaning: match.effectiveMeaning || match.meaning || 'NEUTRAL',
      rank: match.rank ?? 999
    };
  }
  return { techValue: String(rawValue), label: String(rawValue), meaning: 'NEUTRAL', rank: 999 };
};
