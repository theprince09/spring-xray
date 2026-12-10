import { BANDS, PLAIN_BAND_LABEL, bandOf, sourceUrl } from './model.js';

/** Short words for who may call an endpoint. */
export const ACCESS_LABEL = {
  OPEN: 'Open',
  PUBLIC: 'Public',
  AUTHENTICATED: 'Login',
  ROLE: 'Role',
  CUSTOM: 'Custom rule',
  DENIED: 'Denied',
  UNMATCHED: 'No rule',
};

export const ACCESS_HELP = {
  OPEN: 'Anyone can call it: the app has no Spring Security',
  PUBLIC: 'Anyone can call it: permitAll()',
  AUTHENTICATED: 'Any logged-in user',
  ROLE: 'Only users with this role or authority',
  CUSTOM: 'A custom check we did not model',
  DENIED: 'Nobody: denyAll()',
  UNMATCHED: 'No URL rule in the security config matches this path',
};

export function accessText(access) {
  if (!access) return '';
  if (access.level === 'ROLE' && access.roles) return access.roles;
  return ACCESS_LABEL[access.level] ?? access.level;
}

export const SEVERITY_ORDER = ['HIGH', 'MEDIUM', 'LOW'];
const SEV_WORD = { HIGH: 'High', MEDIUM: 'Medium', LOW: 'Low' };

export const GRADE_COLOR = { A: '#1F7A4D', B: '#4E8A2E', C: '#A07A00', D: '#C0611A', F: '#B3261E' };

/** On screen the grade is plain text in a tone: good, middling or bad. GRADE_COLOR stays for print and the badge. */
export const GRADE_TONE = { A: 'var(--accent)', B: 'var(--accent)', C: 'var(--amber)', D: 'var(--amber)', F: 'var(--red)' };

/** "repo-name" safe for a file name. */
export function fileBase(data) {
  return (data.repo.name || 'repo').replace(/[^A-Za-z0-9._-]+/g, '-');
}

