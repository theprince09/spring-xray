import { getNodesBounds } from '@xyflow/react';

/** Below this zoom class names get too small to read, so we'd rather let people scroll. */
export const MIN_READABLE_ZOOM = 0.75;
const PAD = 24;

/**
 * Scrolling moves the canvas (like a page); pinching, or Ctrl/⌘ + scroll, zooms.
 * React Flow's default is scroll-to-zoom, which makes a big graph impossible to browse.
 */
export const SCROLL_PROPS = {
  panOnScroll: true,
  zoomOnScroll: false,
  zoomOnPinch: true,
  zoomActivationKeyCode: ['Meta', 'Control'],
  panOnDrag: true,
  minZoom: 0.15,
  maxZoom: 1.75,
};

/**
 * Fits the whole graph if it stays readable; otherwise shows it at a readable zoom. Either way it starts at the
 * top (where the entry points and controllers are), centred if it's narrow enough, and people scroll to the rest.
 */
export function readableView(rf, el, kinds) {
  if (!el) return;
  const nodes = rf.getNodes().filter((n) => kinds.includes(n.type));
  if (!nodes.length) return;
  const b = getNodesBounds(nodes);
  const w = el.clientWidth;
  const h = el.clientHeight;
  const fit = Math.min((w - PAD * 2) / b.width, (h - PAD * 2) / b.height);
  // Phones show less at once, so start a little further out and let people pinch in.
  const floor = w < 600 ? 0.55 : MIN_READABLE_ZOOM;
  const zoom = Math.min(1, Math.max(floor, fit));
  const x = b.width * zoom + PAD * 2 <= w ? (w - b.width * zoom) / 2 - b.x * zoom : PAD - b.x * zoom;
  const y = PAD - b.y * zoom;
  rf.setViewport({ x, y, zoom }, { duration: 200 });
}
