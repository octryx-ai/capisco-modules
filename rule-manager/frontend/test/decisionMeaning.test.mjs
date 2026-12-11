import test from 'node:test';
import assert from 'node:assert/strict';
import { meaningBadgeClass, resolveRuleDecision, sortedDecisionOptions } from '../src/decisionMeaning.js';

const decisionVariable = {
  techName: 'ACTION_CODE',
  name: 'Action',
  options: [
    { techValue: '2', label: 'Decline', meaning: 'STOP', effectiveMeaning: 'STOP', rank: 4 },
    { techValue: '0', label: 'Frictionless', meaning: 'PASS', effectiveMeaning: 'PASS', rank: 1 },
    { techValue: '11', label: 'strict SCA', meaning: 'CHECK', effectiveMeaning: 'CHECK', rank: 3 },
    { techValue: '1', label: 'SCA', meaning: 'CHECK', effectiveMeaning: 'CHECK', rank: 2 }
  ]
};

test('badge colour comes strictly from meaning, including non-keyword values like "strict SCA"', () => {
  const rule = {
    actions: [
      { variable: { techName: 'HINT_TEXT' }, value: { kind: 'text', values: ['Block hint'] } },
      { variable: { techName: 'ACTION_CODE' }, value: { kind: 'entry', option: true, entries: [{ techValue: '11' }] } }
    ]
  };
  const dec = resolveRuleDecision(rule, decisionVariable);
  assert.equal(dec.label, 'strict SCA');
  assert.equal(dec.meaning, 'CHECK');
  assert.equal(meaningBadgeClass(dec.meaning), 'rm-meaning--CHECK');
});

test('never uses keyword heuristics — a value named "BLOCK" with meaning PASS renders as PASS', () => {
  const customDecision = {
    techName: 'OUT',
    options: [{ techValue: 'BLOCK', label: 'BLOCK', meaning: 'PASS', rank: 1 }]
  };
  const rule = {
    actions: [{ variable: { techName: 'OUT' }, value: { kind: 'entry', option: true, entries: [{ techValue: 'BLOCK' }] } }]
  };
  const dec = resolveRuleDecision(rule, customDecision);
  assert.equal(meaningBadgeClass(dec.meaning), 'rm-meaning--PASS');
});

test('missing meaning defaults to NEUTRAL and options sort mild-to-strong by rank', () => {
  const ordered = sortedDecisionOptions(decisionVariable).map((o) => o.label);
  assert.deepEqual(ordered, ['Frictionless', 'SCA', 'strict SCA', 'Decline']);
  assert.equal(meaningBadgeClass(null), 'rm-meaning--NEUTRAL');
});
