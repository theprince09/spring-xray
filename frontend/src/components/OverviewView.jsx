import { useMemo } from 'react';
import MethodTag from './MethodTag.jsx';
import { AccessTag } from './SecurityView.jsx';
import { KIND_LABEL, sourceUrl } from '../model.js';
import { GRADE_TONE } from '../report.js';

const LAYER_WORDS = new Set([
  'controller', 'controllers', 'web', 'rest', 'api', 'resource', 'resources', 'service', 'services', 'impl',
  'repository', 'repositories', 'repo', 'dao', 'model', 'models', 'entity', 'entities', 'domain', 'dto', 'dtos',
  'config', 'configuration', 'security', 'exception', 'exceptions', 'util', 'utils', 'mapper', 'mappers',
  'payload', 'request', 'response', 'filter', 'jwt', 'common',
]);

const MODULE_KINDS = ['CONTROLLER', 'SERVICE', 'REPOSITORY', 'ENTITY'];
const KIND_PLURAL = { CONTROLLER: 'Controllers', SERVICE: 'Services', REPOSITORY: 'Repositories', ENTITY: 'Entities' };

function commonPackage(pkgs) {
  if (!pkgs.length) return '';
  let parts = pkgs[0].split('.');
  for (const p of pkgs) {
    const q = p.split('.');
    let i = 0;
    while (i < parts.length && i < q.length && parts[i] === q[i]) i++;
    parts = parts.slice(0, i);
  }
  return parts.join('.');
}

/** Top-level packages under the shared base package, with what each holds. */
function modulesOf(nodes, plain) {
  const own = nodes.filter((n) => n.packageName != null);
  const base = commonPackage(own.map((n) => n.packageName));
  const map = new Map();
  for (const n of own) {
    const rest = n.packageName.slice(base.length).replace(/^\./, '');
    const name = rest.split('.')[0] || '(base package)';
    if (!map.has(name)) map.set(name, { name, total: 0, kinds: {} });
    const m = map.get(name);
    m.total += 1;
    m.kinds[n.kind] = (m.kinds[n.kind] || 0) + 1;
  }
  const list = [...map.values()].sort((a, b) => b.total - a.total);
  const named = list.filter((m) => m.name !== '(base package)');
  const layered = named.filter((m) => LAYER_WORDS.has(m.name.toLowerCase())).length;
  const style = plain || named.length < 2 ? null : layered * 2 >= named.length ? 'layer' : 'feature';
  return { base, list, style };
}

function mostCommon(items) {
  const counts = new Map();
  for (const it of items) {
    const c = counts.get(it.classId) || { step: it, n: 0 };
    c.n += 1;
    counts.set(it.classId, c);
  }
  return [...counts.values()].sort((a, b) => b.n - a.n)[0]?.step ?? null;
}

/** A short, ordered path through the code for someone opening the repo for the first time. */
const moduleOf = (path) => (path || '').split('src/main/')[0];

function readingPath(data, overview) {
  const nodes = data.graph.nodes;
  const byId = new Map(nodes.map((n) => [n.id, n]));

  const perController = new Map();
  for (const e of data.endpoints) {
    if (!perController.has(e.controllerId)) perController.set(e.controllerId, []);
    perController.get(e.controllerId).push(e);
  }
  // The controller whose endpoints reach the most classes, so the path that follows goes deep into the app.
  const reachOf = (eps) => new Set(eps.flatMap((e) => e.flow.map((s) => s.classId))).size;
  const [topId, topEndpoints] =
    [...perController.entries()].sort((a, b) => reachOf(b[1]) - reachOf(a[1]) || b[1].length - a[1].length)[0] || [];
  const top = topId && byId.get(topId);
  // In a repo with several apps, keep the whole path inside the app that serves that controller.
  const home = top && overview?.apps?.length ? moduleOf(top.path) : null;
  const sameApp = (n) => home == null || moduleOf(n.path) === home;

  const steps = [];
  const entryNode = overview?.apps?.length
    ? nodes.find((n) => n.kind === 'APPLICATION' && sameApp(n))
    : overview?.entry && nodes.find((n) => n.path === overview.entry.file && n.name === overview.entry.className);
  if (entryNode) {
    const hooks = (overview?.startupHooks || []).filter((h) => h.className === entryNode.name).length;
    steps.push({
      node: entryNode,
      why: `Where the app starts${hooks ? `; it also runs ${hooks === 1 ? 'a task' : `${hooks} tasks`} at startup` : ''}.`,
    });
  }
  const isSecurity = (n) => n.kind === 'CONFIG' && (n.annotations.includes('EnableWebSecurity') || /secur/i.test(n.name));
  const security = nodes.find((n) => isSecurity(n) && sameApp(n)) || nodes.find(isSecurity);
  if (security) steps.push({ node: security, why: 'Decides which requests need a login and which roles can call what.' });

  if (top) {
    steps.push({
      node: top,
      why: `Its ${topEndpoints.length === 1 ? 'endpoint reaches' : `${topEndpoints.length} endpoints reach`} more of the app than any other controller's.`,
    });
    const flowSteps = topEndpoints.flatMap((e) => e.flow.slice(1));
    const pick = (kinds) => mostCommon(flowSteps.filter((s) => kinds.includes(s.kind) && byId.has(s.classId)));
    const service = pick(['SERVICE', 'COMPONENT']);
    const repo = pick(['REPOSITORY']);
    const entity = pick(['ENTITY']);
    if (service) steps.push({ node: byId.get(service.classId), why: `Holds the logic behind ${top.name}.` });
    if (repo) steps.push({ node: byId.get(repo.classId), why: 'How that data is read and saved.' });
    if (entity) steps.push({ node: byId.get(entity.classId), why: `The table it works with${entity.note ? ` (${entity.note})` : ''}.` });
  }
  const seen = new Set();
  return steps.filter((s) => s.node && !seen.has(s.node.id) && seen.add(s.node.id));
}

