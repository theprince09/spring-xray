import { memo, useEffect, useMemo, useRef, useState } from 'react';
import { ReactFlow, Background, BackgroundVariant, Controls, Handle, Position, MarkerType, useReactFlow, useViewportStore } from '@xyflow/react';
import { layoutStrata, NODE_W, NODE_H } from '../strataLayout.js';
import { bandOf, shortPackage } from '../model.js';
import { defaultGrouped, groupGraph } from '../grouping.js';
import { readableView, SCROLL_PROPS } from '../viewport.js';

const ClassNode = memo(function ClassNode({ data }) {
  const { node, state } = data;
  return (
    <div
      className={`class-node class-node--${state}${node.inferred ? ' class-node--inferred' : ''}`}
      style={{ width: NODE_W, height: NODE_H }}
      title={node.inferred ? `${node.id} (layer guessed from its name)` : node.id}
    >
      <Handle type="target" position={Position.Top} className="handle" isConnectable={false} />
      {data.worst && (
        <span className={`mark mark--${data.worst.toLowerCase()}`} title={`${data.findings} finding${data.findings > 1 ? 's' : ''}`} />
      )}
      <span className="class-node__name">{node.name}</span>
      <span className="class-node__pkg">{shortPackage(node.packageName)}</span>
      <Handle type="source" position={Position.Bottom} className="handle" isConnectable={false} />
    </div>
  );
});

function BandNode({ data }) {
  const { controls } = data;
  return (
    <div className="band" style={{ width: data.width, height: data.height }}>
      <span className="band__head">
        <span className="band__label">{data.label}</span>
        <span className="band__count">{data.count}</span>
        {controls && (
          <span className="band__controls nopan">
            {controls.canGroup && (
              <button type="button" onClick={(e) => { e.stopPropagation(); controls.toggleGroup(); }}>
                {controls.grouped ? 'Show every class' : 'Group by package'}
              </button>
            )}
            <button type="button" onClick={(e) => { e.stopPropagation(); controls.toggleCollapse(); }}>
              {controls.collapsed ? 'Expand' : 'Collapse'}
            </button>
          </span>
        )}
      </span>
    </div>
  );
}

/** A package (or a whole layer) drawn as one box. Clicking opens it. */
const GroupNode = memo(function GroupNode({ data }) {
  const { node } = data;
  const whole = node.group === 'band';
  return (
    <div
      className={`grp-node grp-node--${data.state}`}
      style={{ width: NODE_W, height: NODE_H }}
      title={whole ? `Expand this layer (${node.count} classes)` : `${node.fullPackage}: open to see its ${node.count} classes`}
    >
      <Handle type="target" position={Position.Top} className="handle" isConnectable={false} />
      {data.worst && <span className={`mark mark--${data.worst.toLowerCase()}`} title={`${data.findings} findings inside`} />}
      <span className="grp-node__name">{whole ? `${node.count} classes` : node.name}</span>
      <span className="grp-node__count">
        {whole ? `in ${node.packages} package${node.packages === 1 ? '' : 's'}, click to expand` : `${node.count} classes, click to open`}
      </span>
      <Handle type="source" position={Position.Bottom} className="handle" isConnectable={false} />
    </div>
  );
});

const nodeTypes = { cls: ClassNode, band: BandNode, grp: GroupNode };

// Strokes follow the theme through CSS variables. Arrow markers are drawn with a fill attribute, which can't
// read var(), so they use a mid grey (and a mid green for a traced path) that reads on light and dark.
const EDGE_STYLE = {
  INJECTS: { stroke: 'var(--edge)', strokeWidth: 1.2, marker: '#8f8f88' },
  MANAGES: { stroke: 'var(--edge)', strokeWidth: 1.2, strokeDasharray: '5 4', marker: '#8f8f88' },
  IMPLEMENTS: { stroke: 'var(--edge-2)', strokeWidth: 1, strokeDasharray: '2 4', marker: '#8f8f88' },
  EXTENDS: { stroke: 'var(--edge-2)', strokeWidth: 1, strokeDasharray: '2 4', marker: '#8f8f88' },
  USES: { stroke: 'var(--edge)', strokeWidth: 1.1, marker: '#8f8f88' },
  FLOW: { stroke: 'var(--accent)', strokeWidth: 2, marker: '#5f9a3c' },
};

