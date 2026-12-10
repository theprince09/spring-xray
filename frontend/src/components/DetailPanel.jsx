import { KIND_LABEL, EDGE_LABEL, sourceUrl } from '../model.js';
import MethodTag from './MethodTag.jsx';

function Link({ href, children }) {
  return href ? (
    <a href={href} target="_blank" rel="noreferrer">
      {children}
    </a>
  ) : (
    children
  );
}

function RelationList({ title, items, nodesById, onSelect }) {
  if (!items.length) return null;
  return (
    <section className="panel__section">
      <h3>{title}</h3>
      <ul className="rel-list">
        {items.map((e, i) => {
          const other = nodesById.get(e.id);
          return (
            <li key={i}>
              <button className="rel-list__item" onClick={() => onSelect(e.id)}>
                <span className="mono">{other?.name ?? e.id}</span>
                <span className="rel-list__how">
                  {EDGE_LABEL[e.type]}
                  {e.via ? `, ${e.via.toLowerCase()}` : ''}
                </span>
              </button>
            </li>
          );
        })}
      </ul>
    </section>
  );
}

export default function DetailPanel({ data, nodeId, view, onSelect, onClose, onOpenHealth, onFocus, onImpact, onTrace }) {
  const nodesById = new Map(data.graph.nodes.map((n) => [n.id, n]));
  const node = nodesById.get(nodeId);
  if (!node) return null;

  const out = data.graph.edges.filter((e) => e.from === nodeId).map((e) => ({ ...e, id: e.to }));
  const inc = data.graph.edges.filter((e) => e.to === nodeId).map((e) => ({ ...e, id: e.from }));
  const routes = data.endpoints.filter((e) => e.controllerId === nodeId);
  const entity = data.entities.entities.find((e) => e.id === nodeId);
  const findings = (data.smells ?? []).filter((s) => s.classId === nodeId);

  return (
    <aside className="panel" aria-label={`Details for ${node.name}`}>
      <header className="panel__head">
        <div>
          <p className="panel__kind">
            {KIND_LABEL[node.kind]}
            {node.inferred && <span className="panel__guess"> guessed from its name</span>}
          </p>
          <h2 className="mono panel__name">{node.name}</h2>
          <p className="panel__pkg mono">{node.packageName}</p>
        </div>
        <button className="icon-btn" onClick={onClose} aria-label="Close details">
          ×
        </button>
      </header>

      <p className="panel__meta">
        <Link href={sourceUrl(data.repo, node.path, node.line)}>Open on GitHub</Link>
        <span>{node.lines} lines</span>
      </p>

      <div className="panel__actions">
        <button className="btn-secondary" onClick={() => onFocus(nodeId)} aria-pressed={view?.mode === 'focus' && view.subject === nodeId}>
          Focus
        </button>
        <button className="btn-secondary" onClick={() => onImpact(nodeId)} aria-pressed={view?.mode === 'impact' && view.subject === nodeId}>
          Blast radius
        </button>
      </div>

      {view?.mode === 'impact' && view.subject === nodeId && (
        <section className="panel__section impact">
          <h3>If {node.name} changes</h3>
          <p>
            {view.ids.size - 1} other class{view.ids.size - 1 === 1 ? '' : 'es'} depend on it, directly or through others
            {view.endpoints.length > 0 ? `, and these ${view.endpoints.length} endpoint${view.endpoints.length === 1 ? '' : 's'} run through it:` : '. No endpoint runs through it.'}
          </p>
          {view.endpoints.length > 0 && (
            <ul className="route-mini">
              {view.endpoints.map((r, i) => (
                <li key={i}>
                  <MethodTag method={r.httpMethod} />
                  <button className="linkish mono" onClick={() => onTrace(r)}>{r.path}</button>
                </li>
              ))}
            </ul>
          )}
        </section>
      )}

      {node.annotations.length > 0 && (
        <div className="chips">
          {node.annotations.map((a) => (
            <span key={a} className="chip mono">
              @{a}
            </span>
          ))}
        </div>
      )}

      {findings.length > 0 && (
        <section className="panel__section">
          <h3>Findings</h3>
          <ul className="panel-findings">
            {findings.map((s, i) => (
              <li key={i}>
                <span className={`sev sev--${s.severity.toLowerCase()}`}>{s.severity.toLowerCase()}</span>
                <span>{s.title}</span>
              </li>
            ))}
          </ul>
          <button className="linkish" onClick={onOpenHealth}>
            Open in Code health
          </button>
        </section>
      )}

      <RelationList title="Depends on" items={out} nodesById={nodesById} onSelect={onSelect} />
      <RelationList title="Used by" items={inc} nodesById={nodesById} onSelect={onSelect} />

      {routes.length > 0 && (
        <section className="panel__section">
          <h3>Routes</h3>
          <ul className="route-mini">
            {routes.map((r, i) => (
              <li key={i}>
                <MethodTag method={r.httpMethod} />
                <button className="linkish mono" onClick={() => onTrace(r)} title="Trace this request">{r.path}</button>
              </li>
            ))}
          </ul>
        </section>
      )}

      {entity && (
        <section className="panel__section">
          <h3>{entity.table ? `Table ${entity.table}` : 'Fields'}</h3>
          <ul className="field-mini">
            {entity.fields.map((f) => (
              <li key={f.name}>
                <span className="mono">{f.name}</span>
                <span className="field-mini__type mono">{f.type}</span>
                {f.id && <span className="tag">id</span>}
                {f.relation && <span className="tag">{f.relation.toLowerCase().replaceAll('_', ' ')}</span>}
              </li>
            ))}
          </ul>
        </section>
      )}

      {out.length === 0 && inc.length === 0 && routes.length === 0 && !entity && (
        <p className="panel__empty">Nothing in this repo depends on this class, and it doesn't depend on anything here.</p>
      )}
    </aside>
  );
}
