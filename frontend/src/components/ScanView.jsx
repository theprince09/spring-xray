import { KIND_LABEL } from '../model.js';
import { useEffect, useState } from 'react';
import { scanProgress } from '../scan.js';
import { describeError } from '../errors.js';
import LiveStrata from './LiveStrata.jsx';

const STEPS = [
  ['RESOLVE', 'Resolve commit'],
  ['DOWNLOAD', 'Download'],
  ['PARSE', 'Parse'],
  ['ANALYZE', 'Analyze'],
];

function headline(scan) {
  if (scan.phase === 'error') return describeError(scan.error).title;
  if (scan.phase === 'waking') return 'Waking up the server';
  switch (scan.stage) {
    case 'RESOLVE': return 'Finding the latest commit';
    case 'CACHED': return 'Opening the saved scan';
    case 'DOWNLOAD': return 'Downloading';
    case 'PARSE': return 'Parsing Java files';
    case 'ANALYZE': return 'Tracing requests and running checks';
    default: return 'Done';
  }
}

function useSecondsSince(since) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(t);
  }, []);
  return Math.max(0, Math.round((now - since) / 1000));
}

function Waking({ since, onCancel }) {
  const secs = useSecondsSince(since);
  return (
    <div className="scan__note">
      <p>
        The server sleeps when nobody has used it for a while (it runs on free hosting). It takes up to a minute to
        start; the scan begins on its own as soon as it answers.
      </p>
      <p className="muted" aria-live="off">Waiting {secs} s</p>
      <p className="scan__actions">
        <button className="btn-quiet" onClick={onCancel}>Cancel</button>
      </p>
    </div>
  );
}

/** What went wrong and the next steps that make sense for it. */
function ErrorPanel({ err, onRetry, onCancel, onEdit, onExample }) {
  const d = describeError(err);
  const [left, setLeft] = useState(d.waitSeconds || 0);
  useEffect(() => {
    if (!left) return undefined;
    const t = setTimeout(() => setLeft((s) => s - 1), 1000);
    return () => clearTimeout(t);
  }, [left]);
  useEffect(() => {
    if (d.auto && left === 0) onRetry();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [left]);
  return (
    <div className="scan__note">
      <p className="error" role="alert">{d.detail}</p>
      {d.hint && <p className="muted">{d.hint}</p>}
      <p className="scan__actions">
        {d.retry && (
          <button className="btn-primary" onClick={onRetry} disabled={left > 0} autoFocus>
            {left > 0 ? (d.auto ? `Retrying in ${left} s` : `Try again in ${left} s`) : 'Try again'}
          </button>
        )}
        {d.edit && (
          <button className={d.retry ? 'btn-quiet' : 'btn-primary'} onClick={onEdit} autoFocus={!d.retry}>
            Try another repo
          </button>
        )}
        {d.example && <button className="btn-quiet" onClick={onExample}>Open the sample app</button>}
        <button className="btn-quiet" onClick={onCancel}>Back</button>
      </p>
    </div>
  );
}

/** Shown while a repo is being scanned: real progress from the server, nothing staged. */
export default function ScanView({ scan, onCancel, onRetry, onEdit, onExample }) {
  const p = scanProgress(scan);
  const order = STEPS.map(([id]) => id);
  const cur = order.indexOf(scan.stage);
  const c = scan.counts;
  return (
    <main className="scan" aria-busy={scan.phase === 'running'}>
      <div className="scan__box">
        <p className="scan__repo mono">{scan.repo}</p>
        <h1 className="scan__status" aria-live="polite">
          {headline(scan)}
          {scan.stage === 'PARSE' && scan.total > 0 && <span>{scan.done} of {scan.total}</span>}
        </h1>
        {scan.phase === 'running' && (
          <>
        <div className="scan__bar" role="progressbar" aria-label="Scan progress" aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(p * 100)}>
          <div style={{ width: `${Math.round(p * 100)}%` }} />
        </div>
        {scan.stage !== 'CACHED' && (
          <ol className="scan__steps">
            {STEPS.map(([id, label], i) => (
              <li key={id} className={i < cur ? 'is-done' : i === cur ? 'is-now' : ''}>{label}</li>
            ))}
          </ol>
        )}

          </>
        )}
        {scan.phase === 'error' ? (
          <ErrorPanel err={scan.error} onRetry={onRetry} onCancel={onCancel} onEdit={onEdit} onExample={onExample} />
        ) : scan.phase === 'waking' ? (
          <Waking since={scan.wakingSince} onCancel={onCancel} />
        ) : (
          <>
            {scan.foundCount > 0 && <LiveStrata found={scan.found} count={scan.foundCount} done={false} />}
            <div className={`scan__log${scan.foundCount > 0 ? ' scan__log--short' : ''}`} aria-hidden="true">
              {scan.log.slice(scan.foundCount > 0 ? -6 : -12).map((l) => (
                <div key={l.id} className={l.type}>
                  <span>{l.text}</span>
                  {l.kind && <span className="kind">{KIND_LABEL[l.kind]}</span>}
                </div>
              ))}
            </div>
            <p className="scan__counts">
              <b>{c.web}</b> controllers, <b>{c.service}</b> services, <b>{c.data}</b> repositories,{' '}
              <b>{c.domain}</b> entities found so far
            </p>
            <p className="scan__actions">
              <button className="btn-quiet" onClick={onCancel}>Cancel</button>
            </p>
          </>
        )}
      </div>
    </main>
  );
}
