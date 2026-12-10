import { useMemo, useState } from 'react';
import { explainSmell } from '../api.js';
import { sourceUrl } from '../model.js';
import AiAnswer from './AiAnswer.jsx';
import ScoreCard from './ScoreCard.jsx';

export const SEVERITY_LABEL = { HIGH: 'High', MEDIUM: 'Medium', LOW: 'Low' };

function Snippet({ start, code, highlight }) {
  if (!code) return null;
  return (
    <pre className="code code--numbered" aria-label="Source excerpt" tabIndex={0}>
      {code.split('\n').map((line, i) => (
        <span key={i} className={start + i === highlight ? 'hl' : undefined}>
          <i>{start + i}</i>
          {line || ' '}
          {'\n'}
        </span>
      ))}
    </pre>
  );
}

function Finding({ smell, repo, aiEnabled, onSelectClass }) {
  const [open, setOpen] = useState(false);
  const [ai, setAi] = useState({ state: 'idle', text: '', error: '' });
  const href = sourceUrl(repo, smell.file, smell.line);

  async function explain() {
    setAi({ state: 'loading', text: '', error: '' });
    try {
      const res = await explainSmell(smell);
      setAi({ state: 'done', text: res.text, error: '' });
    } catch (e) {
      setAi({ state: 'error', text: '', error: e.message });
    }
  }

  return (
    <li className={`finding finding--${smell.severity.toLowerCase()}`}>
      <button className="finding__head" onClick={() => setOpen((o) => !o)} aria-expanded={open}>
        <span className={`sev sev--${smell.severity.toLowerCase()}`}>{SEVERITY_LABEL[smell.severity]}</span>
        <span className="finding__title">{smell.title}</span>
        <span className="finding__where mono">{smell.className}</span>
        <span className="finding__chev" aria-hidden="true">{open ? '−' : '+'}</span>
      </button>
      {open && (
        <div className="finding__body">
          <p>{smell.detail}</p>
          <p className="finding__links">
            <button className="linkish" onClick={() => onSelectClass(smell.classId)}>
              Show {smell.className} in the graph
            </button>
            {href && (
              <a href={href} target="_blank" rel="noreferrer">
                {smell.file.split('/').pop()}:{smell.line} on GitHub
              </a>
            )}
          </p>
          <Snippet start={smell.snippetStart} code={smell.snippet} highlight={smell.line} />
          <div className="fix">
            <h4>How to fix it</h4>
            <p>{smell.fix}</p>
          </div>
          {aiEnabled && ai.state === 'idle' && (
            <button className="btn-secondary" onClick={explain}>
              Explain this code with AI
            </button>
          )}
          {ai.state === 'loading' && <p className="muted" aria-live="polite">Asking Gemini about this code…</p>}
          {ai.state === 'error' && (
            <p className="error" role="alert">
              {ai.error}{' '}
              <button className="linkish" onClick={explain}>
                Try again
              </button>
            </p>
          )}
          {ai.state === 'done' && (
            <div className="ai">
              <h4>AI explanation</h4>
              <AiAnswer text={ai.text} />
              <p className="fineprint">Written by Gemini from the excerpt above. The finding itself comes from a fixed rule.</p>
            </div>
          )}
        </div>
      )}
    </li>
  );
}

export default function HealthView({ data, aiEnabled, onSelectClass, onOpenSecurity }) {
  const [filter, setFilter] = useState('ALL');
  const smells = data.smells ?? [];
  const counts = data.smellCounts ?? {};
  const shown = useMemo(() => (filter === 'ALL' ? smells : smells.filter((s) => s.severity === filter)), [smells, filter]);

  return (
    <div className="health">
      <ScoreCard data={data} onOpenSecurity={onOpenSecurity} />
      <h2 className="sec-h">Code findings</h2>
      {smells.length === 0 ? (
        <p className="muted">
          None of the code rules matched: no field injection, circular dependencies, ignored @Transactional methods,
          entities in the API or eager collections.
        </p>
      ) : (
        <>
          <div className="health__bar" role="group" aria-label="Filter by severity">
            {['ALL', 'HIGH', 'MEDIUM', 'LOW'].map((s) => (
              <button key={s} className="pill" aria-pressed={filter === s} onClick={() => setFilter(s)}>
                {s === 'ALL' ? `All ${smells.length}` : `${SEVERITY_LABEL[s]} ${counts[s] ?? 0}`}
              </button>
            ))}
          </div>
          <ul className="findings">
            {shown.map((s, i) => (
              <Finding key={`${s.rule}-${s.classId}-${s.line}-${i}`} smell={s} repo={data.repo} aiEnabled={aiEnabled} onSelectClass={onSelectClass} />
            ))}
          </ul>
        </>
      )}
      <p className="fineprint health__note">
        Findings come from fixed rules over the parsed code, so the same commit always gives the same list. Some are
        judgment calls: a small CRUD app can reasonably keep a repository in its controller.
      </p>
    </div>
  );
}
