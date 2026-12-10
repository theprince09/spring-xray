import { bandOf, shortPackage } from './model.js';

/** A layer with more classes than this opens grouped by package once the whole map is big. */
export const GROUP_BAND_OVER = 40;
export const BIG_MAP = 150;
/** Smaller packages stay as their classes: a box for two classes hides more than it saves. */
export const MIN_GROUP = 3;

export const pkgGroupId = (band, pkg) => `pkg:${band}:${pkg}`;
export const bandGroupId = (band) => `band:${band}`;
export const isGroupId = (id) => id.startsWith('pkg:') || id.startsWith('band:');

/** Layers that start grouped: the crowded ones, and only when the map as a whole is big. */
export function defaultGrouped(nodes) {
  if (nodes.length <= BIG_MAP) return new Set();
  const counts = new Map();
  for (const n of nodes) {
    const b = bandOf(n.kind)?.id;
    if (b) counts.set(b, (counts.get(b) || 0) + 1);
  }
  return new Set([...counts].filter(([, c]) => c > GROUP_BAND_OVER).map(([b]) => b));
}

/**
 * Replaces classes with package boxes (in grouped layers) or one box per layer (in collapsed layers),
 * and merges the edges between them. A package with fewer than MIN_GROUP classes keeps showing them.
 *
 * Returns the nodes and edges to draw, plus memberOf: class id → the id it is drawn as.
 */
export function groupGraph(nodes, edges, { grouped, collapsed, open }) {
  if (!grouped.size && !collapsed.size) {
    return { nodes, edges, memberOf: new Map(), groups: new Map() };
  }
  const memberOf = new Map();
  const groups = new Map();
  const byPkg = new Map();
  for (const n of nodes) {
    const band = bandOf(n.kind)?.id;
    if (collapsed.has(band)) {
      const id = bandGroupId(band);
      if (!groups.has(id)) groups.set(id, { id, band, kind: n.kind, members: [], packages: new Set(), whole: true });
      groups.get(id).members.push(n);
      groups.get(id).packages.add(n.packageName);
    } else if (grouped.has(band)) {
      const id = pkgGroupId(band, n.packageName);
      if (!byPkg.has(id)) byPkg.set(id, []);
      byPkg.get(id).push(n);
    }
  }
  for (const [id, members] of byPkg) {
    if (members.length < MIN_GROUP || open.has(id)) continue;
    const band = bandOf(members[0].kind).id;
    groups.set(id, { id, band, kind: members[0].kind, members, packages: new Set([members[0].packageName]), whole: false });
  }
  for (const g of groups.values()) {
    for (const m of g.members) memberOf.set(m.id, g.id);
  }

  const drawn = [];
  const added = new Set();
  for (const n of nodes) {
    const gid = memberOf.get(n.id);
    if (!gid) {
      drawn.push(n);
    } else if (!added.has(gid)) {
      added.add(gid);
      const g = groups.get(gid);
      const pkg = g.whole ? '' : g.members[0].packageName;
      drawn.push({
        id: gid,
        name: g.whole ? 'All classes' : shortPackage(pkg),
        packageName: g.whole ? '￿' : pkg, // a whole layer sorts last; packages sort by name
        kind: g.kind,
        group: g.whole ? 'band' : 'package',
        count: g.members.length,
        packages: g.packages.size,
        members: g.members.map((m) => m.id),
        fullPackage: pkg,
      });
    }
  }

  const merged = new Map();
  for (const e of edges) {
    const from = memberOf.get(e.from) || e.from;
    const to = memberOf.get(e.to) || e.to;
    if (from === to) continue;
    const key = `${from}|${to}|${e.type}`;
    const cur = merged.get(key);
    if (cur) cur.count += 1;
    else merged.set(key, { from, to, type: e.type, count: 1 });
  }
  return { nodes: drawn, edges: [...merged.values()], memberOf, groups };
}
