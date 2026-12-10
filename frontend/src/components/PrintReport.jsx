import { sourceUrl } from '../model.js';
import { accessText, GRADE_COLOR } from '../report.js';
import { Ticks } from './SecurityView.jsx';

const SEV = { HIGH: 'High', MEDIUM: 'Medium', LOW: 'Low' };

function where(data, file, line) {
  if (!file) return 'Whole app';
  const name = `${file.split('/').pop()}${line ? `:${line}` : ''}`;
  const url = sourceUrl(data.repo, file, line);
  return url ? <a href={url}>{name}</a> : name;
}

/**
 * The page the browser prints (or saves as PDF). Hidden on screen; @media print hides everything else.
 */
export default function PrintReport({ data, graphImage }) {
  const { repo, stats, graph, health, security } = data;
  const entities = (data.entities?.entities ?? []).filter((e) => e.kind === 'ENTITY' || e.kind === 'DOCUMENT');
  const findings = security?.findings ?? [];
  const smells = data.smells ?? [];
  const date = new Date(data.analyzedAt ?? Date.now()).toISOString().slice(0, 10);

  return (
    <article className="print-report" aria-hidden="true">
      <header className="pr-head">
        <div>
          <p className="pr-kicker">Spring X-Ray report</p>
          <h1>{repo.owner}/{repo.name}</h1>
          <p>
            Branch {repo.branch}
            {repo.commitSha ? `, commit ${repo.commitSha.slice(0, 7)}` : ''}, analyzed {date}
          </p>
        </div>
        {health && (
          <div className="pr-grade" style={{ '--grade': GRADE_COLOR[health.grade] }}>
            <b>{health.grade}</b>
            <span>{health.score}/100</span>
          </div>
        )}
      </header>

      <table className="pr-table pr-facts">
        <tbody>
          <tr><th>Source files</th><td>{stats.mainFiles} ({stats.totalLines.toLocaleString('en-US')} lines)</td></tr>
          {graph.mode !== 'PLAIN_JAVA' && (
            <>
              <tr><th>Controllers, services, repositories</th><td>{graph.kindCounts.CONTROLLER ?? 0}, {graph.kindCounts.SERVICE ?? 0}, {graph.kindCounts.REPOSITORY ?? 0}</td></tr>
              <tr><th>Entities and endpoints</th><td>{stats.entities} and {stats.endpoints}</td></tr>
            </>
          )}
          {security && (
            <tr><th>Spring Security</th><td>{security.springSecurity ? (security.customChain ? 'Yes, own filter chain' : 'Yes, Spring Boot defaults') : 'No'}</td></tr>
          )}
          {health && <tr><th>Points lost</th><td>Code {health.codePoints}, security and config {health.securityPoints}</td></tr>}
        </tbody>
      </table>

      {graphImage && (
        <section className="pr-section pr-graph">
          <h2>Architecture</h2>
          <img src={graphImage} alt="" />
        </section>
      )}

      {findings.length > 0 && (
        <section className="pr-section">
          <h2>Security and config findings</h2>
          {findings.map((f, i) => (
            <div key={i} className="pr-finding">
              <h3><span className={`sev sev--${f.severity.toLowerCase()}`}>{SEV[f.severity]}</span> {f.title}</h3>
              <p className="pr-where">{where(data, f.file, f.line)}{f.profile ? `, profile ${f.profile}` : ''}</p>
              {f.snippet && <pre className="pr-code">{f.snippet}</pre>}
              <p><Ticks text={f.detail} /></p>
              <p><b>Fix:</b> <Ticks text={f.fix} /></p>
            </div>
          ))}
        </section>
      )}

      {smells.length > 0 && (
        <section className="pr-section">
          <h2>Code findings</h2>
          {smells.map((s, i) => (
            <div key={i} className="pr-finding">
              <h3><span className={`sev sev--${s.severity.toLowerCase()}`}>{SEV[s.severity]}</span> {s.title}</h3>
              <p className="pr-where">{where(data, s.file, s.line)}</p>
              <p>{s.detail}</p>
              <p><b>Fix:</b> {s.fix}</p>
            </div>
          ))}
        </section>
      )}

      {data.endpoints.length > 0 && (
        <section className="pr-section">
          <h2>Endpoints</h2>
          <table className="pr-table">
            <thead><tr><th>Method</th><th>Path</th><th>Handler</th><th>Who can call it</th></tr></thead>
            <tbody>
              {data.endpoints.map((e, i) => (
                <tr key={i}>
                  <td>{e.httpMethod}</td>
                  <td className="mono">{e.path}</td>
                  <td className="mono">{e.controllerName}.{e.handler}()</td>
                  <td>{accessText(e.access)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}

      {entities.length > 0 && (
        <section className="pr-section">
          <h2>Database model</h2>
          <table className="pr-table">
            <thead><tr><th>Entity</th><th>Table</th><th>Fields</th></tr></thead>
            <tbody>
              {entities.map((e) => (
                <tr key={e.id}>
                  <td>{e.name}</td>
                  <td className="mono">{e.table ?? '(default)'}</td>
                  <td>{e.fields.map((f) => f.name).join(', ')}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}

      {health && health.deductions.length > 0 && (
        <section className="pr-section">
          <h2>How the score was worked out</h2>
          <p>
            Start at 100. Each finding costs points by severity (High 8, Medium 3, Low 1), and one rule costs at most 16
            points. A is 90 or more, B 80, C 70, D 60, and lower is F.
          </p>
          <table className="pr-table">
            <thead><tr><th>Rule</th><th>Area</th><th>Points</th></tr></thead>
            <tbody>
              {health.deductions.map((d) => (
                <tr key={d.category + d.rule}><td>{d.label}</td><td>{d.category}</td><td>−{d.points}</td></tr>
              ))}
            </tbody>
          </table>
        </section>
      )}
      <p className="pr-foot">Every finding comes from a fixed rule over the parsed code. Secret values are masked.</p>
    </article>
  );
}
