import { bandOf } from './model.js';

/**
 * State of one live scan, fed by the stream's events as they arrive. Kept small on purpose: a 3,000-file
 * repo must not mean 3,000 DOM rows, so only the last lines of the log are kept.
 */
const LOG_MAX = 40;

export function startScan(repo) {
  return {
    repo,
    phase: 'running', // running | waking | error
    wakingSince: 0,
    stage: 'RESOLVE',
    seen: ['RESOLVE'],
    done: 0,
    total: 0,
    failed: 0,
    counts: { web: 0, service: 0, data: 0, domain: 0, entry: 0, other: 0 },
    log: [],
    seq: 0,
    error: '',
    // Every class found so far, for the live map. Appended in place (a 3,000-class scan must not copy it on
    // every event); foundCount changes so React notices.
    found: [],
    foundCount: 0,
  };
}

function pushLog(s, line) {
  s.log.push({ id: s.seq++, ...line });
  if (s.log.length > LOG_MAX) s.log.splice(0, s.log.length - LOG_MAX);
}

export function scanReducer(state, { type, payload }) {
  if (type === 'start') return startScan(payload.repo);
  if (!state) return state;
  const s = { ...state, log: [...state.log], seen: [...state.seen], counts: { ...state.counts } };
  switch (type) {
    case 'stage':
      s.stage = payload.stage;
      if (!s.seen.includes(payload.stage)) s.seen.push(payload.stage);
      pushLog(s, { type: 'stage', text: payload.message });
      return s;
    case 'files':
      s.done = payload.done;
      s.total = payload.total;
      for (const f of payload.files) {
        if (f.failed) {
          s.failed += 1;
          pushLog(s, { type: 'fail', text: `${f.path}  (could not parse)` });
          continue;
        }
        for (const c of f.classes) {
          const band = bandOf(c.kind)?.id ?? 'other';
          s.counts[band] += 1;
          s.found.push({ band, name: c.name, at: performance.now() });
        }
        s.foundCount = s.found.length;
        pushLog(s, { type: 'file', text: f.path, kind: f.classes.find((c) => c.kind !== 'OTHER')?.kind ?? null });
      }
      return s;
    case 'waking':
      s.phase = 'waking';
      s.wakingSince = s.wakingSince || payload.since;
      return s;
    case 'error':
      s.phase = 'error';
      s.error = payload; // an Error with .code (see errors.js)
      return s;
    default:
      return state;
  }
}

/** 0..1 for the progress bar. Parsing is most of the work, so it gets most of the bar. */
export function scanProgress(s) {
  if (!s) return 0;
  const parse = s.total ? s.done / s.total : 0;
  switch (s.stage) {
    case 'RESOLVE': return 0.04;
    case 'CACHED': return 0.9;
    case 'DOWNLOAD': return 0.1;
    case 'PARSE': return 0.15 + 0.75 * parse;
    case 'ANALYZE': return 0.93;
    default: return 1;
  }
}