function keyApis(endpoints) {
  return [...endpoints]
    .map((e) => ({ e, reach: new Set(e.flow.map((s) => s.classId)).size }))
    .sort((a, b) => b.reach - a.reach || a.e.path.localeCompare(b.e.path))
    .slice(0, 6);
}

function nodeIdOf(data, app) {
  return data.graph.nodes.find((n) => n.path === app.file && n.name === app.className)?.id;
}

/** Routes the Endpoints list can't show: generated from an OpenAPI file, or declared with RouterFunction. */
export function RouteNotes({ o }) {
  if (!o) return null;
  const gen = o.generatedApis || [];
  if (!gen.length && !o.functionalRoutes) return null;
  return (
    <div className="ov-notes">
      {gen.length > 0 && (
        <p className="notice notice--info">
          {gen.length} controller{gen.length === 1 ? '' : 's'} take{gen.length === 1 ? 's' : ''} {gen.length === 1 ? 'its' : 'their'} routes
          from an interface that isn't in the repo, usually generated from an OpenAPI file at build time
          ({gen.slice(0, 2).join('; ')}{gen.length > 2 ? '; …' : ''}). Those routes aren't listed.
        </p>
      )}
      {o.functionalRoutes > 0 && (
        <p className="notice notice--info">
          About {o.functionalRoutes} routes are declared in code with RouterFunction (functional endpoints).
          The Endpoints list covers annotated controllers only, so these aren't listed.
        </p>
      )}
    </div>
  );
}

function Facts({ items }) {
  const shown = items.filter(([, v]) => v != null && v !== '' && !(Array.isArray(v) && !v.length));
  if (!shown.length) return null;
  return (
    <dl className="ov-facts">
      {shown.map(([k, v]) => (
        <div key={k}>
          <dt>{k}</dt>
          <dd>{Array.isArray(v) ? v.join(', ') : v}</dd>
        </div>
      ))}
    </dl>
  );
}

function SourceLink({ repo, file, line, children }) {
  const href = sourceUrl(repo, file, line);
  if (!href) return null;
  return (
    <a href={href} target="_blank" rel="noreferrer" className="ov-src">
      {children || `${file.split('/').pop()}:${line}`}
    </a>
  );
}

