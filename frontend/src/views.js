/**
 * Focused views of the graph. Each returns { mode, ids, path, title } where `ids` are the classes to show
 * and `path` (trace only) the caller → callee pairs to animate.
 */

export function endpointKey(e) {
  return `${e.httpMethod} ${e.path} ${e.controllerId}#${e.handler}`;
}

/** The classes a request passes through, and who calls whom along the way. */
export function traceView(endpoint) {
  const steps = endpoint.flow ?? [];
  const ids = new Set(steps.map((s) => s.classId));
  const path = [];
  steps.forEach((s, i) => {
    if (s.depth === 0) return;
    for (let j = i - 1; j >= 0; j--) {
      if (steps[j].depth === s.depth - 1) {
        if (steps[j].classId !== s.classId) path.push([steps[j].classId, s.classId]);
        break;
      }
    }
  });
  return { mode: 'trace', ids, path, key: endpointKey(endpoint), title: `${endpoint.httpMethod} ${endpoint.path}` };
}

/** A class and everything directly connected to it, in either direction. */
export function focusView(graph, id) {
  const ids = new Set([id]);
  for (const e of graph.edges) {
    if (e.from === id) ids.add(e.to);
    if (e.to === id) ids.add(e.from);
  }
  return { mode: 'focus', ids, path: [], subject: id, title: 'Direct connections' };
}

/**
 * Blast radius: everything that could break if `id` changes. Walks edges backwards (who injects, uses,
 * extends, implements or manages it), transitively, then collects the endpoints whose request path or
 * controller lands in that set.
 */
export function impactView(data, id) {
  const incoming = new Map();
  for (const e of data.graph.edges) {
    if (!incoming.has(e.to)) incoming.set(e.to, []);
    incoming.get(e.to).push(e.from);
  }
  const ids = new Set([id]);
  const queue = [id];
  while (queue.length) {
    const cur = queue.shift();
    for (const from of incoming.get(cur) ?? []) {
      if (!ids.has(from)) {
        ids.add(from);
        queue.push(from);
      }
    }
  }
  const endpoints = data.endpoints.filter(
    (e) => ids.has(e.controllerId) || (e.flow ?? []).some((s) => s.classId === id),
  );
  return { mode: 'impact', ids, path: [], subject: id, endpoints, title: 'Blast radius' };
}