export function download(filename, content, type) {
  const blob = content instanceof Blob ? content : new Blob([content], { type });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function mermaidLabel(s) {
  return String(s).replace(/"/g, '#quot;');
}

/**
 * The architecture as a Mermaid flowchart, one subgraph per layer. Pastes straight into a GitHub README,
 * Notion or any Mermaid editor.
 */
export function toMermaid(data, { showOther = false, showInheritance = false } = {}) {
  const { graph } = data;
  const plain = graph.mode === 'PLAIN_JAVA';
  const nodes = graph.nodes.filter((n) => showOther || n.kind !== 'OTHER');
  const ids = new Map(nodes.map((n, i) => [n.id, `n${i + 1}`]));
  const lines = ['flowchart TB'];

  for (const band of BANDS) {
    const members = nodes.filter((n) => bandOf(n.kind)?.id === band.id);
    if (members.length === 0) continue;
    const label = plain ? PLAIN_BAND_LABEL[band.id] : band.label;
    lines.push(`  subgraph ${band.id}["${mermaidLabel(label)}"]`);
    for (const n of members) lines.push(`    ${ids.get(n.id)}["${mermaidLabel(n.name)}"]`);
    lines.push('  end');
  }

  const seen = new Set();
  for (const e of graph.edges) {
    const from = ids.get(e.from);
    const to = ids.get(e.to);
    if (!from || !to || from === to) continue;
    const key = `${from}|${to}|${e.type}`;
    if (seen.has(key)) continue;
    seen.add(key);
    if (e.type === 'INJECTS' || e.type === 'USES') lines.push(`  ${from} --> ${to}`);
    else if (e.type === 'MANAGES') lines.push(`  ${from} -. manages .-> ${to}`);
    else if (showInheritance && (e.type === 'EXTENDS' || e.type === 'IMPLEMENTS')) {
      lines.push(`  ${from} -. ${e.type.toLowerCase()} .-> ${to}`);
    }
  }

  const fills = { entry: '#e7e9ee', web: '#dde8f1', service: '#e2ecdd', data: '#f1e7d3', domain: '#eadde7', other: '#eceeed' };
  for (const band of BANDS) {
    if (nodes.some((n) => bandOf(n.kind)?.id === band.id)) {
      lines.push(`  style ${band.id} fill:${fills[band.id]},stroke:#c3cbd1`);
    }
  }
  return lines.join('\n') + '\n';
}

/** A traced request as a Mermaid sequence diagram: who calls whom, in order. */
export function traceToMermaid(endpoint) {
  const steps = endpoint.flow ?? [];
  const lines = ['sequenceDiagram', '  actor Client'];
  const declared = new Set();
  const declare = (name) => {
    if (!declared.has(name)) {
      declared.add(name);
      lines.push(`  participant ${name}`);
    }
  };
  steps.forEach((s) => declare(s.className));
  steps.forEach((s, i) => {
    let parent = 'Client';
    for (let j = i - 1; j >= 0; j--) {
      if (steps[j].depth === s.depth - 1) {
        parent = steps[j].className;
        break;
      }
    }
    let msg;
    if (i === 0) msg = `${endpoint.httpMethod} ${endpoint.path}`;
    else if (s.kind === 'ENTITY') msg = s.note ?? 'reads and writes';
    else msg = `${s.method ?? ''}()${s.note ? ` (${s.note})` : ''}`;
    lines.push(`  ${parent}->>${s.className}: ${msg.replace(/[;#]/g, ' ')}`);
  });
  return lines.join('\n') + '\n';
}

function mdCell(s) {
  return String(s ?? '').replace(/\|/g, '\\|').replace(/\n/g, ' ');
}

function link(data, file, line) {
  if (!file) return '';
  const name = `${file.split('/').pop()}${line ? `:${line}` : ''}`;
  const url = sourceUrl(data.repo, file, line);
  return url ? `[${name}](${url})` : `\`${name}\``;
}

/** The whole X-ray as one Markdown file: GitHub renders the Mermaid block as a diagram. */
export function toMarkdown(data, opts = {}) {
  const { repo, stats, graph, health, security } = data;
  const out = [];
  const date = new Date(data.analyzedAt ?? Date.now()).toISOString().slice(0, 10);
  out.push(`# ${repo.owner}/${repo.name}: Spring X-Ray report`, '');
  out.push(
    `Branch \`${repo.branch}\`${repo.commitSha ? ` at commit \`${repo.commitSha.slice(0, 7)}\`` : ''}, analyzed ${date}.`,
    '',
  );
  if (health) {
    out.push(
      `**Health: ${health.grade} (${health.score}/100).** Code findings cost ${health.codePoints} points, ` +
        `security and config findings ${health.securityPoints}.`,
      '',
    );
  }

  out.push('## At a glance', '', '| | |', '|---|---|');
  out.push(`| Source files | ${stats.mainFiles} (${stats.totalLines.toLocaleString('en-US')} lines) |`);
  if (graph.mode === 'PLAIN_JAVA') {
    out.push(`| Classes | ${graph.nodes.length} |`);
  } else {
    const k = graph.kindCounts;
    out.push(`| Controllers | ${k.CONTROLLER ?? 0} |`, `| Services | ${k.SERVICE ?? 0} |`, `| Repositories | ${k.REPOSITORY ?? 0} |`);
    out.push(`| Entities | ${stats.entities} |`, `| Endpoints | ${stats.endpoints} |`);
  }
  if (security) {
    out.push(`| Spring Security | ${security.springSecurity ? (security.customChain ? 'Yes, with its own filter chain' : 'Yes, Spring Boot defaults') : 'No'} |`);
  }
  out.push('');

  out.push('## Architecture', '', '```mermaid', toMermaid(data, opts).trimEnd(), '```', '');

  if (data.endpoints.length > 0) {
    out.push('## Endpoints', '', '| Method | Path | Handler | Who can call it |', '|---|---|---|---|');
    for (const e of data.endpoints) {
      out.push(`| ${e.httpMethod} | \`${mdCell(e.path)}\` | ${mdCell(`${e.controllerName}.${e.handler}()`)} | ${mdCell(accessText(e.access))} |`);
    }
    out.push('');
  }

  const entities = (data.entities?.entities ?? []).filter((e) => e.kind === 'ENTITY' || e.kind === 'DOCUMENT');
  if (entities.length > 0) {
    out.push('## Database model', '', '| Entity | Table | Fields |', '|---|---|---|');
    for (const e of entities) {
      out.push(`| ${e.name} | ${e.table ?? '(default)'} | ${mdCell(e.fields.map((f) => f.name).join(', '))} |`);
    }
    out.push('');
  }

  const findings = security?.findings ?? [];
  if (findings.length > 0) {
    out.push('## Security and config findings', '');
    for (const f of findings) {
      out.push(`### ${SEV_WORD[f.severity]}: ${f.title}`, '');
      if (f.file) out.push(`${link(data, f.file, f.line)}${f.profile ? ` (profile \`${f.profile}\`)` : ''}`, '');
      if (f.snippet) out.push('```', f.snippet, '```', '');
      out.push(f.detail, '', `**Fix:** ${f.fix}`, '');
    }
  }

  const smells = data.smells ?? [];
  if (smells.length > 0) {
    out.push('## Code findings', '');
    for (const s of smells) {
      out.push(`- **${SEV_WORD[s.severity]}: ${s.title}** in ${link(data, s.file, s.line)}. ${s.detail} *Fix:* ${s.fix}`);
    }
    out.push('');
  }

  if (health) {
    out.push('## How the score works', '');
    out.push(
      'Start at 100. Each finding costs points by severity: High 8, Medium 3, Low 1. One rule can cost at most 16 points, ' +
        'so one pattern repeated across a big repo cannot sink the score alone. Grades: A 90+, B 80+, C 70+, D 60+, F below 60.',
      '',
    );
    if (health.deductions.length > 0) {
      out.push('| Area | Rule | Findings | Points |', '|---|---|---|---|');
      for (const d of health.deductions) {
        const n = [d.high && `${d.high} high`, d.medium && `${d.medium} medium`, d.low && `${d.low} low`].filter(Boolean).join(', ');
        out.push(`| ${d.category} | ${mdCell(d.label)} | ${n} | -${d.points}${d.capped ? ' (capped)' : ''} |`);
      }
      out.push('');
    }
  }
  out.push('---', '', '*Made with Spring X-Ray. Every finding comes from a fixed rule over the parsed code. Secret values are masked.*', '');
  return out.join('\n');
}
