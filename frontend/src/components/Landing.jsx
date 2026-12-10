import { useEffect, useState } from 'react';
import { ReactFlowProvider } from '@xyflow/react';
import { getRecent, loadSample } from '../api.js';
import { GRADE_TONE } from '../report.js';
import HeroDemo from './HeroDemo.jsx';
import RepoForm from './RepoForm.jsx';
import StrataGraph from './StrataGraph.jsx';
import ThemeToggle from './ThemeToggle.jsx';

/** Well-known public Spring Boot repos: one click shows what the tool does, no link hunting. */
const EXAMPLES = [
  ['spring-projects/spring-petclinic', 'spring-petclinic'],
  ['spring-petclinic/spring-petclinic-rest', 'spring-petclinic-rest'],
  ['gothinkster/spring-boot-realworld-example-app', 'realworld'],
];

function timeAgo(iso) {
  const mins = Math.round((Date.now() - new Date(iso).getTime()) / 60000);
  if (mins < 1) return 'just now';
  if (mins < 60) return `${mins} min ago`;
  const hours = Math.round(mins / 60);
  if (hours < 24) return `${hours} h ago`;
  return `${Math.round(hours / 24)} d ago`;
}

/** The actual map of the sample app, drawn by the same component the workspace uses. */
function SampleMap({ sample, onSample }) {
  if (!sample) return null;
  const k = sample.graph.kindCounts;
  return (
    <figure className="preview-map" style={{ margin: 0 }}>
      <div className="preview-map__canvas">
        <ReactFlowProvider>
          <StrataGraph graph={sample.graph} selectedId={null} onSelect={() => {}} showOther={false} showInheritance={false} smells={sample.smells} preview />
        </ReactFlowProvider>
      </div>
      <figcaption className="preview-map__bar">
        <span>
          A sample shop app: {k.CONTROLLER} controllers, {k.SERVICE} services, {k.REPOSITORY} repositories and {sample.stats.entities} entities,
          with who injects whom. Dots mark classes with findings.
        </span>
        <button className="btn-quiet" onClick={onSample}>Open the sample</button>
      </figcaption>
    </figure>
  );
}

function Recent({ onAnalyze }) {
  const [items, setItems] = useState([]);
  useEffect(() => {
    getRecent().then(setItems);
  }, []);
  if (!items.length) return null;
  return (
    <section className="recent" aria-label="Recently scanned repos">
      <h2>Recently scanned</h2>
      <table>
        <tbody>
          {items.slice(0, 8).map((r) => (
            <tr key={`${r.owner}/${r.name}`}>
              <td>
                <button className="linkish mono" onClick={() => onAnalyze(`${r.owner}/${r.name}`)}>
                  {r.owner}/{r.name}
                </button>
              </td>
              <td>{r.grade ? <span className="grade-text" style={{ '--tone': GRADE_TONE[r.grade] }}>{r.grade}</span> : ''}</td>
              <td>{r.endpoints} endpoints, {r.entities} entities</td>
              <td className="recent__when">{timeAgo(r.analyzedAt)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}

export default function Landing({ onAnalyze, onSample, error, lastRepo = '' }) {
  const [sample, setSample] = useState(null);
  useEffect(() => {
    loadSample().then(setSample).catch(() => setSample(null));
  }, []);
  return (
    <main className="landing">
      <header className="landing__top">
        <span className="wordmark">spring-xray</span>
        <ThemeToggle />
      </header>

      <section className="landing__hero">
        <div className="landing__intro">
        <h1>Understand a Spring Boot codebase from one map.</h1>
        <p className="lede">
          Paste a public GitHub repo. Spring X-Ray parses the Java source and lays out controllers, services,
          repositories and entities by layer, traces each endpoint down to its tables, and checks security and config.
          Nothing is compiled or run.
        </p>
        <RepoForm onSubmit={onAnalyze} large autoFocus initial={lastRepo ? `github.com/${lastRepo.replace(/^(https?:\/\/)?(www\.)?github\.com\//, '')}` : ''} />
        {error && <p className="error" role="alert">{error}</p>}
        <p className="examples">
          Try{' '}
          {EXAMPLES.map(([repo, label], i) => (
            <span key={repo}>
              <button className="linkish" onClick={() => onAnalyze(repo)}>{label}</button>
              {i < EXAMPLES.length - 1 ? ', ' : ''}
            </span>
          ))}{' '}
          or the <button className="linkish" onClick={onSample}>sample app</button>.
        </p>
        </div>
        <div className="landing__demo">{sample && <HeroDemo sample={sample} onSample={onSample} />}</div>
      </section>

      <SampleMap sample={sample} onSample={onSample} />

      <dl className="features">
        <div>
          <dt>Architecture</dt>
          <dd>Every bean in its layer with its dependencies. Select a class to see what it uses and what uses it.</dd>
        </div>
        <div>
          <dt>Request paths</dt>
          <dd>For any endpoint, the methods it calls in order, through services and repositories to the tables.</dd>
        </div>
        <div>
          <dt>Security and config</dt>
          <dd>Who can call each endpoint, risky settings, and committed secrets (shown masked), each with a fix.</dd>
        </div>
      </dl>

      <Recent onAnalyze={onAnalyze} />

      <p className="fineprint">
        Public repos only. Results are cached by commit, so a shared link opens instantly. Every finding comes from a
        fixed rule over the parsed code; the optional AI explanations never decide what is flagged.
      </p>
    </main>
  );
}
