const ORIGIN = (() => {
  const src = typeof document !== 'undefined' && document.currentScript && document.currentScript.src;
  const marker = '/module-ui/';
  if (src && src.includes(marker)) {
    return src.slice(0, src.indexOf(marker));
  }
  return typeof window !== 'undefined' ? window.location.origin : '';
})();

const authHeaders = () => {
  const token = typeof localStorage !== 'undefined' ? localStorage.getItem('auth_token') : null;
  const value = token && (token.startsWith('Bearer ') ? token : `Bearer ${token}`);
  return value
    ? { Authorization: value, 'Content-Type': 'application/json' }
    : { 'Content-Type': 'application/json' };
};

export class NotConfigured extends Error {
  constructor(payload) {
    super(payload?.message || 'The required data source is not bound yet.');
    this.needKey = payload?.needKey;
    this.notConfigured = true;
  }
}

export class Conflict extends Error {
  constructor(payload) {
    super(payload?.message || 'This item was modified elsewhere. Reload and try again.');
    this.causeCode = payload?.cause;
    this.expectedVersion = payload?.expectedVersion;
    this.actualVersion = payload?.actualVersion;
    this.isConflict = true;
  }
}

export class Invalid extends Error {
  constructor(payload) {
    const violations = payload?.violations || [];
    super(violations.length ? violations[0].message : (payload?.message || 'Validation failed.'));
    this.violations = violations;
    this.isInvalid = true;
  }
}

const readError = async (res) => {
  const body = await res.json().catch(() => null);
  return new Error(body?.message || body?.detail || body?.error || `Request failed (${res.status}).`);
};

const request = async (method, path, body) => {
  const res = await fetch(`${ORIGIN}/api/rule-manager${path}`, {
    method,
    headers: authHeaders(),
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  if (res.status === 503) throw new NotConfigured(await res.json().catch(() => ({})));
  if (res.status === 409) throw new Conflict(await res.json().catch(() => ({})));
  if (res.status === 422) throw new Invalid(await res.json().catch(() => ({})));
  if (!res.ok) throw await readError(res);
  if (res.status === 204) return null;
  const text = await res.text();
  return text ? JSON.parse(text) : null;
};

export const api = {
  get: (path) => request('GET', path),
  post: (path, body) => request('POST', path, body),
  put: (path, body) => request('PUT', path, body),
  del: (path) => request('DELETE', path)
};

const platformRequest = async (method, path, body) => {
  const res = await fetch(`${ORIGIN}/api${path}`, {
    method,
    headers: authHeaders(),
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  if (!res.ok) throw await readError(res);
  if (res.status === 204) return null;
  const text = await res.text();
  return text ? JSON.parse(text) : null;
};

export const platformApi = {
  get: (path) => platformRequest('GET', path),
  put: (path, body) => platformRequest('PUT', path, body)
};

/** Splits multiline textarea text strictly on newlines (preserving commas in names/values). */
export const splitLines = (text) => String(text || '')
  .split(/\r?\n/)
  .map((line) => line.trim())
  .filter((line) => line.length > 0);
