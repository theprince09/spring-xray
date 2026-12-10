import { useEffect, useMemo, useRef } from 'react';
import dagre from '@dagrejs/dagre';
import { ReactFlow, Background, BackgroundVariant, Controls, Handle, Position, MarkerType, useReactFlow } from '@xyflow/react';
import { readableView, SCROLL_PROPS } from '../viewport.js';

const W = 236;
const ROW = 22;
const HEAD = 46;

const CARDINALITY = {
  ONE_TO_ONE: '1 : 1',
  ONE_TO_MANY: '1 : n',
  MANY_TO_ONE: 'n : 1',
  MANY_TO_MANY: 'n : n',
  EMBEDDED: 'embeds',
  ELEMENT_COLLECTION: 'collection',
};

const KIND_NOTE = {
  MAPPED_SUPERCLASS: 'mapped superclass',
  EMBEDDABLE: 'embeddable',
  DOCUMENT: 'document',
};

function EntityNode({ data }) {
  const e = data.entity;
  return (
    <div className={`entity entity--${e.kind.toLowerCase()}`} style={{ width: W }}>
      <Handle type="target" position={Position.Left} className="handle" isConnectable={false} />
      <header className="entity__head">
        <span className="mono entity__name">{e.name}</span>
        <span className="entity__table">{e.table ?? KIND_NOTE[e.kind] ?? ''}</span>
      </header>
      {data.parent && <p className="entity__extends">extends <span className="mono">{data.parent}</span></p>}
      <ul className="entity__fields">
        {e.fields.map((f) => (
          <li key={f.name} className={f.relation ? 'is-rel' : ''}>
            <span className="mono">
              {f.name}
              {f.required && !f.id && <span className="req" title="Required">*</span>}
            </span>
            <span className="entity__type mono">{f.id ? 'id' : f.column ?? f.type}</span>
          </li>
        ))}
        {e.fields.length === 0 && <li className="muted">no own fields</li>}
      </ul>
      <Handle type="source" position={Position.Right} className="handle" isConnectable={false} />
    </div>
  );
}

const nodeTypes = { entity: EntityNode };

function InitialView({ containerRef, layoutKey }) {
  const rf = useReactFlow();
  useEffect(() => {
    const t = setTimeout(() => readableView(rf, containerRef.current, ['entity']), 30);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [layoutKey]);
  return null;
}

export default function EntitiesView({ data }) {
  const containerRef = useRef(null);
  const { nodes, edges } = useMemo(() => {
    const { entities, relations } = data.entities;
    const g = new dagre.graphlib.Graph();
    g.setGraph({ rankdir: 'LR', nodesep: 40, ranksep: 110, marginx: 20, marginy: 20 });
    g.setDefaultEdgeLabel(() => ({}));
    for (const e of entities) {
      g.setNode(e.id, { width: W, height: HEAD + (e.superEntity ? 20 : 0) + Math.max(1, e.fields.length) * ROW + 10 });
    }

    // Draw each association once: the owning side, or the inverse side when it's the only one.
    const owningPairs = new Set(relations.filter((r) => r.owning).map((r) => [r.from, r.to].sort().join('|')));
    const drawn = relations.filter((r) => r.owning || !owningPairs.has([r.from, r.to].sort().join('|')));
    // Inheritance is shown as a line in each table header instead of edges: a shared BaseEntity
    // would otherwise draw a line from every entity and bury the real associations.
    const names = new Map(entities.map((e) => [e.id, e.name]));

    drawn.forEach((r) => g.setEdge(r.from, r.to));
    dagre.layout(g);

    const nodes = entities.map((e) => {
      const p = g.node(e.id);
      return {
        id: e.id,
        type: 'entity',
        position: { x: p.x - p.width / 2, y: p.y - p.height / 2 },
        data: { entity: e, parent: e.superEntity ? names.get(e.superEntity) ?? e.superEntity : null },
        draggable: true,
      };
    });
    const edges = drawn.map((r, i) => ({
      id: `r${i}`,
      source: r.from,
      target: r.to,
      label: CARDINALITY[r.kind],
      labelStyle: { fontFamily: 'IBM Plex Mono, monospace', fontSize: 11, fill: 'var(--text-2)' },
      labelBgStyle: { fill: 'var(--bg)' },
      labelBgPadding: [4, 2],
      style: { stroke: 'var(--edge)', strokeWidth: 1.3 },
      markerEnd: { type: MarkerType.ArrowClosed, color: '#8f8f88', width: 13, height: 13 },
    }));
    return { nodes, edges };
  }, [data]);

  if (nodes.length === 0) {
    return (
      <div className="empty">
        <h2>No JPA entities found</h2>
        {(data.overview?.stack || []).some((x) => x === 'MyBatis' || x === 'JDBC') ? (
          <p>
            This app talks to its database through {data.overview.stack.includes('MyBatis') ? 'MyBatis mappers' : 'plain JDBC'}, so
            there are no entity annotations to draw tables from. Its data classes are on the Architecture tab under
            Repositories.
          </p>
        ) : (
          <p>No class here is annotated with @Entity, @Document, @MappedSuperclass or @Embeddable.</p>
        )}
      </div>
    );
  }

  return (
    <div ref={containerRef} className="flow">
      <ReactFlow
        nodes={nodes}
        edges={edges}
        nodeTypes={nodeTypes}
        nodesConnectable={false}
        elementsSelectable={false}
        {...SCROLL_PROPS}
        proOptions={{ hideAttribution: true }}
      >
        <InitialView containerRef={containerRef} layoutKey={nodes.length} />
        <Background variant={BackgroundVariant.Dots} gap={24} size={1} color="var(--line-2)" />
        <Controls showInteractive={false} position="bottom-left" fitViewOptions={{ padding: 0.08, duration: 250 }} />
      </ReactFlow>
      <p className="legend legend--hint">Scroll to move, pinch or ⌘ + scroll to zoom. Drag tables to tidy up.</p>
    </div>
  );
}
