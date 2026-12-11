/**
 * Generic schema parser for Expert Field Curation.
 * Automatically detects and parses:
 *  - SQL CREATE TABLE (...) DDL (Postgres / Oracle / MySQL / SQL Server / Snowflake)
 *  - JSON sample object or array of objects (infers NUMBER vs TEXT + sample values)
 *  - CSV / TSV / semicolon header or one-column-per-line definitions
 */
const TECH_RE = /^[A-Za-z0-9_.]+$/;

export function humanizeColumn(techName) {
  return String(techName || '')
    .replace(/[_.]+/g, ' ')
    .trim()
    .split(/\s+/)
    .map((w) => (w ? w[0].toUpperCase() + w.slice(1).toLowerCase() : ''))
    .join(' ');
}

export function mapSqlType(rawType) {
  const t = String(rawType || '').trim().toUpperCase();
  if (['TEXT', 'NUMBER', 'OPTION', 'LIST', 'SCORE'].includes(t)) return t;
  if (/INT|NUM|DEC|FLOAT|DOUBLE|REAL|MONEY|SERIAL|BIGINT|SMALLINT|TINYINT/.test(t)) return 'NUMBER';
  return 'TEXT';
}

function splitTopLevelCommas(body) {
  const parts = [];
  let depth = 0;
  let cur = '';
  for (let i = 0; i < body.length; i++) {
    const ch = body[i];
    if (ch === '(') depth++;
    else if (ch === ')') depth = Math.max(0, depth - 1);
    if (ch === ',' && depth === 0) {
      parts.push(cur.trim());
      cur = '';
    } else {
      cur += ch;
    }
  }
  if (cur.trim()) parts.push(cur.trim());
  return parts;
}

function parseSqlDdl(text) {
  const stripped = text
    .replace(/--[^\n]*/g, '')
    .replace(/\/\*[\s\S]*?\*\//g, '');
  const openIdx = stripped.indexOf('(');
  const closeIdx = stripped.lastIndexOf(')');
  if (openIdx < 0 || closeIdx <= openIdx) return [];
  const inner = stripped.slice(openIdx + 1, closeIdx);
  const defs = splitTopLevelCommas(inner);
  const out = [];
  const seen = new Set();
  for (const def of defs) {
    if (!def) continue;
    if (/^(PRIMARY\s+KEY|FOREIGN\s+KEY|UNIQUE|CONSTRAINT|CHECK|INDEX|KEY)\b/i.test(def)) continue;
    const m = def.match(/^["`[]?([A-Za-z0-9_.]+)["`\]]?\s+([A-Za-z0-9_]+(?:\s*\([^)]*\))?)/);
    if (!m) continue;
    const techName = m[1].trim();
    if (!TECH_RE.test(techName) || seen.has(techName.toUpperCase())) continue;
    seen.add(techName.toUpperCase());
    out.push({
      techName,
      name: humanizeColumn(techName),
      valueType: mapSqlType(m[2]),
      category: 'Uncurated',
      visibility: 'HIDDEN',
      sampleValues: []
    });
  }
  return out;
}

function parseJsonSample(text) {
  const parsed = JSON.parse(text);
  const rows = Array.isArray(parsed) ? parsed.filter((x) => x && typeof x === 'object') : (parsed && typeof parsed === 'object' ? [parsed] : []);
  if (!rows.length) return [];
  const keys = new Map();
  for (const row of rows.slice(0, 50)) {
    for (const [k, v] of Object.entries(row)) {
      if (!TECH_RE.test(k)) continue;
      const up = k.toUpperCase();
      if (!keys.has(up)) keys.set(up, { techName: k, numeric: false, samples: new Set() });
      const info = keys.get(up);
      if (typeof v === 'number' && Number.isFinite(v)) info.numeric = true;
      if (v != null && typeof v !== 'object' && info.samples.size < 4) {
        const s = String(v).trim();
        if (s) info.samples.add(s);
      }
    }
  }
  return Array.from(keys.values()).map((info) => ({
    techName: info.techName,
    name: humanizeColumn(info.techName),
    valueType: info.numeric ? 'NUMBER' : 'TEXT',
    category: 'Uncurated',
    visibility: 'HIDDEN',
    sampleValues: Array.from(info.samples)
  }));
}

function parseDelimitedOrLines(text) {
  const lines = text.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  if (!lines.length) return [];

  // Single header line with commas/tabs/semicolons -> treat each token as a column name
  if (lines.length === 1 && /[,;\t]/.test(lines[0])) {
    const sep = lines[0].includes('\t') ? '\t' : lines[0].includes(';') ? ';' : ',';
    const seen = new Set();
    return lines[0]
      .split(sep)
      .map((s) => s.replace(/^["'`\s]+|["'`\s]+$/g, ''))
      .filter((s) => TECH_RE.test(s) && !seen.has(s.toUpperCase()) && (seen.add(s.toUpperCase()), true))
      .map((techName) => ({
        techName,
        name: humanizeColumn(techName),
        valueType: 'TEXT',
        category: 'Uncurated',
        visibility: 'HIDDEN',
        sampleValues: []
      }));
  }

  // Multi-line: either "COLUMN_NAME" or "COLUMN_NAME, NUMBER[, Category[, Label]]"
  const seen = new Set();
  const out = [];
  for (const line of lines) {
    const sep = line.includes('\t') ? '\t' : line.includes(';') ? ';' : line.includes(',') ? ',' : /\s+/;
    const parts = line.split(sep).map((s) => s.replace(/^["'`\s]+|["'`\s]+$/g, '')).filter(Boolean);
    if (!parts.length) continue;
    const techName = parts[0];
    if (/^(column_name|tech_name|field_name)$/i.test(techName)) continue;
    if (!TECH_RE.test(techName) || seen.has(techName.toUpperCase())) continue;
    seen.add(techName.toUpperCase());
    out.push({
      techName,
      name: parts[3] || humanizeColumn(techName),
      valueType: parts[1] ? mapSqlType(parts[1]) : 'TEXT',
      category: parts[2] || 'Uncurated',
      visibility: 'HIDDEN',
      sampleValues: []
    });
  }
  return out;
}

export function parseSchemaInput(raw) {
  const text = String(raw || '').trim();
  if (!text) return { format: 'empty', columns: [] };

  if (/^[\[{]/.test(text)) {
    try {
      const cols = parseJsonSample(text);
      if (cols.length) return { format: 'JSON', columns: cols };
    } catch {
      // fall through
    }
  }
  if (/CREATE\s+TABLE/i.test(text)) {
    const cols = parseSqlDdl(text);
    if (cols.length) return { format: 'SQL DDL', columns: cols };
  }
  return { format: 'CSV / List', columns: parseDelimitedOrLines(text) };
}
