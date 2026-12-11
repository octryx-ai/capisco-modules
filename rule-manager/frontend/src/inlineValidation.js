/**
 * Real-time inline guardrails matching canonical-rule-engine v1 bounds and escape syntax,
 * plus RFC-4180-safe CSV import/export preserving commas inside quoted values.
 */
export const MAX_INLINE_VALUES = 256;

export const isValidWildcardEscape = (value) => {
  const s = String(value ?? '');
  for (let i = 0; i < s.length; i++) {
    if (s[i] === '\\') {
      if (i + 1 >= s.length) return false;
      const next = s[++i];
      if (next !== '*' && next !== '?' && next !== '#' && next !== '\\') return false;
    }
  }
  return true;
};

/** Returns live inline errors & warnings for an array of text values or wildcard patterns. */
export const validateTextValues = (values, enforceInlineCap = true) => {
  const safe = values || [];
  const invalidLines = [];
  for (let i = 0; i < safe.length; i++) {
    if (!isValidWildcardEscape(safe[i])) {
      invalidLines.push({
        line: i + 1,
        value: safe[i],
        message: `Line ${i + 1}: invalid backslash escape in "${safe[i]}" (only \\*, \\?, \\#, \\\\ allowed).`
      });
    }
  }
  const overInlineCap = enforceInlineCap && safe.length > MAX_INLINE_VALUES;
  return { invalidLines, overInlineCap, count: safe.length };
};

/**
 * Parses CSV or newline-separated text into clean entry strings.
 * Preserves commas inside RFC-4180 quoted cells (e.g. "Example Corp., Ltd.").
 */
export const parseCsvValues = (rawText) => {
  const lines = String(rawText || '').split(/\r?\n/);
  const out = [];
  for (let i = 0; i < lines.length; i++) {
    const raw = lines[i].trim();
    if (!raw) continue;
    let firstCell;
    if (raw.startsWith('"')) {
      let end = 1;
      let buf = '';
      while (end < raw.length) {
        if (raw[end] === '"') {
          if (raw[end + 1] === '"') { buf += '"'; end += 2; continue; }
          break;
        }
        buf += raw[end++];
      }
      firstCell = buf.trim();
    } else {
      firstCell = raw;
    }
    if (!firstCell) continue;
    // Skip common header row on line 1
    if (i === 0 && /^(value|entry|pattern|key|merchant|name)$/i.test(firstCell)) continue;
    out.push(firstCell);
  }
  return out;
};

/** Formats list entries as RFC-4180 CSV text (quoting values that contain commas or quotes). */
export const toCsvText = (values) => {
  const rows = ['value'];
  for (const v of (values || [])) {
    const s = String(v ?? '');
    if (s.includes(',') || s.includes('"') || s.includes('\n')) {
      rows.push(`"${s.replace(/"/g, '""')}"`);
    } else {
      rows.push(s);
    }
  }
  return rows.join('\n');
};
