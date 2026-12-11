import test from 'node:test';
import assert from 'node:assert/strict';
import { buildRuleSummary, buildAuditCsv, expiryStatus } from '../src/ruleSummary.js';
import { buildGenericRecipes, OPERATOR_HELP } from '../src/ruleRecipes.js';
import {
  MAX_INLINE_VALUES,
  isValidWildcardEscape,
  validateTextValues,
  parseCsvValues,
  toCsvText
} from '../src/inlineValidation.js';

const VARS = [
  { techName: 'MERCHANT', name: 'Merchant Name', valueType: 'TEXT' },
  { techName: 'AMOUNT', name: 'Amount', valueType: 'NUMBER', unit: 'EUR' },
  {
    techName: 'RISK_STEP',
    name: 'Risk Step',
    valueType: 'OPTION',
    outputRole: 'DECISION',
    options: [
      { techValue: 'S1', label: 'Strict SCA', meaning: 'STOP' },
      { techValue: 'S0', label: 'Frictionless', meaning: 'PASS' }
    ]
  }
];
const LISTS = [{ id: 7, name: 'Trusted Subscriptions', matchMode: 'WILDCARD', entryCount: 14 }];

test('buildRuleSummary renders deterministic plain language with template labels and lists', () => {
  const rule = {
    conditions: [
      { variable: { techName: 'AMOUNT' }, operator: 'GREATER_OR_EQUAL', value: { kind: 'number', ranges: [{ low: 500, high: null }] } },
      { variable: { techName: 'MERCHANT' }, operator: 'IN_LIST', value: { kind: 'listRef', listId: 7 } }
    ],
    actions: [
      { variable: { techName: 'RISK_STEP' }, value: { kind: 'entry', entries: [{ techValue: 'S1' }] } }
    ]
  };
  const sentence = buildRuleSummary(rule, VARS, VARS[2], LISTS);
  assert.equal(
    sentence,
    'Strict SCA when Amount >= 500 EUR and Merchant Name is in list Trusted Subscriptions (WILDCARD, 14).'
  );

  const fallback = buildRuleSummary({ conditions: [], actions: rule.actions }, VARS, VARS[2], LISTS);
  assert.match(fallback, /^Strict SCA unconditionally/);

  const negated = buildRuleSummary({
    conditions: [
      { variable: { techName: 'MERCHANT' }, operator: 'NOT_STARTS_WITH', value: { kind: 'text', values: ['VIP-'] } },
      { variable: { techName: 'MERCHANT' }, operator: 'NOT_ENDS_WITH', value: { kind: 'text', values: ['.CH'] } }
    ],
    actions: rule.actions
  }, VARS, VARS[2], LISTS);
  assert.equal(
    negated,
    'Strict SCA when Merchant Name does not start with "VIP-" and Merchant Name does not end with ".CH".'
  );
});

test('expiryStatus flags expired, due today, due within 7 days, and later dates', () => {
  assert.equal(expiryStatus(null, '2026-06-10'), null);
  assert.equal(expiryStatus('2026-06-05', '2026-06-10').tone, 'rm-badge--danger');
  assert.equal(expiryStatus('2026-06-10', '2026-06-10').label, 'Review today');
  assert.equal(expiryStatus('2026-06-14', '2026-06-10').label, 'Review in 4d');
  assert.equal(expiryStatus('2026-08-01', '2026-06-10').tone, '');
});

test('validateTextValues catches bad wildcard escapes with line numbers and enforces 256 cap', () => {
  assert.equal(isValidWildcardEscape('SHOP\\*\\?\\#\\\\OK'), true);
  assert.equal(isValidWildcardEscape('BAD\\xESCAPE'), false);
  assert.equal(isValidWildcardEscape('TRAILING\\'), false);

  const check = validateTextValues(['GOOD-*', 'BAD\\a', 'ALSO-OK'], true);
  assert.equal(check.invalidLines.length, 1);
  assert.equal(check.invalidLines[0].line, 2);
  assert.equal(check.overInlineCap, false);

  const huge = Array.from({ length: MAX_INLINE_VALUES + 5 }, (_, i) => `V-${i}`);
  assert.equal(validateTextValues(huge, true).overInlineCap, true);
  assert.equal(validateTextValues(huge, false).overInlineCap, false);
});

