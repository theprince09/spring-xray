import { useCallback, useEffect, useReducer, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { ReactFlowProvider } from '@xyflow/react';
import { analyzeStream, ping, getFeatures, loadSample } from './api.js';
import { scanReducer } from './scan.js';
import ThemeToggle from './components/ThemeToggle.jsx';
import ScanView from './components/ScanView.jsx';
import Landing from './components/Landing.jsx';
import RepoForm from './components/RepoForm.jsx';
import StrataGraph from './components/StrataGraph.jsx';
import DetailPanel from './components/DetailPanel.jsx';
import EndpointsView from './components/EndpointsView.jsx';
import EntitiesView from './components/EntitiesView.jsx';
import OverviewView from './components/OverviewView.jsx';
import HealthView from './components/HealthView.jsx';
import SecurityView from './components/SecurityView.jsx';
import ExportMenu from './components/ExportMenu.jsx';
import PrintReport from './components/PrintReport.jsx';
import { download, fileBase, GRADE_TONE, toMarkdown, toMermaid, traceToMermaid } from './report.js';
import CommandPalette from './components/CommandPalette.jsx';
import ShortcutSheet from './components/ShortcutSheet.jsx';
import { endpointKey, focusView, impactView, traceView } from './views.js';
import { BIG_MAP } from './grouping.js';
import FlowSteps from './components/FlowSteps.jsx';
import MethodTag from './components/MethodTag.jsx';

const WAKE_LIMIT_MS = 100_000;

function sleep(ms, signal) {
  return new Promise((resolve, reject) => {
    const t = setTimeout(resolve, ms);
    signal?.addEventListener('abort', () => {
      clearTimeout(t);
      reject(new DOMException('Aborted', 'AbortError'));
    }, { once: true });
  });
}

function readRepoParam() {
  return new URLSearchParams(window.location.search).get('repo');
}

function writeRepoParam(repo) {
  const url = new URL(window.location.href);
  if (repo) url.searchParams.set('repo', repo);
  else url.searchParams.delete('repo');
  window.history.replaceState(null, '', url);
}

const wait = (ms) => new Promise((r) => setTimeout(r, ms));

/** Side panel for a traced request: the call list next to the animated path. */
function TracePanel({ data, view, onSelect, onClose }) {
  const [copied, setCopied] = useState(false);
  const endpoint = data.endpoints.find((e) => endpointKey(e) === view.key);
  if (!endpoint) return null;
  function copyDiagram() {
    navigator.clipboard?.writeText(traceToMermaid(endpoint)).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 1800);
    });
  }
  return (
    <aside className="panel" aria-label={`Request path of ${view.title}`}>
      <header className="panel__head">
        <div>
          <p className="panel__kind">Request path</p>
          <h2 className="mono panel__name panel__name--route">
            <MethodTag method={endpoint.httpMethod} /> {endpoint.path}
          </h2>
        </div>
        <button className="icon-btn" onClick={onClose} aria-label="Close request path">×</button>
      </header>
      <p className="panel__explain">
        Read from the code: every call the handler makes on a service or repository, in order, down to the tables.
      </p>
      <FlowSteps steps={endpoint.flow} repo={data.repo} onSelectClass={onSelect} />
      {endpoint.flow?.length > 1 && (
        <p className="panel__actions">
          <button className="btn-quiet" onClick={copyDiagram}>{copied ? 'Copied' : 'Copy as sequence diagram'}</button>
          <span className="muted">Mermaid text, for docs and pull requests</span>
        </p>
      )}
    </aside>
  );
}