/**
 * Keeps the view useful: a readable starting view whenever the layout changes, and when a class is
 * selected, its neighbourhood brought into the part of the canvas the side panel doesn't cover.
 */
/**
 * Lets the Export menu render the whole graph (not just what's on screen) to a PNG.
 * The capture uses its own transform, so the user's pan and zoom are left alone.
 */
function PngExporter({ exportRef, setCapturing }) {
  const { getViewport } = useReactFlow();
  useEffect(() => {
    if (!exportRef) return undefined;
    exportRef.current = async () => {
      const { toPng } = await import('html-to-image');
      // Off-screen nodes aren't in the DOM on big maps; draw them all for the picture, then go back.
      setCapturing(true);
      await new Promise((r) => setTimeout(r, 120));
      try {
        return await capture(toPng);
      } finally {
        setCapturing(false);
      }
    };
    const capture = async (toPng) => {
      const el = document.querySelector('.canvas .react-flow__viewport');
      const root = el?.closest('.react-flow');
      const nodeEls = el ? [...el.querySelectorAll('.react-flow__node')] : [];
      if (!el || !root || nodeEls.length === 0) throw new Error('Nothing to export yet.');
      // Measure what is really drawn (bands included), in graph coordinates.
      const { x: tx, y: ty, zoom } = getViewport();
      const origin = root.getBoundingClientRect();
      let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
      for (const n of nodeEls) {
        const r = n.getBoundingClientRect();
        if (r.width === 0 && r.height === 0) continue;
        minX = Math.min(minX, (r.left - origin.left - tx) / zoom);
        minY = Math.min(minY, (r.top - origin.top - ty) / zoom);
        maxX = Math.max(maxX, (r.right - origin.left - tx) / zoom);
        maxY = Math.max(maxY, (r.bottom - origin.top - ty) / zoom);
      }
      const pad = 32;
      const width = Math.ceil(maxX - minX + pad * 2);
      const height = Math.ceil(maxY - minY + pad * 2);
      // Browsers cap canvas size; keep the longest side under ~8000 px.
      const pixelRatio = Math.max(0.5, Math.min(2, 8000 / Math.max(width, height)));
      return toPng(el, {
        backgroundColor: getComputedStyle(document.documentElement).getPropertyValue('--bg').trim() || '#f6f6f4',
        width,
        height,
        pixelRatio,
        style: { width: `${width}px`, height: `${height}px`, transform: `translate(${pad - minX}px, ${pad - minY}px) scale(1)` },
      });
    };
    return () => {
      exportRef.current = null;
    };
  }, [exportRef, getViewport, setCapturing]);
  return null;
}

