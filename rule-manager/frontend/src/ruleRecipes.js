import { sortedDecisionOptions } from './decisionMeaning.js';

/** Plain-language operator explanations for inline contextual help popovers (100% domain-neutral). */
export const OPERATOR_HELP = {
  EQUALS: { title: 'Equals', text: 'Matches when the field equals any listed value (case-insensitive; supports * ? # wildcards).' },
  NOT_EQUALS: { title: 'Does not equal', text: 'Matches only when the field matches none of the listed values.' },
  MATCHES: { title: 'Matches wildcard', text: 'Pattern match: * = any text, ? = 1 character, # = 1 digit (0-9). Escape literals with \\*, \\?, \\#, \\\\.' },
  NOT_MATCHES: { title: 'Does not match wildcard', text: 'Matches only when none of the wildcard patterns match the field value.' },
  CONTAINS: { title: 'Contains', text: 'Case-insensitive substring match against any listed value.' },
  NOT_CONTAINS: { title: 'Does not contain', text: 'Matches only when none of the listed substrings appear in the field.' },
  STARTS_WITH: { title: 'Starts with', text: 'Case-insensitive prefix match against any listed value.' },
  NOT_STARTS_WITH: { title: 'Does not start with', text: 'Matches only when the field does not start with any listed prefix.' },
  ENDS_WITH: { title: 'Ends with', text: 'Case-insensitive suffix match against any listed value.' },
  NOT_ENDS_WITH: { title: 'Does not end with', text: 'Matches only when the field does not end with any listed suffix.' },
  IN_LIST: { title: 'Is in managed list', text: 'Evaluates membership against a reusable Managed Value List (up to 50,000 entries, including wildcards).' },
  NOT_IN_LIST: { title: 'Is not in managed list', text: 'Matches only when the value is absent from the selected Managed Value List.' },
  IS_NULL: { title: 'Is empty / absent', text: 'Matches when the incoming record omits this variable or sends null / empty text.' },
  IS_NOT_NULL: { title: 'Is present', text: 'Matches whenever the incoming record supplies a non-empty value.' },
  GREATER_THAN: { title: 'Greater than (>)', text: 'Matches numeric values strictly above the threshold.' },
  GREATER_OR_EQUAL: { title: 'Greater or equal (>=)', text: 'Matches numeric values at or above the threshold.' },
  LESS_THAN: { title: 'Less than (<)', text: 'Matches numeric values strictly below the threshold.' },
  LESS_OR_EQUAL: { title: 'Less or equal (<=)', text: 'Matches numeric values at or below the threshold.' },
  BETWEEN: { title: 'Between (inclusive)', text: 'Matches numeric values within [low, high] inclusive.' },
  NOT_BETWEEN: { title: 'Outside range', text: 'Matches numeric values strictly below low or strictly above high.' },
  IN: { title: 'Is one of', text: 'Matches when the field equals any of the selected discrete options.' },
  NOT_IN: { title: 'Is none of', text: 'Matches only when the field is none of the selected discrete options.' }
};

const addDaysIso = (days, baseIso) => {
  const base = baseIso ? new Date(`${String(baseIso).slice(0, 10)}T00:00:00Z`) : new Date();
  base.setUTCDate(base.getUTCDate() + days);
  return base.toISOString().slice(0, 10);
};

const defaultAction = (outputVars, decisionVariable, preferMild = false) => {
  const out = decisionVariable || (outputVars || [])[0];
  if (!out) return [];
  const ordered = sortedDecisionOptions(out);
  const picked = preferMild
    ? (ordered.find((o) => o.effectiveMeaning === 'PASS' || o.meaning === 'PASS') || ordered[0])
    : (ordered[ordered.length - 1] || ordered[0]);
  return [{
    variable: { techName: out.techName, type: out.valueType, listId: out.listId || null },
    value: picked
      ? { kind: 'entry', option: true, entries: [{ listId: out.listId || null, techValue: picked.techValue }] }
      : { kind: 'text', values: [''] }
  }];
};

const sampleCondFor = (v) => {
  if (!v) return null;
  if (v.valueType === 'NUMBER') {
    return {
      variable: { techName: v.techName, type: 'NUMBER', listId: null },
      operator: 'GREATER_OR_EQUAL',
      matchesWhenAbsent: false,
      value: { kind: 'number', ranges: [{ low: 100, high: null }] }
    };
  }
  if (v.valueType === 'OPTION' || v.valueType === 'LIST') {
    const firstOpt = v.options?.[0];
    return {
      variable: { techName: v.techName, type: v.valueType, listId: v.listId || null },
      operator: 'IN',
      matchesWhenAbsent: false,
      value: {
        kind: 'entry',
        option: v.valueType === 'OPTION',
        entries: firstOpt ? [{ listId: v.listId || null, techValue: firstOpt.techValue }] : []
      }
    };
  }
  return {
    variable: { techName: v.techName, type: 'TEXT', listId: null },
    operator: 'MATCHES',
    matchesWhenAbsent: false,
    value: { kind: 'text', values: [v.sampleValues?.[0] || 'PATTERN-*'] }
  };
};

