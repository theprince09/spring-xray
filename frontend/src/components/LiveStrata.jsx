import { useEffect, useRef } from 'react';
import { BANDS } from '../model.js';

const LABEL_W = 200;
const ROW_GAP = 14;
const GROW_MS = 320;

/**
 * The map assembling while the scan runs: one tile per class, dropped into its layer the moment the server
 * parses it. Real data, not an animation of something that isn't there. Drawn on a canvas so a 3,000-class
 * repo stays smooth. With reduced motion, tiles just appear.
 */
export default function LiveStrata({ found, count, done }) {
  const ref = useRef(null);
  const frame = useRef(0);

  useEffect(() => {
    const canvas = ref.current;
    if (!canvas) return undefined;
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const css = getComputedStyle(document.documentElement);
    const color = (v, fallback) => css.getPropertyValue(v).trim() || fallback;
    const tile = color('--line-2', '#d6d6d0');
    const fresh = color('--accent', '#3f7d1f');
    const text = color('--text-3', '#6b6b64');
    const band = color('--band', '#efefeb');

    function draw() {
      const dpr = window.devicePixelRatio || 1;
      const width = canvas.parentElement.clientWidth;
      const areaW = width - LABEL_W;
      const per = new Map(BANDS.map((b) => [b.id, []]));
      for (const f of found) per.get(f.band)?.push(f);
      const biggest = Math.max(1, ...[...per.values()].map((l) => l.length));
      // Tiles shrink as the repo grows, so even the largest layer fits in a few rows.
      const size = Math.max(6, Math.min(14, Math.floor(Math.sqrt((areaW * 56) / biggest)) - 2));
      const gap = size > 8 ? 3 : 2;
      const perRow = Math.max(1, Math.floor(areaW / (size + gap)));
      const rows = BANDS.map((b) => ({ b, list: per.get(b.id), lines: Math.max(1, Math.ceil(per.get(b.id).length / perRow)) }));
      const height = rows.reduce((h, r) => h + r.lines * (size + gap) + ROW_GAP * 2, 0);
      if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
        canvas.width = Math.round(width * dpr);
        canvas.height = Math.round(height * dpr);
        canvas.style.height = `${height}px`;
      }
      const ctx = canvas.getContext('2d');
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, width, height);
      ctx.font = '12px "IBM Plex Sans", system-ui, sans-serif';
      ctx.textBaseline = 'middle';
      const now = performance.now();
      let y = 0;
      let moving = false;
      for (const { b, list, lines } of rows) {
        const h = lines * (size + gap) + ROW_GAP * 2;
        ctx.fillStyle = band;
        ctx.fillRect(0, y + 2, width, h - 4);
        ctx.fillStyle = text;
        ctx.fillText(`${b.label}  ${list.length}`, 10, y + ROW_GAP + size / 2);
        list.forEach((f, i) => {
          const age = reduce ? GROW_MS * 4 : now - f.at;
          const t = Math.min(1, age / GROW_MS);
          if (t < 1) moving = true;
          const e = 1 - (1 - t) ** 3; // ease out
          const s = size * (0.4 + 0.6 * e);
          const x = LABEL_W + (i % perRow) * (size + gap) + (size - s) / 2;
          const ty = y + ROW_GAP + Math.floor(i / perRow) * (size + gap) + (size - s) / 2;
          ctx.globalAlpha = e;
          // A tile shows in the accent only while it grows in, then settles to the neutral tile colour.
          ctx.fillStyle = t < 1 ? fresh : tile;
          ctx.fillRect(x, ty, s, s);
        });
        ctx.globalAlpha = 1;
        y += h;
      }
      if (moving && !done) frame.current = requestAnimationFrame(draw);
    }
    cancelAnimationFrame(frame.current);
    frame.current = requestAnimationFrame(draw);
    return () => cancelAnimationFrame(frame.current);
  }, [found, count, done]);

  return (
    <div className="live-strata">
      <canvas ref={ref} role="img" aria-label={`${count} classes found so far, placed in their layers`} />
    </div>
  );
}
