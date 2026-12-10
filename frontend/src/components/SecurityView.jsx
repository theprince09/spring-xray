import { useMemo, useState } from 'react';
import MethodTag from './MethodTag.jsx';
import { sourceUrl } from '../model.js';
import { ACCESS_HELP, ACCESS_LABEL, accessText } from '../report.js';
import { SEVERITY_LABEL } from './HealthView.jsx';

/** Who may call an endpoint, as a small tag. Warm colours mean "anyone". */
export function AccessTag({ access }) {
  if (!access) return null;
  return (
    <span className={`access access--${access.level.toLowerCase()}`} title={`${ACCESS_HELP[access.level]}. From ${access.source}.`}>
      {accessText(access)}
    </span>
  );
}

/** Renders `code` spans written with backticks in rule texts. */
export function Ticks({ text }) {
  return text.split(/(`[^`]+`)/g).map((part, i) =>
    part.startsWith('`') && part.endsWith('`') ? <code key={i}>{part.slice(1, -1)}</code> : part,
  );
}

const BAR_ORDER = ['OPEN', 'PUBLIC', 'UNMATCHED', 'CUSTOM', 'AUTHENTICATED', 'ROLE', 'DENIED'];

function AccessBar({ access, total }) {
  if (!total) return null;
  const parts = BAR_ORDER.filter((l) => access[l] > 0);
  return (
    <figure className="access-bar">
      <div className="access-bar__track" role="img" aria-label={parts.map((l) => `${access[l]} ${ACCESS_LABEL[l]}`).join(', ')}>
        {parts.map((l) => (
          <span key={l} className={`access-bar__seg access--${l.toLowerCase()}`} style={{ flexGrow: access[l] }} />
        ))}
      </div>
      <figcaption>
        {parts.map((l) => (
          <span key={l} className="access-bar__key">
            <i className={`access-bar__dot access--${l.toLowerCase()}`} />
            <b>{access[l]}</b> {l === 'ROLE' ? 'need a role' : ACCESS_LABEL[l].toLowerCase()}
          </span>
        ))}
      </figcaption>
    </figure>
  );
}

function Patterns({ list }) {
  const [all, setAll] = useState(false);
  const shown = all ? list : list.slice(0, 4);
  return (
    <span className="rule__paths">
      {shown.map((p) => (
        <code key={p}>{p}</code>
      ))}
      {list.length > 4 && (
        <button className="linkish" onClick={() => setAll((a) => !a)}>
          {all ? 'fewer' : `+${list.length - 4} more`}
        </button>
      )}
    </span>
  );
}

function SecFinding({ f, repo }) {
  const [open, setOpen] = useState(false);
  const href = sourceUrl(repo, f.file, f.line);
  const fileName = f.file ? f.file.split('/').pop() : null;
  return (
    <li className={`finding finding--${f.severity.toLowerCase()}`}>
      <button className="finding__head" onClick={() => setOpen((o) => !o)} aria-expanded={open}>
        <span className={`sev sev--${f.severity.toLowerCase()}`}>{SEVERITY_LABEL[f.severity]}</span>
        <span className="finding__title">{f.title}</span>
        <span className="finding__where mono">
          {fileName ? `${fileName}${f.line ? `:${f.line}` : ''}` : 'whole app'}
        </span>
        <span className="finding__chev" aria-hidden="true">{open ? '−' : '+'}</span>
      </button>
      {open && (
        <div className="finding__body">
          <p><Ticks text={f.detail} /></p>
          {f.snippet && (
            <pre className="code code--numbered" aria-label="Source line, secrets masked" tabIndex={0}>
              <span className="hl"><i>{f.line || ''}</i>{f.snippet}{'\n'}</span>
            </pre>
          )}
          <p className="finding__links">
            {href && (
              <a href={href} target="_blank" rel="noreferrer">
                {fileName}:{f.line} on GitHub
              </a>
            )}
            {f.profile && <span className="muted">Applies to the <code>{f.profile}</code> profile</span>}
          </p>
          <div className="fix">
            <h4>How to fix it</h4>
            <p><Ticks text={f.fix} /></p>
          </div>
        </div>
      )}
    </li>
  );
}

export default function SecurityView({ data }) {
  const sec = data.security;
  const [filter, setFilter] = useState('ALL');
  const findings = sec?.findings ?? [];
  const shown = useMemo(() => (filter === 'ALL' ? findings : findings.filter((f) => f.severity === filter)), [findings, filter]);

  if (!sec) {
    return (
      <div className="empty">
        <h2>No security data</h2>
        <p>This result was saved before the Security X-Ray existed. Analyze the repo again to see it.</p>
      </div>
    );
  }

  const chainFile = sec.rules[0]?.file;
  const total = data.endpoints.length;

  return (
    <div className="security">
      <section className="sec-overview" aria-label="Overview">
        <dl className="sec-facts">
          <div>
            <dt>Spring Security</dt>
            <dd>{sec.springSecurity ? 'In the build' : 'Not in the build'}</dd>
          </div>
          <div>
            <dt>Access rules</dt>
            <dd>
              {!sec.springSecurity
                ? 'None: every endpoint is open'
                : !sec.customChain
                  ? 'Spring Boot default: login for everything'
                  : sec.rules.length > 0
                    ? <>{sec.rules.length} URL rule{sec.rules.length === 1 ? '' : 's'} in <span className="mono">{chainFile.split('/').pop()}</span></>
                    : 'A filter chain we could not read'}
            </dd>
          </div>
          <div>
            <dt>Config files</dt>
            <dd>{sec.configFiles.length === 0 ? 'None found' : `${sec.configFiles.length} read`}</dd>
          </div>
        </dl>
        {total > 0 && (
          <div className="sec-access">
            <h2 className="sec-h">Who can call the {total} endpoint{total === 1 ? '' : 's'}</h2>
            <AccessBar access={sec.access} total={total} />
          </div>
        )}
      </section>

      <section aria-labelledby="sec-findings">
        <h2 id="sec-findings" className="sec-h">Findings</h2>
        {findings.length === 0 ? (
          <p className="muted">
            None of the security and config rules matched: no committed secrets, risky settings, open CORS or public write
            endpoints were found.
          </p>
        ) : (
          <>
            <div className="health__bar" role="group" aria-label="Filter by severity">
              {['ALL', 'HIGH', 'MEDIUM', 'LOW'].map((s) => (
                <button key={s} className="pill" aria-pressed={filter === s} onClick={() => setFilter(s)}>
                  {s === 'ALL' ? `All ${findings.length}` : `${SEVERITY_LABEL[s]} ${sec.counts[s] ?? 0}`}
                </button>
              ))}
            </div>
            <ul className="findings">
              {shown.map((f, i) => (
                <SecFinding key={`${f.rule}-${f.file}-${f.line}-${i}`} f={f} repo={data.repo} />
              ))}
            </ul>
          </>
        )}
      </section>

      {sec.rules.length > 0 && (
        <section aria-labelledby="sec-rules">
          <h2 id="sec-rules" className="sec-h">URL rules, in the order Spring checks them</h2>
          <p className="muted sec-sub">The first rule that matches a request decides. Method annotations such as @PreAuthorize can make it stricter.</p>
          <ol className="rules">
            {sec.rules.map((r, i) => {
              const href = sourceUrl(data.repo, r.file, r.line);
              return (
                <li key={i} className="rule">
                  <span className="rule__methods">
                    {r.methods.length === 0 ? <span className="muted">Any</span> : r.methods.map((m) => <MethodTag key={m} method={m} />)}
                  </span>
                  {r.anyRequest ? <span className="rule__paths"><em>every other request</em></span> : <Patterns list={r.patterns} />}
                  <AccessTag access={{ level: r.level, roles: r.roles, source: `${r.file.split('/').pop()}:${r.line}` }} />
                  {href ? (
                    <a className="mono rule__where" href={href} target="_blank" rel="noreferrer">line {r.line}</a>
                  ) : (
                    <span className="mono rule__where muted">line {r.line}</span>
                  )}
                </li>
              );
            })}
          </ol>
        </section>
      )}

      <section aria-labelledby="sec-config">
        <h2 id="sec-config" className="sec-h">Config files read</h2>
        {sec.configFiles.length === 0 ? (
          <p className="muted">No application.yml, application.properties or .env files in the main sources.</p>
        ) : (
          <ul className="config-files">
            {sec.configFiles.map((c) => (
              <li key={c} className="mono">{c}</li>
            ))}
          </ul>
        )}
        <p className="fineprint">
          Secret values are never shown or stored in findings: we name the key and replace the value with dots. Test
          sources and test configs are skipped, and dev, local and test profiles count as low risk.
        </p>
      </section>
    </div>
  );
}
