import { useState } from 'react';
import { badgeUrl } from '../api.js';
import { GRADE_TONE } from '../report.js';

function Badge({ repo }) {
  const [copied, setCopied] = useState(false);
  const img = badgeUrl(repo.owner, repo.name);
  const page = `${window.location.origin}/?repo=${repo.owner}/${repo.name}`;
  const markdown = `[![Spring X-Ray health](${img})](${page})`;

  function copy() {
    navigator.clipboard?.writeText(markdown).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 1800);
    });
  }

  return (
    <div className="badge-box">
      <h3>Put the grade in your README</h3>
      <img src={img} alt={`Spring X-Ray health badge for ${repo.owner}/${repo.name}`} height="20" />
      <pre className="badge-box__code mono" tabIndex={0}>{markdown}</pre>
      <button className="btn-secondary" onClick={copy}>{copied ? 'Copied' : 'Copy Markdown'}</button>
      <p className="fineprint">The badge shows the grade from the latest analysis, so run it again after you push fixes.</p>
    </div>
  );
}

function findingsText(d) {
  return [d.high && `${d.high} high`, d.medium && `${d.medium} medium`, d.low && `${d.low} low`].filter(Boolean).join(', ');
}

export default function ScoreCard({ data, onOpenSecurity }) {
  const h = data.health;
  if (!h) return null;
  const plain = data.graph.mode === 'PLAIN_JAVA';
  return (
    <section className="score" aria-label={`Health grade ${h.grade}, ${h.score} out of 100`}>
      <div className="score__main" style={{ '--tone': GRADE_TONE[h.grade] }}>
        <div className="score__text">
          <p className="score__figure"><b>{h.score}</b><span>/ 100</span></p>
          <p className="score__grade-line">Grade <span className="grade-text">{h.grade}</span></p>
          <div className="score__meter" style={{ '--w': `${h.score}%` }} aria-hidden="true"><div /></div>
        </div>
        <div className="score__text">
          <p>
            Code findings cost <b>{h.codePoints}</b> point{h.codePoints === 1 ? '' : 's'},{' '}
            <button className="linkish" onClick={onOpenSecurity}>security and config</button> findings{' '}
            <b>{h.securityPoints}</b>.
          </p>
          {plain && <p className="muted">Plain Java repo: most rules are about Spring, so few of them apply here.</p>}
        </div>
      </div>

      {h.deductions.length > 0 && (
        <table className="deductions">
          <caption className="sr-only">Points lost, by rule</caption>
          <thead>
            <tr><th scope="col">Rule</th><th scope="col">Area</th><th scope="col">Findings</th><th scope="col" className="num">Points</th></tr>
          </thead>
          <tbody>
            {h.deductions.map((d) => (
              <tr key={d.category + d.rule}>
                <td>{d.label}</td>
                <td className="muted">{d.category}</td>
                <td className="muted">{findingsText(d)}</td>
                <td className="num mono">−{d.points}{d.capped && <span className="capped" title="One rule costs at most 16 points"> max</span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <details className="score__how">
        <summary>How the score works</summary>
        <p>
          Start at 100. Each finding costs points by severity: High 8, Medium 3, Low 1. One rule costs at most 16 points,
          so a single pattern repeated across a big repo can’t sink the score alone. A is 90 or more, B 80, C 70, D 60,
          and anything lower is F.
        </p>
      </details>

      {!data.repo.sample && <Badge repo={data.repo} />}
    </section>
  );
}