function ViewportManager({ layoutKey, selectedId, related, containerRef, preview, focus }) {
  const rf = useReactFlow();

  useEffect(() => {
    const t = setTimeout(
      () => (preview ? rf.fitView({ padding: 0.04 }) : readableView(rf, containerRef.current, ['band', 'cls'])),
      30,
    );
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [layoutKey]);

  useEffect(() => {
    if (!selectedId || !related) return undefined;
    // Wait for the panel to take its column and React Flow to notice the narrower canvas.
    const t = setTimeout(() => {
      rf.fitView({
        nodes: [...related].map((id) => ({ id })),
        padding: 0.25,
        minZoom: 0.45,
        maxZoom: 1,
        duration: 350,
      });
    }, 90);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedId]);

  // After a package or layer opens, bring its classes into view at a readable zoom.
  useEffect(() => {
    if (!focus?.ids?.length || selectedId) return undefined;
    const t = setTimeout(() => {
      rf.fitView({ nodes: focus.ids.map((id) => ({ id })), padding: 0.2, minZoom: 0.5, maxZoom: 1, duration: 300 });
    }, 60);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [focus?.key]);

  return null;
}

const RANK = { HIGH: 0, MEDIUM: 1, LOW: 2 };

/** Below this zoom names can't be read anyway, so nodes drop their text and arrows: far cheaper to draw. */
const FAR_ZOOM = 0.45;

/** Puts "flow--far" on the canvas while zoomed out. Re-renders only when the zoom crosses the threshold. */
function DetailLevel({ containerRef }) {
  const far = useViewportStore((s) => s.transform[2] < FAR_ZOOM);
  useEffect(() => {
    containerRef.current?.classList.toggle('flow--far', far);
  }, [far, containerRef]);
  return null;
}

/** A still picture: no pan, zoom or scroll capture, so the page around it scrolls normally. */
const PREVIEW_PROPS = {
  panOnDrag: false, panOnScroll: false, zoomOnScroll: false, zoomOnPinch: false, zoomOnDoubleClick: false,
  preventScrolling: false, nodesFocusable: false, minZoom: 0.05,
};

export default function StrataGraph({ graph, selectedId, onSelect, showOther, showInheritance, smells = [], view = null, exportRef = null, preview = false, packageFocus = null }) {
  const findings = useMemo(() => {
    const m = new Map();
    for (const s of smells) {
      const cur = m.get(s.classId) ?? { worst: s.severity, count: 0 };
      cur.count += 1;
      if (RANK[s.severity] < RANK[cur.worst]) cur.worst = s.severity;
      m.set(s.classId, cur);
    }
    return m;
  }, [smells]);

  // A focused view (trace, impact, focus) shows only its own classes, whatever the toggles say.
  const scopedNodes = useMemo(() => {
    if (view) return graph.nodes.filter((n) => view.ids.has(n.id));
    return showOther ? graph.nodes : graph.nodes.filter((n) => n.kind !== 'OTHER');
  }, [graph, view, showOther]);

  const scopedEdges = useMemo(() => {
    if (view?.mode === 'trace') {
      return view.path.map(([from, to]) => ({ from, to, type: 'FLOW' }));
    }
    if (view) {
      return graph.edges.filter((e) => view.ids.has(e.from) && view.ids.has(e.to));
    }
    return graph.edges.filter((e) => showInheritance || (e.type !== 'EXTENDS' && e.type !== 'IMPLEMENTS'));
  }, [graph, showInheritance, view]);

  // Big layers open grouped by package. People can group, ungroup, collapse and open packages;
  // their choices hold until the graph or the "DTOs and helpers" toggle changes.
  const groupKey = `${graph.nodes.length}-${graph.edges.length}-${showOther}`;
  const [prefs, setPrefs] = useState(null);
  const current = prefs?.key === groupKey && !preview
    ? prefs
    : { key: groupKey, grouped: preview ? new Set() : defaultGrouped(scopedNodes), collapsed: new Set(), open: new Set() };
  const [focus, setFocus] = useState(null);
  const [capturing, setCapturing] = useState(false);
  const update = (fn) => setPrefs(() => {
    const next = { key: groupKey, grouped: new Set(current.grouped), collapsed: new Set(current.collapsed), open: new Set(current.open) };
    fn(next);
    return next;
  });

  const grouping = useMemo(
    () => (view ? null : groupGraph(scopedNodes, scopedEdges, current)),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [scopedNodes, scopedEdges, view, current.key, current.grouped, current.collapsed, current.open],
  );
  const drawnNodes = grouping ? grouping.nodes : scopedNodes;
  const visibleEdges = grouping ? grouping.edges : scopedEdges;

  // A class picked elsewhere (search, an endpoint, a finding) that sits inside a closed package: open it.
  useEffect(() => {
    if (!selectedId || !grouping) return;
    const gid = grouping.memberOf.get(selectedId);
    if (!gid) return;
    const node = graph.nodes.find((n) => n.id === selectedId);
    const band = bandOf(node?.kind)?.id;
    update((p) => {
      p.collapsed.delete(band);
      p.open.add(`pkg:${band}:${node.packageName}`);
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedId, grouping]);

  // A package picked in the search: open it wherever it is grouped, then zoom to its classes.
  const handledFocus = useRef(null);
  useEffect(() => {
    if (!packageFocus || view || handledFocus.current === packageFocus.key) return;
    const members = scopedNodes.filter((n) => n.packageName === packageFocus.pkg);
    if (!members.length) return;
    handledFocus.current = packageFocus.key;
    update((p) => {
      for (const m of members) {
        const band = bandOf(m.kind)?.id;
        p.collapsed.delete(band);
        p.open.add(`pkg:${band}:${packageFocus.pkg}`);
      }
    });
    setFocus({ key: `pkgfocus-${packageFocus.key}`, ids: members.map((m) => m.id) });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [packageFocus?.key, scopedNodes]);

  const openGroup = (n) => {
    const band = bandOf(n.kind)?.id;
    if (n.group === 'band') {
      update((p) => p.collapsed.delete(band));
    } else {
      update((p) => p.open.add(n.id));
    }
    setFocus({ key: `${n.id}-${Date.now()}`, ids: n.group === 'band' ? [] : n.members });
  };

  const { placed, bands } = useMemo(
    () => layoutStrata(drawnNodes, visibleEdges, { showOther: showOther || Boolean(view), plain: graph.mode === 'PLAIN_JAVA' }),
    [drawnNodes, visibleEdges, showOther, view, graph.mode],
  );

  // Classes per layer before grouping, for the band counts and the "Group by package" button.
  const bandInfo = useMemo(() => {
    const m = new Map();
    for (const n of scopedNodes) {
      const b = bandOf(n.kind)?.id;
      if (!m.has(b)) m.set(b, { count: 0, pkgs: new Set() });
      m.get(b).count += 1;
      m.get(b).pkgs.add(n.packageName);
    }
    return m;
  }, [scopedNodes]);

  const visibleIds = useMemo(() => new Set(placed.map((p) => p.node.id)), [placed]);

  // Inside a trace or blast-radius view every class shown matters, so nothing gets dimmed.
  const related = useMemo(() => {
    if (!selectedId || view?.mode === 'trace' || view?.mode === 'impact') return null;
    const s = new Set([selectedId]);
    for (const e of visibleEdges) {
      if (e.from === selectedId) s.add(e.to);
      if (e.to === selectedId) s.add(e.from);
    }
    return s;
  }, [selectedId, visibleEdges, view]);

  const nodes = useMemo(() => {
    const bandNodes = bands.map((b) => ({
      id: `band-${b.id}`,
      type: 'band',
      position: { x: 0, y: b.y },
      data: {
        ...b,
        count: bandInfo.get(b.id)?.count ?? b.count,
        controls: preview || view ? null : {
          canGroup: (bandInfo.get(b.id)?.pkgs.size ?? 0) > 1 && (bandInfo.get(b.id)?.count ?? 0) > 12 && !current.collapsed.has(b.id),
          grouped: current.grouped.has(b.id),
          collapsed: current.collapsed.has(b.id),
          toggleGroup: () => update((p) => {
            if (p.grouped.has(b.id)) p.grouped.delete(b.id);
            else p.grouped.add(b.id);
            [...p.open].filter((id) => id.startsWith(`pkg:${b.id}:`)).forEach((id) => p.open.delete(id));
          }),
          toggleCollapse: () => update((p) => {
            if (p.collapsed.has(b.id)) p.collapsed.delete(b.id);
            else p.collapsed.add(b.id);
          }),
        },
      },
      draggable: false,
      selectable: false,
      focusable: false,
      zIndex: -1,
    }));
    const classNodes = placed.map(({ node, x, y }) => {
      let worst = findings.get(node.id)?.worst;
      let count = findings.get(node.id)?.count ?? 0;
      if (node.group) {
        for (const id of node.members) {
          const f = findings.get(id);
          if (!f) continue;
          count += f.count;
          if (!worst || RANK[f.worst] < RANK[worst]) worst = f.worst;
        }
      }
      return {
        id: node.id,
        type: node.group ? 'grp' : 'cls',
        position: { x, y },
        // The landing page's sample map assembles layer by layer, top to bottom (see .flow--assemble).
        ...(preview ? { style: { '--d': `${Math.round(y * 0.9 + x * 0.12)}ms` } } : {}),
        data: {
          node,
          state: node.id === selectedId ? 'selected' : !related ? 'idle' : related.has(node.id) ? 'related' : 'dim',
          worst,
          findings: count,
        },
        draggable: false,
        ariaLabel: node.group
          ? `${node.group === 'band' ? 'Collapsed layer' : `Package ${node.fullPackage}`}, ${node.count} classes`
          : `${node.name}, ${node.kind.toLowerCase()}`,
      };
    });
    return [...bandNodes, ...classNodes];
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [bands, placed, related, selectedId, findings, bandInfo, current.key, current.grouped, current.collapsed, current.open, view, preview]);

  const edges = useMemo(
    () =>
      visibleEdges
        .filter((e) => visibleIds.has(e.from) && visibleIds.has(e.to))
        .map((e, i) => {
          const active = related && (e.from === selectedId || e.to === selectedId);
          const { marker, ...style } = EDGE_STYLE[e.type];
          style.marker = marker;
          return {
            id: `e${i}`,
            source: e.from,
            target: e.to,
            type: 'default', // bezier: reads better than orthogonal routes across stacked bands
            // stroke-opacity, not opacity: opacity on an SVG path gives each edge its own compositing layer,
            // which made panning a 1,000-class map drop to ~20 fps.
            style: {
              stroke: style.stroke,
              strokeDasharray: style.strokeDasharray,
              strokeOpacity: e.type === 'FLOW' ? 1 : related ? (active ? 1 : 0.08) : 0.75,
              strokeWidth: (active ? style.strokeWidth + 0.9 : style.strokeWidth) + Math.min(2, ((e.count || 1) - 1) * 0.25),
            },
            // A faded edge keeps no arrowhead: markers can't fade with it.
            markerEnd: related && !active && e.type !== 'FLOW'
              ? undefined
              : { type: MarkerType.ArrowClosed, width: 13, height: 13, color: style.marker },
            animated: e.type === 'FLOW',
            interactionWidth: 0, // edges aren't clickable; skipping the wide invisible hit path saves paint
            zIndex: active || e.type === 'FLOW' ? 5 : 0,
          };
        }),
    [visibleEdges, visibleIds, related, selectedId],
  );

  const containerRef = useRef(null);
  const [assemble, setAssemble] = useState(false);
  useEffect(() => {
    if (!preview || window.matchMedia('(prefers-reduced-motion: reduce)').matches) return undefined;
    const el = containerRef.current;
    if (!el) return undefined;
    el.classList.add('flow--waiting');
    const io = new IntersectionObserver(([e]) => {
      if (e.isIntersecting) {
        setAssemble(true);
        io.disconnect();
      }
    }, { threshold: 0.35 });
    io.observe(el);
    return () => io.disconnect();
  }, [preview]);
  const layoutKey = `${graph.nodes.length}-${graph.edges.length}-${showOther}-${showInheritance}-${graph.mode}-${view?.mode ?? ''}-${view?.key ?? view?.subject ?? ''}`;

  return (
    <div
      ref={containerRef}
      className={`flow${capturing ? ' flow--capturing' : ''}${assemble ? ' flow--assemble' : ''}`}
      onKeyDown={(e) => {
        // Enter or Space on a focused box does what a click does.
        if (preview || (e.key !== 'Enter' && e.key !== ' ')) return;
        const el = document.activeElement?.closest?.('.react-flow__node');
        const n = el && nodes.find((x) => x.id === el.dataset.id);
        if (!n || n.type === 'band') return;
        e.preventDefault();
        if (n.type === 'grp') openGroup(n.data.node);
        else onSelect(n.id === selectedId ? null : n.id);
      }}
    >
      <ReactFlow
        nodes={nodes}
        edges={edges}
        nodeTypes={nodeTypes}
        onNodeClick={(_, n) => {
          if (n.type === 'grp') openGroup(n.data.node);
          else if (n.type === 'cls') onSelect(n.id === selectedId ? null : n.id);
        }}
        onPaneClick={() => onSelect(null)}
        nodesConnectable={false}
        elementsSelectable={false}
        {...(preview ? PREVIEW_PROPS : SCROLL_PROPS)}
        onlyRenderVisibleElements={!preview && !capturing && nodes.length > 300}
        nodesDraggable={false}
        nodesFocusable={!preview}
        edgesFocusable={false}
        proOptions={{ hideAttribution: true }}
      >
        {!preview && <DetailLevel containerRef={containerRef} />}
        <ViewportManager layoutKey={layoutKey} selectedId={selectedId} related={related} containerRef={containerRef} preview={preview} focus={focus} />
        <PngExporter exportRef={exportRef} setCapturing={setCapturing} />
        {!preview && <Background variant={BackgroundVariant.Dots} gap={24} size={1} color="var(--line-2)" />}
        {!preview && <Controls showInteractive={false} position="bottom-left" fitViewOptions={{ padding: 0.06, duration: 250 }} />}
      </ReactFlow>
    </div>
  );
}
