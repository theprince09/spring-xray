import { useEffect, useMemo, useRef, useState } from 'react';
import { GRADE_TONE } from '../report.js';

/**
 * The landing page's moving picture: the sample app's real classes, built into layers, then the four things
 * Spring X-Ray does with them, one after another, on a loop. Each loop shuffles where the classes land, so
 * the map is rebuilt rather than replayed. Everything shown comes from the sample app's actual scan.
 */

const W = 560;
const H = 420;
const BAND_H = 92;
const TOP = 26;
const NODE_W = 104;
const NODE_H = 30;
const PER_BAND = 4;

const LAYERS = [
  { id: 'web', label: 'Controllers', kinds: ['CONTROLLER'] },
  { id: 'service', label: 'Services', kinds: ['SERVICE', 'COMPONENT'] },
  { id: 'data', label: 'Repositories', kinds: ['REPOSITORY'] },
  { id: 'entity', label: 'Entities', kinds: ['ENTITY'] },
];

export const SCENES = [
  { id: 'map', title: 'Map', ms: 3400 },
  { id: 'trace', title: 'Trace', ms: 4200 },
  { id: 'access', title: 'Who can call', ms: 3600 },
  { id: 'health', title: 'Health grade', ms: 3600 },
];

const ACCESS_TEXT = { OPEN: 'open', PUBLIC: 'public', AUTHENTICATED: 'login', ROLE: 'role', CUSTOM: 'custom', DENIED: 'denied' };

function shuffle(list, seed) {
  const a = [...list];
  let s = seed;
  for (let i = a.length - 1; i > 0; i--) {
    s = (s * 9301 + 49297) % 233280;
    const j = Math.floor((s / 233280) * (i + 1));
    [a[i], a[j]] = [a[j], a[i]];
  }
  return a;
}

/** Picks the classes, the endpoint to trace and the facts to show, from the sample's scan. */
function model(sample) {
  const g = sample.graph;
  const degree = new Map();
  for (const e of g.edges) {
    degree.set(e.from, (degree.get(e.from) || 0) + 1);
    degree.set(e.to, (degree.get(e.to) || 0) + 1);
  }
  const endpoint = [...sample.endpoints].sort((a, b) => new Set(b.flow.map((s) => s.classId)).size
    - new Set(a.flow.map((s) => s.classId)).size)[0];
  const onTrace = new Set(endpoint?.flow.map((s) => s.classId) || []);
  const layers = LAYERS.map((l) => ({
    ...l,
    nodes: g.nodes
      .filter((n) => l.kinds.includes(n.kind))
      .sort((a, b) => (onTrace.has(b.id) - onTrace.has(a.id)) || (degree.get(b.id) || 0) - (degree.get(a.id) || 0))
      .slice(0, PER_BAND),
  }));
  const shown = new Set(layers.flatMap((l) => l.nodes.map((n) => n.id)));
  const layerOf = new Map(layers.flatMap((l, i) => l.nodes.map((n) => [n.id, i])));
  // Edges between layers only: same-layer arrows would loop over the boxes at this size.
  const edges = g.edges.filter((e) => shown.has(e.from) && shown.has(e.to) && layerOf.get(e.from) !== layerOf.get(e.to)
    && (e.type === 'INJECTS' || e.type === 'MANAGES'));

  // The trace: the endpoint's calls in order, kept to the classes on screen, without repeats.
  const path = [];
  for (const s of endpoint?.flow || []) {
    if (shown.has(s.classId) && path[path.length - 1] !== s.classId && !path.includes(s.classId)) path.push(s.classId);
  }

  // Who can call each controller: its endpoints' most common access level.
  const access = new Map();
  for (const n of layers[0].nodes) {
    const levels = sample.endpoints.filter((e) => e.controllerId === n.id).map((e) => e.access?.level).filter(Boolean);
    const top = [...levels.reduce((m, l) => m.set(l, (m.get(l) || 0) + 1), new Map())].sort((a, b) => b[1] - a[1])[0];
    if (top) access.set(n.id, ACCESS_TEXT[top[0]] || top[0].toLowerCase());
  }
  const worst = new Map();
  for (const s of sample.smells) {
    if (!shown.has(s.classId)) continue;
    if (!worst.has(s.classId) || s.severity === 'HIGH') worst.set(s.classId, s.severity);
  }
  const findings = [...sample.smells.filter((s) => s.severity === 'HIGH'), ...sample.security.findings]
    .slice(0, 3).map((f) => f.title);
  return { layers, edges, endpoint, path, access, worst, findings, health: sample.health };
}