export default function App() {
  const [status, setStatus] = useState('idle'); // idle | scanning | ready
  const [data, setData] = useState(null);
  const [error, setError] = useState('');
  const [scan, dispatch] = useReducer(scanReducer, null);
  const [tab, setTab] = useState('overview');
  const [selected, setSelected] = useState(null);
  const [showOther, setShowOther] = useState(false);
  const [showInheritance, setShowInheritance] = useState(false);
  const [features, setFeatures] = useState({ aiExplain: false });
  const [copied, setCopied] = useState(false);
  const [view, setView] = useState(null); // trace | impact | focus
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [packageFocus, setPackageFocus] = useState(null);
  const [helpOpen, setHelpOpen] = useState(false);
  const tabsRef = useRef([]);
  const [printImage, setPrintImage] = useState(null);
  // The print report holds every endpoint and finding (thousands of elements on a big repo),
  // so it is only built while printing.
  const [printing, setPrinting] = useState(false);
  useEffect(() => {
    const before = () => flushSync(() => setPrinting(true));
    const after = () => setPrinting(false);
    window.addEventListener('beforeprint', before);
    window.addEventListener('afterprint', after);
    return () => {
      window.removeEventListener('beforeprint', before);
      window.removeEventListener('afterprint', after);
    };
  }, []);
  const exportRef = useRef(null);
  const selectedRef = useRef(null);
  selectedRef.current = selected;
  const abortRef = useRef(null);
  const lastRepoRef = useRef('');

  useEffect(() => {
    getFeatures().then(setFeatures);
  }, []);

  /** Open the map for a finished scan. */
  const openResult = useCallback((result) => {
    setData(result);
    setView(null);
    setSelected(null);
    setTab('overview');
    setShowOther(result.graph.mode === 'PLAIN_JAVA');
    setStatus('ready');
    writeRepoParam(result.repo.sample ? null : `${result.repo.owner}/${result.repo.name}`);
    document.title = `${result.repo.sample ? 'Sample app' : `${result.repo.owner}/${result.repo.name}`} in Spring X-Ray`;
  }, []);

  const run = useCallback(async (repo) => {
    abortRef.current?.abort();
    const ctrl = new AbortController();
    abortRef.current = ctrl;
    setError('');
    setStatus('scanning');
    dispatch({ type: 'start', payload: { repo } });
    lastRepoRef.current = repo;
    const attempt = () => analyzeStream(repo, {
      signal: ctrl.signal,
      onEvent: (type, payload) => (type === 'result' ? openResult(payload) : dispatch({ type, payload })),
    });
    try {
      try {
        await attempt();
      } catch (e) {
        if (e.code !== 'NETWORK') throw e;
        // Free hosting puts the server to sleep when nobody uses it; waking takes up to a minute.
        // Wait for it, then scan as if nothing happened.
        const since = Date.now();
        dispatch({ type: 'waking', payload: { since } });
        let awake = false;
        while (!awake && Date.now() - since < WAKE_LIMIT_MS) {
          awake = await ping(ctrl.signal);
          if (!awake) await sleep(4000, ctrl.signal);
        }
        if (!awake) {
          e.code = 'SERVER_UNREACHABLE';
          throw e;
        }
        dispatch({ type: 'start', payload: { repo } });
        try {
          await attempt();
        } catch (again) {
          if (again.code === 'NETWORK') again.code = 'SERVER_UNREACHABLE';
          throw again;
        }
      }
    } catch (e) {
      if (e.name === 'AbortError') return;
      dispatch({ type: 'error', payload: e });
    }
  }, [openResult]);

  const cancelScan = useCallback(() => {
    abortRef.current?.abort();
    setStatus(data ? 'ready' : 'idle');
  }, [data]);

  const openSample = useCallback(async () => {
    try {
      openResult(await loadSample());
      setError('');
    } catch (e) {
      setError(e.message);
    }
  }, [openResult]);

  useEffect(() => {
    const repo = readRepoParam();
    if (repo) run(repo);
    else if (new URLSearchParams(window.location.search).has('sample')) openSample();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const onKey = (e) => {
      const typing = /^(INPUT|TEXTAREA|SELECT)$/.test(document.activeElement?.tagName) || document.activeElement?.isContentEditable;
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setPaletteOpen((o) => !o);
      } else if (e.key === '/' && !typing && !e.metaKey && !e.ctrlKey && !e.altKey) {
        e.preventDefault();
        setPaletteOpen(true);
      } else if (e.key === '?' && !typing && !document.querySelector('.palette')) {
        e.preventDefault();
        setHelpOpen((o) => !o);
      } else if (/^[1-6]$/.test(e.key) && !typing && !e.metaKey && !e.ctrlKey && !e.altKey
          && !document.querySelector('.palette, .sheet')) {
        const t = tabsRef.current[Number(e.key) - 1];
        if (t) {
          e.preventDefault();
          t.click();
          t.focus();
        }
      } else if (e.key === 'Escape' && !document.querySelector('.palette, .sheet')) {
        // Step back one level at a time: first the selection, then the focused view.
        if (selectedRef.current) setSelected(null);
        else setView(null);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  if (status === 'scanning' && scan) {
    return (
      <ScanView
        scan={scan}
        onCancel={cancelScan}
        onRetry={() => run(scan.repo)}
        onEdit={() => { abortRef.current?.abort(); setStatus('idle'); }}
        onExample={() => { abortRef.current?.abort(); openSample(); }}
      />
    );
  }
  if (status === 'idle' || !data) {
    return <Landing onAnalyze={run} onSample={openSample} error={error} lastRepo={lastRepoRef.current} />;
  }

  const { repo, stats, graph } = data;
  const hiddenOther = graph.kindCounts.OTHER ?? 0;
  const smells = data.smells ?? [];
  const counts = data.smellCounts ?? {};
  const plain = graph.mode === 'PLAIN_JAVA';
  const packages = new Set(graph.nodes.map((n) => n.packageName)).size;
  const health = data.health;
  const secFindings = data.security?.findings ?? [];

  /** Renders the full graph to PNG; switches to the Architecture tab first if needed. */
  async function captureGraph() {
    if (tab !== 'architecture') {
      setTab('architecture');
      await wait(500);
    }
    for (let i = 0; i < 30 && !exportRef.current; i++) await wait(100);
    if (!exportRef.current) throw new Error('The graph is not ready yet. Try again in a moment.');
    return exportRef.current();
  }

  async function exportAs(kind) {
    const base = fileBase(data);
    const opts = { showOther, showInheritance };
    if (kind === 'markdown') download(`${base}-xray.md`, toMarkdown(data, opts), 'text/markdown');
    else if (kind === 'mermaid') download(`${base}-architecture.mmd`, toMermaid(data, opts), 'text/plain');
    else if (kind === 'copyMermaid') {
      if (!navigator.clipboard) throw new Error('This browser blocks the clipboard here. Use the .mmd download instead.');
      await navigator.clipboard.writeText(toMermaid(data, opts));
    } else if (kind === 'png') {
      const url = await captureGraph();
      const a = document.createElement('a');
      a.href = url;
      a.download = `${base}-architecture.png`;
      a.click();
    } else if (kind === 'print') {
      let img = null;
      try {
        img = await captureGraph();
      } catch {
        img = null; // print without the picture rather than not at all
      }
      setPrintImage(img);
      setPrinting(true);
      await wait(250);
      window.print();
    }
  }

  function openTrace(endpoint) {
    setTab('architecture');
    setSelected(null);
    setView(traceView(endpoint));
  }

  function copyLink() {
    navigator.clipboard?.writeText(window.location.href).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 1800);
    });
  }

  return (
    <div className="app">
      <a className="skip-link" href="#view">Skip to the results</a>
      {helpOpen && <ShortcutSheet onClose={() => setHelpOpen(false)} />}
      <header className="topbar">
        <button className="brand" onClick={() => { setStatus('idle'); setData(null); writeRepoParam(null); }}>
          spring-xray
        </button>
        <RepoForm key={`${repo.owner}/${repo.name}`} initial={repo.sample ? '' : `github.com/${repo.owner}/${repo.name}`} onSubmit={run} />
        <div className="topbar__right">
          <button className="search-btn" onClick={() => setPaletteOpen(true)} aria-keyshortcuts="Meta+K Control+K">
            Find a class, package or endpoint <kbd>⌘K</kbd>
          </button>
          <button className="icon-btn" onClick={() => setHelpOpen(true)} aria-label="Keyboard shortcuts" title="Keyboard shortcuts (?)" aria-keyshortcuts="?">?</button>
          <ThemeToggle />
        </div>
      </header>
      {paletteOpen && (
        <CommandPalette
          data={data}
          onClose={() => setPaletteOpen(false)}
          onPickClass={(id) => { setTab('architecture'); setSelected(id); setView(focusView(graph, id)); }}
          onPickEndpoint={(e) => openTrace(e)}
          onPickPackage={(pkg) => {
            setTab('architecture');
            setView(null);
            setSelected(null);
            // Helpers live in their own toggle; a package made of them needs it on to be seen.
            if (graph.nodes.some((n) => n.packageName === pkg && n.kind === 'OTHER')) setShowOther(true);
            setPackageFocus({ pkg, key: Date.now() });
          }}
        />
      )}

      <section className="summary">
        <div className="summary__row">
          <h1 className="summary__repo">
            {repo.sample ? (
              <span className="mono">{repo.name} <span className="muted">(sample app)</span></span>
            ) : (
              <a href={`https://github.com/${repo.owner}/${repo.name}`} target="_blank" rel="noreferrer">
                {repo.owner}/<strong>{repo.name}</strong>
              </a>
            )}
            <span className="summary__branch" title={repo.commitSha ?? undefined}>
              {repo.branch}
              {repo.commitSha ? ` @ ${repo.commitSha.slice(0, 7)}` : ''}
            </span>
          </h1>
          <div className="summary__actions">
            {health && (
              <button
                className="health-btn"
                style={{ '--tone': GRADE_TONE[health.grade] }}
                onClick={() => setTab('health')}
                aria-label={`Health grade ${health.grade}, ${health.score} out of 100. Open the breakdown.`}
              >
                Health <b>{health.grade}</b> <span className="muted">{health.score}/100</span>
              </button>
            )}
            {!repo.sample && (
              <button className="btn-quiet" onClick={copyLink}>
                {copied ? 'Link copied' : 'Copy link'}
              </button>
            )}
            <ExportMenu onExport={exportAs} />
          </div>
        </div>
        <p className="summary__stats">
          <b>{stats.mainFiles}</b> source files, <b>{stats.totalLines.toLocaleString()}</b> lines,{' '}
          {plain ? (
            <>
              <b>{graph.nodes.length}</b> classes in <b>{packages}</b> package{packages === 1 ? '' : 's'}.{' '}
            </>
          ) : (
            <>
              <b>{graph.kindCounts.CONTROLLER ?? 0}</b> controllers, <b>{graph.kindCounts.SERVICE ?? 0}</b> services,{' '}
              <b>{graph.kindCounts.REPOSITORY ?? 0}</b> repositories, <b>{stats.entities}</b> entities.{' '}
            </>
          )}
          {data.cached ? 'Opened from cache.' : `Read in ${(data.tookMs / 1000).toFixed(1)} s.`}
        </p>
        {plain && (
          <p className="notice notice--info">
            No Spring here, so this is a plain Java view: layers are guessed from package and class names (dashed
            boxes), and lines show which classes use which.
          </p>
        )}
        {!repo.springBoot && !plain && (
          <p className="notice">No Spring Boot build file found; the layers come from the Spring annotations in the code.</p>
        )}
        {graph.unparsedFiles.length > 0 && (
          <p className="notice">
            {graph.unparsedFiles.length} file{graph.unparsedFiles.length > 1 ? 's' : ''} couldn't be parsed and{' '}
            {graph.unparsedFiles.length > 1 ? 'are' : 'is'} left out.
          </p>
        )}
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
      </section>

      <nav className="tabs" aria-label="Views">
        <div className="tabs__list" role="tablist" aria-label="Views">
        {[
          ['overview', 'Overview', null],
          ['architecture', 'Architecture', graph.nodes.length - (showOther ? 0 : hiddenOther)],
          ['endpoints', 'Endpoints', data.endpoints.length],
          ['entities', 'Database', stats.entities],
          ['health', 'Health', smells.length],
          ['security', 'Security', secFindings.length],
        ]
          // A plain Java app has no HTTP routes or JPA tables; empty tabs there would read as a bug.
          .filter(([id, , n]) => !plain || n == null || id === 'architecture' || id === 'health' || n > 0)
          .map(([id, label, n], i) => (
          <button
            key={id}
            ref={(el) => { tabsRef.current[i] = el; }}
            role="tab"
            id={`tab-${id}`}
            aria-selected={tab === id}
            aria-controls="view"
            tabIndex={tab === id ? 0 : -1}
            className="tab"
            onClick={() => setTab(id)}
            onKeyDown={(e) => {
              // Arrow keys move between tabs, as in any tab list.
              const all = tabsRef.current.filter(Boolean);
              const at = all.indexOf(e.currentTarget);
              const next = e.key === 'ArrowRight' ? all[(at + 1) % all.length]
                : e.key === 'ArrowLeft' ? all[(at - 1 + all.length) % all.length]
                : e.key === 'Home' ? all[0] : e.key === 'End' ? all[all.length - 1] : null;
              if (next) {
                e.preventDefault();
                next.focus();
                next.click();
              }
            }}
          >
            {label} {n != null && <span className="tab__count" aria-label={`${n}`}>{n}</span>}
          </button>
        ))}
        </div>
        {tab === 'architecture' && (
          <div className="toggles">
            <label>
              <input type="checkbox" checked={showInheritance} onChange={(e) => setShowInheritance(e.target.checked)} />
              Inheritance
            </label>
            {hiddenOther > 0 && (
              <label>
                <input type="checkbox" checked={showOther} onChange={(e) => setShowOther(e.target.checked)} />
                {plain ? 'Helpers' : 'DTOs and helpers'} ({hiddenOther})
              </label>
            )}
          </div>
        )}
      </nav>

      <p className="sr-only" aria-live="polite">
        {selected ? `${graph.nodes.find((n) => n.id === selected)?.name ?? ''} selected. Details are in the side panel.` : ''}
        {view?.mode === 'trace' ? `Showing the request path of ${view.title}.` : ''}
      </p>
      <main id="view" role="tabpanel" aria-labelledby={`tab-${tab}`} tabIndex={-1} className={`stage ${(selected || view?.mode === 'trace') && tab === 'architecture' ? 'stage--with-panel' : ''}`}>
        {tab === 'architecture' && (
          <>
            <div className="canvas">
              <ReactFlowProvider>
                <StrataGraph
                  graph={graph}
                  selectedId={selected}
                  onSelect={setSelected}
                  showOther={showOther}
                  showInheritance={showInheritance}
                  smells={smells}
                  view={view}
                  exportRef={exportRef}
                  packageFocus={packageFocus}
                />
              </ReactFlowProvider>
              {view && (
                <div className={`view-banner view-banner--${view.mode}`} role="status">
                  <span>
                    {view.mode === 'trace' && <>Request path of <b className="mono">{view.title}</b></>}
                    {view.mode === 'focus' && <>Only <b className="mono">{graph.nodes.find((n) => n.id === view.subject)?.name}</b> and its direct connections</>}
                    {view.mode === 'impact' && (
                      <>
                        Changing <b className="mono">{graph.nodes.find((n) => n.id === view.subject)?.name}</b> can affect{' '}
                        <b>{view.ids.size - 1}</b> other class{view.ids.size - 1 === 1 ? '' : 'es'} and{' '}
                        <b>{view.endpoints.length}</b> endpoint{view.endpoints.length === 1 ? '' : 's'}
                      </>
                    )}
                  </span>
                  <button className="btn-quiet" onClick={() => setView(null)}>Show everything</button>
                </div>
              )}
              <div className="legend" aria-label="Legend">
                {plain ? (
                  <span><i className="ln ln--uses" /> uses</span>
                ) : (
                  <>
                    <span><i className="ln ln--inject" /> injects</span>
                    <span><i className="ln ln--manage" /> manages</span>
                  </>
                )}
                {smells.length > 0 && <span><i className="mark mark--high" /> has findings</span>}
                {!view && graph.nodes.length > BIG_MAP && <span><i className="grp-swatch" /> package, click to open</span>}
                {showInheritance && <span><i className="ln ln--inherit" /> extends or implements</span>}
                <span className="legend__tip">Scroll to move, ⌘ + scroll to zoom</span>
              </div>
            </div>
            {selected ? (
              <DetailPanel
                data={data}
                nodeId={selected}
                view={view}
                onSelect={setSelected}
                onClose={() => setSelected(null)}
                onOpenHealth={() => setTab('health')}
                onFocus={(id) => setView(focusView(graph, id))}
                onImpact={(id) => setView(impactView(data, id))}
                onTrace={openTrace}
              />
            ) : (
              view?.mode === 'trace' && (
                <TracePanel data={data} view={view} onSelect={setSelected} onClose={() => setView(null)} />
              )
            )}
          </>
        )}
        {tab === 'overview' && (
          <OverviewView
            data={data}
            onSelectClass={(id) => { setTab('architecture'); setView(null); setSelected(id); }}
            onTrace={openTrace}
            onOpen={setTab}
          />
        )}
        {tab === 'endpoints' && (
          <EndpointsView data={data} onSelectClass={(id) => { setTab('architecture'); setSelected(id); }} onTrace={openTrace} />
        )}
        {tab === 'health' && (
          <HealthView
            data={data}
            aiEnabled={features.aiExplain}
            onSelectClass={(id) => { setTab('architecture'); setSelected(id); }}
            onOpenSecurity={() => setTab('security')}
          />
        )}
        {tab === 'security' && <SecurityView data={data} />}
        {tab === 'entities' && (
          <div className="canvas">
            <ReactFlowProvider>
              <EntitiesView data={data} />
            </ReactFlowProvider>
          </div>
        )}
      </main>
      {printing && <PrintReport data={data} graphImage={printImage} />}
    </div>
  );
}
