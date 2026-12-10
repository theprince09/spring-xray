export const API = (import.meta.env.VITE_API_URL || 'http://localhost:8080').replace(/\/$/, '');

async function call(path, options = {}) {
  let res;
  try {
    res = await fetch(`${API}${path}`, {
      ...options,
      headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
    });
  } catch (e) {
    if (e.name === 'AbortError') throw e;
    throw unreachable();
  }
  if (!res.ok) throw await httpError(res);
  return res.json();
}

/** The server can't be reached, or a proxy answered for it while it starts (free hosting sleeps when idle). */
function unreachable() {
  const err = new Error("Couldn't reach the analysis server.");
  err.code = 'NETWORK';
  return err;
}

async function httpError(res) {
  let body = null;
  try {
    body = await res.json();
  } catch {
    /* not JSON: a proxy or the host answered, not our server */
  }
  if (!body && res.status >= 502 && res.status <= 504) return unreachable();
  const err = new Error(body?.detail || `The server answered with ${res.status}.`);
  err.status = res.status;
  err.code = body?.code;
  err.retryAfter = Number(res.headers.get('Retry-After')) || body?.retryAfter;
  err.body = body;
  return err;
}

/** True once the server answers; used to wait for it to wake up. */
export async function ping(signal) {
  try {
    const res = await fetch(`${API}/api/features`, { signal });
    return res.ok;
  } catch (e) {
    if (e.name === 'AbortError') throw e;
    return false;
  }
}

/** Throws an Error whose message is safe to show to people. */
export function analyzeRepo(repoUrl, signal) {
  return call('/api/analyze', { method: 'POST', body: JSON.stringify({ repoUrl }), signal });
}

export function explainSmell(smell) {
  return call('/api/explain', {
    method: 'POST',
    body: JSON.stringify({
      rule: smell.rule,
      title: smell.title,
      detail: smell.detail.slice(0, 1200),
      className: smell.className,
      snippet: (smell.snippet || smell.className).slice(0, 4000),
    }),
  });
}

export async function getFeatures() {
  try {
    return await call('/api/features');
  } catch {
    return { aiExplain: false };
  }
}

export async function getRecent() {
  try {
    return await call('/api/recent');
  } catch {
    return [];
  }
}

export async function loadSample() {
  const res = await fetch('/demo.json');
  if (!res.ok) throw new Error("Couldn't load the sample app.");
  return res.json();
}

/** URL of the README badge for a repo. */
export function badgeUrl(owner, name) {
  return `${API}/api/badge/${encodeURIComponent(owner)}/${encodeURIComponent(name)}.svg`;
}

/**
 * Runs an analysis as a live stream (Server-Sent Events over a POST). Calls onEvent(name, data) for every
 * "stage", "files", "result" and "error" event, and resolves with the result. Falls back to the plain
 * endpoint when the server has no stream (an older backend).
 */
export async function analyzeStream(repoUrl, { signal, onEvent }) {
  let res;
  try {
    res = await fetch(`${API}/api/analyze/stream`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
      body: JSON.stringify({ repoUrl }),
      signal,
    });
  } catch (e) {
    if (e.name === 'AbortError') throw e;
    throw unreachable();
  }
  if (res.status === 404 || res.status === 405) {
    const result = await analyzeRepo(repoUrl, signal);
    onEvent('result', result);
    return result;
  }
  if (!res.ok || !res.body) throw await httpError(res);

  const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = '';
  let result = null;
  for (;;) {
    let chunk;
    try {
      chunk = await reader.read();
    } catch (e) {
      if (e.name === 'AbortError') throw e;
      const err = new Error('The connection closed before the scan finished.');
      err.code = 'STREAM_CLOSED';
      throw err;
    }
    const { value, done } = chunk;
    if (done) break;
    buffer += value;
    // Events are separated by a blank line; keep any half event for the next chunk.
    const parts = buffer.split(/\r?\n\r?\n/);
    buffer = parts.pop();
    for (const part of parts) {
      let name = 'message';
      const data = [];
      for (const line of part.split(/\r?\n/)) {
        if (line.startsWith('event:')) name = line.slice(6).trim();
        else if (line.startsWith('data:')) data.push(line.slice(5).replace(/^ /, ''));
      }
      if (data.length === 0) continue;
      const payload = JSON.parse(data.join('\n'));
      if (name === 'error') {
        const err = new Error(payload.detail || 'The analysis failed.');
        err.status = payload.status;
        err.code = payload.code;
        err.retryAfter = payload.retryAfter;
        throw err;
      }
      if (name === 'result') result = payload;
      onEvent(name, payload);
    }
  }
  if (!result) {
    const err = new Error('The connection closed before the scan finished.');
    err.code = 'STREAM_CLOSED';
    throw err;
  }
  return result;
}