function place(layers, seed) {
  const pos = new Map();
  layers.forEach((l, li) => {
    const order = shuffle(l.nodes, seed + li * 7);
    const slots = order.length;
    const left = 96;
    const gap = Math.min(28, (W - 12 - left - slots * NODE_W) / Math.max(1, slots - 1));
    order.forEach((n, i) => {
      pos.set(n.id, { x: left + i * (NODE_W + gap), y: TOP + li * BAND_H + 30 });
    });
  });
  return pos;
}

const mid = (p, dy) => ({ x: p.x + NODE_W / 2, y: p.y + dy });

export default function HeroDemo({ sample, onSample }) {
  const m = useMemo(() => model(sample), [sample]);
  const reduce = typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  const [scene, setScene] = useState(reduce ? 1 : 0);
  const [cycle, setCycle] = useState(1);
  const [paused, setPaused] = useState(false);
  const pos = useMemo(() => place(m.layers, cycle * 13), [m, cycle]);
  const timer = useRef(0);

  useEffect(() => {
    if (reduce || paused) return undefined;
    timer.current = setTimeout(() => {
      if (scene === SCENES.length - 1) {
        setCycle((c) => c + 1);
        setScene(0);
      } else {
        setScene(scene + 1);
      }
    }, SCENES[scene].ms);
    return () => clearTimeout(timer.current);
  }, [scene, paused, reduce]);

  const sceneId = SCENES[scene].id;
  const onPath = new Set(m.path);
  const nodeOrder = m.layers.flatMap((l) => l.nodes.map((n) => n.id));
  const appear = shuffle(nodeOrder, cycle * 31);

  // The trace follows the arrows: out of a box's bottom and into the next one's top, or sideways within a layer.
  let tracePath = '';
  m.path.forEach((id, i) => {
    const p = pos.get(id);
    const c = { x: p.x + NODE_W / 2, y: p.y + NODE_H / 2 };
    if (i === 0) {
      tracePath = `M${c.x},${c.y}`;
      return;
    }
    const q = pos.get(m.path[i - 1]);
    if (Math.abs(q.y - p.y) < 1) {
      const fromX = q.x < p.x ? q.x + NODE_W : q.x;
      const toX = q.x < p.x ? p.x : p.x + NODE_W;
      tracePath += ` L${fromX},${c.y} L${toX},${c.y} L${c.x},${c.y}`;
    } else {
      const down = p.y > q.y;
      const out = { x: q.x + NODE_W / 2, y: down ? q.y + NODE_H : q.y };
      const inn = { x: c.x, y: down ? p.y : p.y + NODE_H };
      const bend = down ? 26 : -26;
      tracePath += ` L${out.x},${out.y} C${out.x},${out.y + bend} ${inn.x},${inn.y - bend} ${inn.x},${inn.y} L${c.x},${c.y}`;
    }
  });

  return (
    <figure
      className={`hero-demo hero-demo--${sceneId}`}
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
    >
      <svg viewBox={`0 0 ${W} ${H}`} role="img" key={`c${cycle}`}
        aria-label={`Animated example on the sample app: ${SCENES.map((s) => s.title.toLowerCase()).join(', ')}.`}>
        {m.layers.map((l, li) => (
          <g key={l.id}>
            <rect className="hd-band" x="0" y={TOP + li * BAND_H} width={W} height={BAND_H - 6} rx="6" />
            <text className="hd-band__label" x="12" y={TOP + li * BAND_H + 18}>{l.label}</text>
          </g>
        ))}

        <g className="hd-edges">
          {m.edges.map((e, i) => {
            const a = mid(pos.get(e.from), NODE_H);
            const b = mid(pos.get(e.to), 0);
            return (
              <path
                key={`${e.from}>${e.to}>${e.type}`}
                className={`hd-edge${e.type === 'MANAGES' ? ' hd-edge--data' : ''}`}
                d={`M${a.x},${a.y} C${a.x},${a.y + 26} ${b.x},${b.y - 26} ${b.x},${b.y}`}
                style={{ '--d': `${1100 + i * 40}ms` }}
                pathLength="1"
              />
            );
          })}
        </g>

        {/* Drawn under the boxes, so the line runs between them and never over a name. */}
        {sceneId === 'trace' && m.endpoint && <path className="hd-trace__line" d={tracePath} pathLength="1" />}

        {nodeOrder.map((id) => {
          const n = m.layers.flatMap((l) => l.nodes).find((x) => x.id === id);
          const p = pos.get(id);
          const dim = (sceneId === 'trace' && !onPath.has(id)) || (sceneId === 'access' && !m.access.has(id))
            || sceneId === 'health';
          return (
            <g key={id} transform={`translate(${p.x} ${p.y})`}>
            <g className={`hd-node${onPath.has(id) && sceneId === 'trace' ? ' hd-node--hot' : ''}${dim ? ' hd-node--dim' : ''}`}
              style={{ '--d': `${appear.indexOf(id) * 70}ms` }}>
              <rect width={NODE_W} height={NODE_H} rx="4" />
              <text x="9" y="19">{n.name.length > 13 ? `${n.name.slice(0, 12)}…` : n.name}</text>
              {(sceneId === 'access' || sceneId === 'health') && m.worst.get(id) && (
                <circle className={`hd-mark hd-mark--${m.worst.get(id).toLowerCase()}`} cx={NODE_W - 9} cy="9" r="3.5" />
              )}
              {sceneId === 'access' && m.access.get(id) && (
                <g className="hd-tag" transform={`translate(0 ${NODE_H + 4})`}>
                  <rect width={m.access.get(id).length * 6.4 + 12} height="16" rx="3" />
                  <text x="6" y="11.5">{m.access.get(id)}</text>
                </g>
              )}
            </g>
            </g>
          );
        })}

        {sceneId === 'trace' && m.endpoint && (
          <g className="hd-trace">
            <g transform={`translate(${W - 214} 4)`}>
              <rect className="hd-pill" width="210" height="20" rx="4" />
              <text className="hd-pill__text" x="8" y="14">{m.endpoint.httpMethod} {m.endpoint.path}</text>
            </g>
            <circle className="hd-dot" r="5">
              {!reduce && <animateMotion dur="2.6s" begin="0.3s" fill="freeze" path={tracePath} />}
            </circle>
          </g>
        )}

        {sceneId === 'health' && (
          <g className="hd-health" transform={`translate(${W / 2 - 113} ${H / 2 - 52})`}>
            <rect width="226" height="122" rx="8" />
            <text className="hd-grade" x="16" y="52" style={{ fill: GRADE_TONE[m.health.grade] }}>{m.health.grade}</text>
            <text className="hd-score" x="58" y="34">{m.health.score} out of 100</text>
            <text className="hd-score__sub" x="58" y="52">from fixed rules, not AI</text>
            {m.findings.slice(0, 3).map((f, i) => (
              <text key={f} className="hd-finding" x="16" y={78 + i * 16}>{f.length > 33 ? `${f.slice(0, 32)}…` : f}</text>
            ))}
          </g>
        )}
      </svg>

      <figcaption className="hero-demo__steps">
        <ol>
          {SCENES.map((s, i) => (
            <li key={s.id}>
              <button
                type="button"
                className={i === scene ? 'is-on' : ''}
                aria-current={i === scene ? 'step' : undefined}
                onClick={() => { setScene(i); setPaused(true); }}
              >
                <span className="hero-demo__n">{i + 1}</span>{s.title}
                {i === scene && !paused && !reduce && <i className="hero-demo__bar" style={{ animationDuration: `${s.ms}ms` }} key={`${cycle}-${i}`} />}
              </button>
            </li>
          ))}
        </ol>
        <button type="button" className="linkish hero-demo__open" onClick={onSample}>Open this sample</button>
      </figcaption>
    </figure>
  );
}