export default function OverviewView({ data, onSelectClass, onTrace, onOpen }) {
  const o = data.overview;
  const repo = data.repo;
  const plain = data.graph.mode === 'PLAIN_JAVA';
  const path = useMemo(() => readingPath(data, o), [data, o]);
  const modules = useMemo(() => modulesOf(data.graph.nodes, plain), [data, plain]);
  const apis = useMemo(() => keyApis(data.endpoints), [data]);
  const access = useMemo(() => {
    const c = {};
    for (const e of data.endpoints) if (e.access) c[e.access.level] = (c[e.access.level] || 0) + 1;
    return c;
  }, [data]);
  const findings = [...data.smells, ...(data.security?.findings || [])]
    .sort((a, b) => ['HIGH', 'MEDIUM', 'LOW'].indexOf(a.severity) - ['HIGH', 'MEDIUM', 'LOW'].indexOf(b.severity))
    .slice(0, 3);

  if (!o) {
    return (
      <div className="overview">
        <p className="notice">This result was made before the overview existed. Scan the repo again to see it.</p>
      </div>
    );
  }

  const open = access.OPEN || 0;
  const pub = access.PUBLIC || 0;
  const unmatched = access.UNMATCHED || 0;
  const guarded = (access.AUTHENTICATED || 0) + (access.ROLE || 0) + (access.CUSTOM || 0) + (access.DENIED || 0);

  return (
    <div className="overview">
      <header className="ov-head">
        <h2 className="ov-title">{o.name || repo.name}</h2>
        {o.description && <p className="ov-desc">{o.description}</p>}
        <Facts
          items={[
            ['Spring Boot', o.springBootVersion],
            ['Java', o.javaVersion],
            ['Build', repo.buildTool === 'maven' ? 'Maven' : repo.buildTool === 'gradle' ? 'Gradle' : null],
            ['Runs on port', o.port ? `${o.port}${o.contextPath ? `, under ${o.contextPath}` : ''}` : null],
            ['Profiles', o.profiles.length ? o.profiles : null],
            ['Size', `${data.stats.mainFiles} files, ${data.stats.totalLines.toLocaleString()} lines`],
          ]}
        />
        {o.stack.length > 0 && (
          <ul className="ov-stack" aria-label="Libraries in the build">
            {o.stack.map((s) => <li key={s}>{s}</li>)}
          </ul>
        )}
      </header>

      <div className="ov-grid">
        <div className="ov-main">
          {path.length > 0 && (
            <section>
              <h3 className="sec-h">Where to start reading</h3>
              <p className="sec-sub muted">
                {plain ? 'Start with the main class, then follow what it calls on the map.' : 'Read these in order to see how a request moves through the app.'}
              </p>
              <ol className="ov-path">
                {path.map(({ node, why }) => (
                  <li key={node.id}>
                    <div className="ov-path__name">
                      <button className="linkish mono" onClick={() => onSelectClass(node.id)} title="Show on the map">
                        {node.name}
                      </button>
                      <span className="muted">{plain && node.kind === 'APPLICATION' ? 'Entry point' : KIND_LABEL[node.kind]}</span>
                    </div>
                    <p>{why}</p>
                    <SourceLink repo={repo} file={node.path} line={node.line} />
                  </li>
                ))}
              </ol>
            </section>
          )}

          <RouteNotes o={o} />

          {apis.length > 0 && (
            <section>
              <h3 className="sec-h">Key endpoints</h3>
              <p className="sec-sub muted">The ones that touch the most classes, so tracing them shows the most of the app.</p>
              <ul className="ov-apis">
                {apis.map(({ e, reach }) => (
                  <li key={`${e.httpMethod} ${e.path}`}>
                    <MethodTag method={e.httpMethod} />
                    <span className="mono ov-apis__path">{e.path}</span>
                    <AccessTag access={e.access} />
                    <span className="muted ov-apis__reach">{reach} classes</span>
                    <button className="btn-quiet" onClick={() => onTrace(e)}>Trace</button>
                  </li>
                ))}
              </ul>
              {data.endpoints.length > apis.length && (
                <button className="linkish" onClick={() => onOpen('endpoints')}>All {data.endpoints.length} endpoints</button>
              )}
            </section>
          )}

          {modules.list.length > 1 && (
            <section>
              <h3 className="sec-h">Main packages</h3>
              <p className="sec-sub muted">
                {modules.base ? <>Under <span className="mono">{modules.base}</span></> : 'Top-level packages'}
                {modules.style === 'feature' && '. Packages are named after what they do (grouped by feature), not after layers.'}
                {modules.style === 'layer' && '. The code is grouped by layer, so a feature is spread across several packages.'}
              </p>
              <table className="ov-modules">
                <thead>
                  <tr>
                    <th scope="col">Package</th>
                    <th scope="col">Classes</th>
                    {!plain && MODULE_KINDS.map((k) => <th key={k} scope="col">{KIND_PLURAL[k]}</th>)}
                  </tr>
                </thead>
                <tbody>
                  {modules.list.slice(0, 12).map((m) => (
                    <tr key={m.name}>
                      <td className="mono">{m.name}</td>
                      <td>{m.total}</td>
                      {!plain && MODULE_KINDS.map((k) => <td key={k} className={m.kinds[k] ? '' : 'muted'}>{m.kinds[k] || '–'}</td>)}
                    </tr>
                  ))}
                </tbody>
              </table>
            </section>
          )}
        </div>

        <aside className="ov-side">
          {o.apps?.length > 0 ? (
            <section>
              <h3 className="sec-h">{o.apps.length} apps in this repo</h3>
              <p className="sec-sub muted">Each one starts on its own. Security rules are matched to the app they belong to.</p>
              <ul className="ov-list ov-apps">
                {o.apps.slice(0, 12).map((a) => (
                  <li key={a.file}>
                    <button className="linkish mono" onClick={() => onSelectClass(nodeIdOf(data, a))}>{a.className}</button>
                    <span className="muted">
                      {' '}{a.module}{a.name && a.name !== a.module.split('/').pop() ? `, ${a.name}` : ''}{a.port ? `, port ${a.port}` : ''}
                    </span>
                  </li>
                ))}
              </ul>
              {o.apps.length > 12 && <p className="muted">and {o.apps.length - 12} more</p>}
            </section>
          ) : (
          <section>
            <h3 className="sec-h">How it starts</h3>
            {o.entry ? (
              <p>
                <span className="mono">{o.entry.className}</span>
                {o.entry.springBootApplication ? ' (@SpringBootApplication)' : ' has the main method'}.{' '}
                <SourceLink repo={repo} file={o.entry.file} line={o.entry.line} />
              </p>
            ) : (
              <p className="muted">No main method found.</p>
            )}
            {o.activeProfile && <p>Profile switched on by default: <b>{o.activeProfile}</b>.</p>}
            {o.startupHooks.length > 0 && (
              <ul className="ov-list">
                {o.startupHooks.slice(0, 8).map((h, i) => (
                  <li key={i}>
                    <span className="mono">{h.className}.{h.method}</span>
                    <span className="muted"> {h.kind}</span>
                  </li>
                ))}
              </ul>
            )}
          </section>
          )}

          {!plain && (
            <section>
              <h3 className="sec-h">Who can call it</h3>
              <ul className="ov-list">
                {o.auth.styles.map((s) => <li key={s}>{s}</li>)}
              </ul>
              {o.auth.roles.length > 0 && (
                <p className="ov-roles">
                  <span className="muted">Roles and permissions checked</span>
                  {o.auth.roles.slice(0, 8).map((r) => <code key={r}>{r}</code>)}
                  {o.auth.roles.length > 8 && <span className="muted">and {o.auth.roles.length - 8} more</span>}
                </p>
              )}
              {data.endpoints.length > 0 && (
                <p className="ov-access">
                  {open + pub > 0 && <span><b className="warn">{open + pub}</b> open to anyone</span>}
                  {guarded > 0 && <span><b>{guarded}</b> need a login or role</span>}
                  {unmatched > 0 && <span><b>{unmatched}</b> not matched by any rule</span>}
                </p>
              )}
              <button className="linkish" onClick={() => onOpen('security')}>Security details</button>
            </section>
          )}

          {(o.dataStores.length > 0 || o.schemaManagement.length > 0 || data.stats.entities > 0) && (
            <section>
              <h3 className="sec-h">Data</h3>
              {o.dataStores.length > 0 && (
                <ul className="ov-list">
                  {o.dataStores.map((d, i) => (
                    <li key={i}>
                      <b>{d.kind}</b> <span className="mono ov-break">{d.target}</span>
                      <span className="muted"> {d.profile ? `(${d.profile} profile)` : ''}</span>
                    </li>
                  ))}
                </ul>
              )}
              {o.schemaManagement.length > 0 && (
                <>
                  <p className="ov-label muted">Tables are managed by</p>
                  <ul className="ov-list">
                    {o.schemaManagement.map((s) => <li key={s}>{s}</li>)}
                  </ul>
                </>
              )}
              {data.stats.entities > 0 && (
                <button className="linkish" onClick={() => onOpen('entities')}>
                  {data.stats.entities} entit{data.stats.entities === 1 ? 'y' : 'ies'} in the database model
                </button>
              )}
            </section>
          )}

          {data.health && (
            <section>
              <h3 className="sec-h">Health</h3>
              <p className="ov-grade">
                <b style={{ color: GRADE_TONE[data.health.grade] }}>{data.health.grade}</b>
                <span>{data.health.score} out of 100</span>
              </p>
              {findings.length > 0 && (
                <ul className="ov-list">
                  {findings.map((f, i) => (
                    <li key={i}>
                      <span className={`sev sev--${f.severity.toLowerCase()}`}>{f.severity[0] + f.severity.slice(1).toLowerCase()}</span>{' '}
                      {f.title}
                    </li>
                  ))}
                </ul>
              )}
              <button className="linkish" onClick={() => onOpen('health')}>All findings</button>
            </section>
          )}
        </aside>
      </div>
    </div>
  );
}
