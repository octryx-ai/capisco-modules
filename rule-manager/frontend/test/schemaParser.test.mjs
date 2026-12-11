import test from 'node:test';
import assert from 'node:assert/strict';
import { parseSchemaInput } from '../src/schemaParser.js';

test('parseSchemaInput parses SQL CREATE TABLE DDL with types and skips constraints', () => {
  const ddl = `
    CREATE TABLE routing_events (
      event_id BIGINT NOT NULL,
      region_code VARCHAR(32),
      weight_kg NUMERIC(10, 2),
      partner_name TEXT,
      PRIMARY KEY (event_id),
      CONSTRAINT chk_weight CHECK (weight_kg >= 0)
    );
  `;
  const res = parseSchemaInput(ddl);
  assert.equal(res.format, 'SQL DDL');
  assert.deepEqual(res.columns.map((c) => [c.techName, c.valueType]), [
    ['event_id', 'NUMBER'],
    ['region_code', 'TEXT'],
    ['weight_kg', 'NUMBER'],
    ['partner_name', 'TEXT']
  ]);
  assert.equal(res.columns[0].visibility, 'HIDDEN');
});

test('parseSchemaInput parses JSON sample objects and collects sample values', () => {
  const res = parseSchemaInput('[{"REGION":"EU-NORTH","WEIGHT":42.5},{"REGION":"APAC-JP","WEIGHT":18}]');
  assert.equal(res.format, 'JSON');
  assert.equal(res.columns.length, 2);
  assert.equal(res.columns[0].valueType, 'TEXT');
  assert.deepEqual(res.columns[0].sampleValues, ['EU-NORTH', 'APAC-JP']);
  assert.equal(res.columns[1].valueType, 'NUMBER');
});

test('parseSchemaInput parses CSV headers and multi-line typed column lists', () => {
  const csv = parseSchemaInput('REGION_CODE, PARTNER_NAME, WEIGHT_KG');
  assert.equal(csv.columns.length, 3);

  const typed = parseSchemaInput('column_name,data_type,category\nWEIGHT_KG,numeric,Metrics\nREGION_CODE,varchar,Location');
  assert.deepEqual(typed.columns.map((c) => [c.techName, c.valueType, c.category]), [
    ['WEIGHT_KG', 'NUMBER', 'Metrics'],
    ['REGION_CODE', 'TEXT', 'Location']
  ]);
});
