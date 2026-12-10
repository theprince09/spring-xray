import { BANDS, PLAIN_BAND_LABEL } from './model.js';

export const NODE_W = 196;
export const NODE_H = 52;
const GAP_X = 26;
const GAP_Y = 20;
const BAND_PAD_TOP = 44;
const BAND_PAD_BOTTOM = 26;
const BAND_GAP = 14;
const MAX_PER_ROW = 9;
const SIDE = 40;

/**
 * Places every class in its stratum, then reorders each stratum so connected classes sit
 * above and below each other (barycenter heuristic), which keeps edges short and mostly vertical.
 */
export function layoutStrata(nodes, edges, { showOther, plain = false }) {
  const visibleBands = BANDS.filter((b) => showOther || b.id !== 'other');
  const byBand = new Map(visibleBands.map((b) => [b.id, []]));
  for (const n of nodes) {
    const band = visibleBands.find((b) => b.kinds.includes(n.kind));
    if (band) byBand.get(band.id).push(n);
  }
  for (const list of byBand.values()) {
    list.sort((a, b) => a.packageName.localeCompare(b.packageName) || a.name.localeCompare(b.name));
  }

  const neighbours = new Map();
  for (const e of edges) {
    if (!neighbours.has(e.from)) neighbours.set(e.from, []);
    if (!neighbours.has(e.to)) neighbours.set(e.to, []);
    neighbours.get(e.from).push(e.to);
    neighbours.get(e.to).push(e.from);
  }

  // A few up-and-down sweeps: each node moves toward the average position of its neighbours.
  const pos = new Map();
  // Positions are centred on 0 because every row is drawn centred: index 0 of a 3-item row sits
  // under index 2 of a 7-item row, not under its index 0.
  const centred = (list, i) => i - (Math.min(list.length, MAX_PER_ROW) - 1) / 2;
  const index = () => {
    for (const list of byBand.values()) list.forEach((n, i) => pos.set(n.id, centred(list, i)));
  };
  index();
  const bandLists = [...byBand.values()];
  for (let sweep = 0; sweep < 6; sweep++) {
    const order = sweep % 2 === 0 ? bandLists : [...bandLists].reverse();
    for (const list of order) {
      const score = new Map(
        list.map((n) => {
          const ns = (neighbours.get(n.id) || []).filter((id) => pos.has(id));
          return [n.id, ns.length ? ns.reduce((s, id) => s + pos.get(id), 0) / ns.length : pos.get(n.id)];
        }),
      );
      list.sort((a, b) => score.get(a.id) - score.get(b.id));
      list.forEach((n, i) => pos.set(n.id, centred(list, i)));
    }
  }

  const widest = Math.max(1, ...bandLists.map((l) => Math.min(MAX_PER_ROW, l.length)));
  const contentW = widest * NODE_W + (widest - 1) * GAP_X;
  const bandW = contentW + SIDE * 2;

  const placed = [];
  const bands = [];
  let y = 0;
  for (const band of visibleBands) {
    const list = byBand.get(band.id);
    if (!list.length) continue;
    const rows = Math.ceil(list.length / MAX_PER_ROW);
    const height = BAND_PAD_TOP + rows * NODE_H + (rows - 1) * GAP_Y + BAND_PAD_BOTTOM;
    bands.push({ ...band, label: plain ? PLAIN_BAND_LABEL[band.id] : band.label, y, height, width: bandW, count: list.length });

    for (let r = 0; r < rows; r++) {
      const row = list.slice(r * MAX_PER_ROW, (r + 1) * MAX_PER_ROW);
      const rowW = row.length * NODE_W + (row.length - 1) * GAP_X;
      const x0 = SIDE + (contentW - rowW) / 2;
      row.forEach((n, i) => {
        placed.push({ node: n, x: x0 + i * (NODE_W + GAP_X), y: y + BAND_PAD_TOP + r * (NODE_H + GAP_Y) });
      });
    }
    y += height + BAND_GAP;
  }
  return { placed, bands };
}
