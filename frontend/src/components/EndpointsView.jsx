import { useMemo, useState } from 'react';
import MethodTag from './MethodTag.jsx';
import { sourceUrl } from '../model.js';
import { accessText } from '../report.js';
import FlowSteps from './FlowSteps.jsx';
import { AccessTag } from './SecurityView.jsx';
import { RouteNotes } from './OverviewView.jsx';

/** Highlights {path} variables so they read as slots, not text. */
function PathText({ path }) {
  const parts = path.split(/(\{[^}]+\})/g);
  return (
    <span className="mono route__path">
      {parts.map((p, i) =>
        p.startsWith('{') ? (
          <span key={i} className="route__var">
            {p}
          </span>
        ) : (
          p
        ),
      )}
    </span>
  );
}

export default function EndpointsView({ data, onSelectClass, onTrace }) {
  const [q, setQ] = useState('');
  const [open, setOpen] = useState(null);

  const groups = useMemo(() => {
    const needle = q.trim().toLowerCase();
    const list = data.endpoints.filter(
      (e) =>
        !needle ||
        `${e.httpMethod} ${e.path} ${e.controllerName} ${e.handler} ${e.access ? accessText(e.access) : ''}`
          .toLowerCase()
          .includes(needle),
    );
    const byController = new Map();
    for (const e of list) {
      if (!byController.has(e.controllerId)) byController.set(e.controllerId, []);
      byController.get(e.controllerId).push(e);
    }
    return [...byController.entries()];
  }, [data, q]);

  if (data.endpoints.length === 0) {
    return (
      <div className="empty">
        <h2>No REST endpoints found</h2>
        <p>This repo has no methods with @GetMapping, @PostMapping or @RequestMapping on a controller.</p>
        <RouteNotes o={data.overview} />
      </div>
    );
  }

  return (
    <div className="endpoints">
      <RouteNotes o={data.overview} />
      <div className="endpoints__bar">
        <input
          type="search"
          value={q}
          onChange={(e) => setQ(e.target.value)}
          placeholder="Filter by path, method, controller or access (e.g. public)"
          aria-label="Filter endpoints"
        />
        <span className="muted">
          {groups.reduce((n, [, l]) => n + l.length, 0)} of {data.endpoints.length}
        </span>
      </div>

      {groups.map(([controllerId, routes]) => (
        <section key={controllerId} className="route-group">
          <h3>
            <button className="linkish mono" onClick={() => onSelectClass(controllerId)}>
              {routes[0].controllerName}
            </button>
          </h3>
          <ul>
            {routes.map((r, i) => {
              const id = `${r.httpMethod} ${r.path} ${r.handler}`;
              const expanded = open === id;
              return (
                <li key={i} className={`route-wrap ${expanded ? 'is-open' : ''}`}>
                  <div className="route">
                    <MethodTag method={r.httpMethod} />
                    <PathText path={r.path} />
                    <AccessTag access={r.access} />
                    <span className="route__params">
                      {r.params.map((p) => (
                        <span key={p.name + p.source} className={`param param--${p.source.toLowerCase()}`} title={`${p.type}${p.required ? ', required' : ', optional'}`}>
                          {p.name}
                          {!p.required && '?'}
                          <em>{p.source.toLowerCase()}</em>
                        </span>
                      ))}
                    </span>
                    <span className="route__actions">
                      <button className="btn-quiet" aria-expanded={expanded} onClick={() => setOpen(expanded ? null : id)}>
                        {expanded ? 'Hide path' : 'Trace'}
                      </button>
                      <a className="route__handler mono" href={sourceUrl(data.repo, r.file, r.line) ?? undefined} target="_blank" rel="noreferrer">
                        {r.handler}()
                      </a>
                    </span>
                  </div>
                  {expanded && (
                    <div className="route__flow">
                      <FlowSteps steps={r.flow} repo={data.repo} onSelectClass={onSelectClass} />
                      <button className="btn-secondary" onClick={() => onTrace(r)}>Show on the graph</button>
                    </div>
                  )}
                </li>
              );
            })}
          </ul>
        </section>
      ))}
      {groups.length === 0 && <p className="muted">No endpoint matches “{q}”.</p>}
    </div>
  );
}
