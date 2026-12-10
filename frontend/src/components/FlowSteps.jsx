import { KIND_LABEL, sourceUrl } from '../model.js';

/** The request path as an indented call list. */
export default function FlowSteps({ steps, repo, onSelectClass }) {
  if (!steps?.length) return null;
  if (steps.length === 1) {
    return <p className="muted flow-empty">This handler doesn't call any service or repository in this repo.</p>;
  }
  return (
    <ol className="flow-steps" aria-label="Request flow">
      {steps.map((s, i) => {
        const href = sourceUrl(repo, s.file, s.line);
        return (
          <li key={i} className={`flow-step flow-step--${s.kind.toLowerCase()}`} style={{ paddingLeft: 12 + s.depth * 20, '--i': i }}>
            <span className="flow-step__kind">{s.kind === 'ENTITY' ? 'Table' : KIND_LABEL[s.kind]}</span>
            <button className="linkish mono" onClick={() => onSelectClass?.(s.classId)}>
              {s.className}
              {s.method ? `.${s.method}()` : ''}
            </button>
            {s.note && <span className="flow-step__note">{s.note}</span>}
            {href && s.method && (
              <a className="flow-step__src" href={href} target="_blank" rel="noreferrer" aria-label={`Open ${s.className}.${s.method} on GitHub`}>
                L{s.line}
              </a>
            )}
          </li>
        );
      })}
    </ol>
  );
}
