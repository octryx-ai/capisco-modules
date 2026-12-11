/**
 * Fast, diacritic-aware, typo-tolerant fuzzy matcher mirroring the backend FuzzySearch engine.
 * Finds exact, prefix, substring, Damerau-Levenshtein (1-2 typos), and subsequence matches
 * across rule names, descriptions, condition variables, inline values, and variable catalogues.
 */
export const normalizeText = (raw) => String(raw ?? '')
  .toLowerCase()
  .replace(/ß/g, 'ss')
  .normalize('NFD')
  .replace(/[\u0300-\u036f]/g, '')
  .trim();

const damerauLevenshtein = (a, b, maxDist) => {
  const m = a.length;
  const n = b.length;
  if (Math.abs(m - n) > maxDist) return maxDist + 1;
  const d = Array.from({ length: m + 1 }, () => new Array(n + 1).fill(0));
  for (let i = 0; i <= m; i++) d[i][0] = i;
  for (let j = 0; j <= n; j++) d[0][j] = j;
  for (let i = 1; i <= m; i++) {
    let rowMin = maxDist + 1;
    for (let j = 1; j <= n; j++) {
      const cost = a[i - 1] === b[j - 1] ? 0 : 1;
      let val = Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost);
      if (i > 1 && j > 1 && a[i - 1] === b[j - 2] && a[i - 2] === b[j - 1]) {
        val = Math.min(val, d[i - 2][j - 2] + 1);
      }
      d[i][j] = val;
      if (val < rowMin) rowMin = val;
    }
    if (rowMin > maxDist) return maxDist + 1;
  }
  return d[m][n];
};

const subsequenceScore = (needle, haystack) => {
  let ni = 0;
  let first = -1;
  let last = -1;
  for (let hi = 0; hi < haystack.length && ni < needle.length; hi++) {
    if (haystack[hi] === needle[ni]) {
      if (first < 0) first = hi;
      last = hi;
      ni++;
    }
  }
  if (ni < needle.length) return 0;
  const span = (last - first) + 1;
  if (span > needle.length * 2 + 2) return 0;
  return span <= needle.length + 2 ? 45 : 36;
};

export const scoreToken = (normToken, rawCandidate) => {
  const cand = normalizeText(rawCandidate);
  if (!cand || !normToken) return 0;
  if (cand === normToken) return 100;
  if (cand.startsWith(normToken)) return 92;

  const idx = cand.indexOf(normToken);
  if (idx >= 0) {
    const before = idx > 0 ? cand[idx - 1] : ' ';
    const boundary = !/[a-z0-9]/.test(before);
    return boundary ? 86 : 75;
  }

  const maxDist = normToken.length >= 7 ? 2 : normToken.length >= 4 ? 1 : 0;
  if (maxDist > 0) {
    const words = cand.split(/[^a-z0-9]+/);
    let best = 0;
    for (const w of words) {
      if (!w) continue;
      if (Math.abs(w.length - normToken.length) <= maxDist) {
        const dist = damerauLevenshtein(normToken, w, maxDist);
        if (dist <= maxDist) best = Math.max(best, dist === 1 ? 68 : 56);
      }
      if (w.length > normToken.length + 1) {
        const dist = damerauLevenshtein(normToken, w.slice(0, normToken.length), 1);
        if (dist <= 1) best = Math.max(best, 62);
      }
    }
    if (best > 0) return best;
  }

  if (normToken.length >= 3) {
    return subsequenceScore(normToken, cand);
  }
  return 0;
};

/**
 * Matches a multi-word query against labeled candidate strings.
 * Returns { score, matches: [{ field, snippet, score }] } or null when not all tokens match.
 */
export const fuzzyMatchCandidates = (query, candidates) => {
  const norm = normalizeText(query);
  if (!norm) return { score: 100, matches: [] };
  const tokens = norm.split(/\s+/).filter(Boolean);
  const hits = [];

  for (const token of tokens) {
    let best = null;
    for (const c of candidates) {
      if (!c?.text) continue;
      const s = scoreToken(token, c.text);
      if (s > 0 && (!best || s > best.score)) {
        const txt = String(c.text);
        best = { field: c.field, snippet: txt.length > 90 ? `${txt.slice(0, 89)}…` : txt, score: s };
      }
    }
    if (!best) return null;
    hits.push(best);
  }

  hits.sort((a, b) => b.score - a.score);
  const avg = Math.round(hits.reduce((sum, h) => sum + h.score, 0) / hits.length);
  return { score: avg, matches: hits };
};

/** Extracts all searchable text candidates from a CanonicalRule item (excluding remote list entries). */
export const extractRuleCandidates = (item, varDisplayMap) => {
  const r = item?.rule || {};
  const out = [];
  if (item?.name) out.push({ field: 'name', text: item.name });
  if (r.description) out.push({ field: 'description', text: r.description });
  if (r.group) out.push({ field: 'group', text: r.group });
  if (r.externalRef) out.push({ field: 'ref', text: r.externalRef });
  if (item?.ruleNumber != null) {
    out.push({ field: 'ruleNumber', text: `#${item.ruleNumber}` });
    out.push({ field: 'ruleNumber', text: String(item.ruleNumber) });
  }
  const collectVal = (label, v) => {
    if (!v) return;
    if (v.kind === 'text') (v.values || []).forEach((s) => out.push({ field: label, text: s }));
    else if (v.kind === 'entry') (v.entries || []).forEach((e) => out.push({ field: label, text: e.techValue }));
    else if (v.kind === 'number') (v.ranges || []).forEach((rg) => {
      if (rg.low != null) out.push({ field: label, text: String(rg.low) });
      if (rg.high != null) out.push({ field: label, text: String(rg.high) });
    });
    else if (v.kind === 'listRef' && v.listName) out.push({ field: `list:${v.listName}`, text: v.listName });
    else if (v.kind === 'composite') (v.terms || []).forEach((t) => collectVal(label, t.value));
  };
  (r.conditions || []).forEach((c) => {
    const tech = c.variable?.techName || '';
    if (tech) {
      out.push({ field: 'variable', text: tech });
      const disp = varDisplayMap?.get(tech.toUpperCase());
      if (disp) out.push({ field: 'variable', text: disp });
    }
    collectVal(`condition:${tech}`, c.value);
  });
  (r.actions || []).forEach((a) => {
    const tech = a.variable?.techName || '';
    if (tech) out.push({ field: 'action', text: tech });
    collectVal(`action:${tech}`, a.value);
  });
  return out;
};