test('parseCsvValues and toCsvText preserve commas and quotes inside values', () => {
  const csv = 'value\n"Example Corp., Ltd."\n"ACME ""Gold"" Partner"\nSIMPLE-*\n';
  const parsed = parseCsvValues(csv);
  assert.deepEqual(parsed, ['Example Corp., Ltd.', 'ACME "Gold" Partner', 'SIMPLE-*']);

  const roundtrip = parseCsvValues(toCsvText(parsed));
  assert.deepEqual(roundtrip, parsed);
});

test('buildGenericRecipes adapts dynamically to any domain template without hardcoded words', () => {
  const inputs = [
    { techName: 'REGION', name: 'Region Code', valueType: 'TEXT', sampleValues: ['EU-*'] },
    { techName: 'WEIGHT_KG', name: 'Weight', valueType: 'NUMBER' }
  ];
  const outputs = [{
    techName: 'ROUTE',
    name: 'Route',
    valueType: 'OPTION',
    outputRole: 'DECISION',
    options: [
      { techValue: 'FAST', label: 'Fast Lane', meaning: 'PASS', rank: 1 },
      { techValue: 'HOLD', label: 'Hold', meaning: 'STOP', rank: 2 }
    ]
  }];
  const lists = [{ id: 9, name: 'Priority Zones', matchMode: 'WILDCARD', entryCount: 12 }];

  const recipes = buildGenericRecipes(inputs, outputs, outputs[0], lists, '2026-06-01');
  assert.equal(recipes.length, 6);

  const listRule = recipes.find((r) => r.id === 'managed-list').build();
  assert.equal(listRule.conditions[0].operator, 'IN_LIST');
  assert.equal(listRule.conditions[0].value.listId, 9);

  const tempRule = recipes.find((r) => r.id === 'temporary-rule').build();
  assert.equal(tempRule.reviewBy, '2026-06-15');

  const fallback = recipes.find((r) => r.id === 'fallback-rule').build();
  assert.equal(fallback.defaultRule, true);
  assert.equal(fallback.actions[0].value.entries[0].techValue, 'FAST');

  assert.ok(OPERATOR_HELP.NOT_STARTS_WITH);
  assert.ok(OPERATOR_HELP.NOT_ENDS_WITH);
});

test('buildRuleSummary prefixes shadow mode and buildAuditCsv formats auditor CSV cleanly', () => {
  const shadowRule = {
    name: 'Observe, High',
    number: 7,
    active: true,
    shadowOnly: true,
    group: 'Experiments',
    externalRef: 'POL-42',
    reviewBy: '2026-07-01',
    conditions: [{ variable: { techName: 'AMOUNT' }, operator: 'GREATER_THAN', value: { kind: 'number', ranges: [{ low: 250, high: null }] } }],
    actions: [{ variable: { techName: 'RISK_STEP' }, value: { kind: 'entry', entries: [{ techValue: 'S1' }] } }]
  };
  assert.match(buildRuleSummary(shadowRule, VARS, VARS[2], LISTS), /^\[Shadow only\] Strict SCA when Amount > 250 EUR\.$/);

  const csv = buildAuditCsv(
    [{ position: 1, ruleNumber: 7, name: shadowRule.name, active: true, rule: shadowRule }],
    VARS, VARS[2], LISTS
  );
  assert.match(csv, /^position,rule_number,name,group,external_ref,mode,review_by,decision,plain_summary\n/);
  assert.match(csv, /"Observe, High",Experiments,POL-42,SHADOW,2026-07-01,Strict SCA/);
});