/**
 * Generates 100% generic, template-driven rule recipes adapted to the active template's
 * curated input variables, output options, and available managed lists.
 */
export const buildGenericRecipes = (inputVars, outputVars, decisionVariable, lists, todayIso) => {
  const inputs = inputVars || [];
  const textVar = inputs.find((v) => v.valueType === 'TEXT');
  const numVar = inputs.find((v) => v.valueType === 'NUMBER');
  const optVar = inputs.find((v) => v.valueType === 'OPTION' || v.valueType === 'LIST');
  const firstVar = textVar || numVar || optVar || inputs[0];
  const firstList = (lists || [])[0];
  const recipes = [];

  if (textVar) {
    recipes.push({
      id: 'text-pattern',
      title: 'Text / Wildcard Match',
      subtitle: `Match ${textVar.name} using exact values or * ? # wildcards`,
      build: () => ({
        name: `${textVar.name} pattern rule`,
        description: '',
        number: null,
        active: true,
        defaultRule: false,
        pinned: false,
        reviewBy: null,
        group: null,
        conditions: [sampleCondFor(textVar)],
        actions: defaultAction(outputVars, decisionVariable, false),
        scores: []
      })
    });
  }

  if (firstList && (textVar || optVar)) {
    const targetVar = textVar || optVar;
    recipes.push({
      id: 'managed-list',
      title: 'Managed List Lookup',
      subtitle: `Check ${targetVar.name} against "${firstList.name}" (${firstList.matchMode})`,
      build: () => ({
        name: `${targetVar.name} in ${firstList.name}`,
        description: '',
        number: null,
        active: true,
        defaultRule: false,
        pinned: false,
        reviewBy: null,
        group: 'Lists',
        conditions: [{
          variable: { techName: targetVar.techName, type: targetVar.valueType, listId: targetVar.listId || null },
          operator: 'IN_LIST',
          matchesWhenAbsent: false,
          value: { kind: 'listRef', listId: firstList.id, listName: firstList.name }
        }],
        actions: defaultAction(outputVars, decisionVariable, true),
        scores: []
      })
    });
  }

  if (numVar) {
    recipes.push({
      id: 'numeric-threshold',
      title: 'Numeric Threshold',
      subtitle: `Trigger when ${numVar.name} meets a numeric bound`,
      build: () => ({
        name: `${numVar.name} threshold rule`,
        description: '',
        number: null,
        active: true,
        defaultRule: false,
        pinned: false,
        reviewBy: null,
        group: 'Thresholds',
        conditions: [sampleCondFor(numVar)],
        actions: defaultAction(outputVars, decisionVariable, false),
        scores: []
      })
    });
  }

  if (textVar && numVar) {
    recipes.push({
      id: 'combined-guard',
      title: 'Combined Condition Guard',
      subtitle: `Combine ${textVar.name} and ${numVar.name} with AND`,
      build: () => ({
        name: `${textVar.name} + ${numVar.name} rule`,
        description: '',
        number: null,
        active: true,
        defaultRule: false,
        pinned: false,
        reviewBy: null,
        group: null,
        conditions: [sampleCondFor(textVar), sampleCondFor(numVar)],
        actions: defaultAction(outputVars, decisionVariable, false),
        scores: []
      })
    });
  }

  if (firstVar) {
    recipes.push({
      id: 'temporary-rule',
      title: 'Temporary Expiring Rule',
      subtitle: 'Pre-fills a 14-day review date so Quality reminds you automatically',
      build: () => ({
        name: `Temporary ${firstVar.name} exception`,
        description: 'Time-boxed rule scheduled for review.',
        number: null,
        active: true,
        defaultRule: false,
        pinned: false,
        reviewBy: addDaysIso(14, todayIso),
        group: 'Temporary',
        conditions: [sampleCondFor(firstVar)],
        actions: defaultAction(outputVars, decisionVariable, true),
        scores: []
      })
    });
  }

  recipes.push({
    id: 'fallback-rule',
    title: 'Default Fallback Rule',
    subtitle: 'Matches every record reaching the end of the rule set (0 conditions)',
    build: () => ({
      name: 'Default fallback decision',
      description: 'Catch-all rule at the bottom of the evaluation order.',
      number: null,
      active: true,
      defaultRule: true,
      pinned: false,
      reviewBy: null,
      group: 'Defaults',
      conditions: [],
      actions: defaultAction(outputVars, decisionVariable, true),
      scores: []
    })
  });

  return recipes;
};
