import { useEffect, useMemo, useRef, useState } from 'react';
import { KIND_LABEL } from '../model.js';
import MethodTag from './MethodTag.jsx';

/** ⌘K or /: jump to any class, package or endpoint by typing part of its name. */
export default function CommandPalette({ data, onClose, onPickClass, onPickEndpoint, onPickPackage }) {
  const [q, setQ] = useState('');
  const [active, setActive] = useState(0);
  const inputRef = useRef(null);
  const listRef = useRef(null);

  useEffect(() => inputRef.current?.focus(), []);

  const results = useMemo(() => {
    const needle = q.trim().toLowerCase();
    const score = (text) => {
      const t = text.toLowerCase();
      if (!needle) return 1;
      if (t.startsWith(needle)) return 3;
      if (t.includes(needle)) return 2;
      return 0;
    };
    const classes = data.graph.nodes
      .map((n) => ({ type: 'class', item: n, s: score(n.name) || (score(n.packageName) ? 1 : 0) }))
      .filter((r) => r.s > 0);
    const endpoints = data.endpoints
      .map((e) => ({ type: 'endpoint', item: e, s: Math.max(score(e.path), score(`${e.httpMethod} ${e.path}`), score(e.handler)) }))
      .filter((r) => r.s > 0);
    // Packages, for big repos: jump to one and see its classes together on the map.
    const pkgs = new Map();
    for (const n of data.graph.nodes) pkgs.set(n.packageName, (pkgs.get(n.packageName) || 0) + 1);
    const packages = !needle || !onPickPackage ? [] : [...pkgs]
      .filter(([p, c]) => c > 1 && p)
      // "content.comment" reads as a package, so packages win when the query has a dot.
      .map(([p, c]) => ({
        type: 'package',
        item: { name: p, count: c },
        s: needle.includes('.') ? (score(p) ? 4 : 0) : score(p.split('.').pop()) || (score(p) ? 1 : 0),
      }))
      .filter((r) => r.s > 0);
    return [...classes, ...packages, ...endpoints].sort((a, b) => b.s - a.s).slice(0, 40);
  }, [data, q, onPickPackage]);

  useEffect(() => setActive(0), [q]);
  useEffect(() => {
    listRef.current?.querySelector('[aria-selected="true"]')?.scrollIntoView({ block: 'nearest' });
  }, [active]);

  function pick(r) {
    if (!r) return;
    if (r.type === 'class') onPickClass(r.item.id);
    else if (r.type === 'package') onPickPackage(r.item.name);
    else onPickEndpoint(r.item);
    onClose();
  }

  function onKey(e) {
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setActive((a) => Math.min(results.length - 1, a + 1));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActive((a) => Math.max(0, a - 1));
    } else if (e.key === 'Enter') {
      e.preventDefault();
      pick(results[active]);
    } else if (e.key === 'Escape') {
      onClose();
    }
  }

  return (
    <div className="palette-backdrop" onMouseDown={onClose}>
      <div className="palette" role="dialog" aria-modal="true" aria-label="Search classes, packages and endpoints" onMouseDown={(e) => e.stopPropagation()}>
        <input
          ref={inputRef}
          value={q}
          onChange={(e) => setQ(e.target.value)}
          onKeyDown={onKey}
          placeholder="Search classes, packages and endpoints"
          aria-controls="palette-list"
          aria-activedescendant={results[active] ? `pal-${active}` : undefined}
        />
        <ul id="palette-list" ref={listRef} role="listbox">
          {results.map((r, i) => (
            <li
              key={i}
              id={`pal-${i}`}
              role="option"
              aria-selected={i === active}
              onMouseEnter={() => setActive(i)}
              onClick={() => pick(r)}
            >
              {r.type === 'class' ? (
                <>
                  <span className="mono palette__name">{r.item.name}</span>
                  <span className="palette__meta">{KIND_LABEL[r.item.kind]}</span>
                </>
              ) : r.type === 'package' ? (
                <>
                  <span className="mono palette__name">{r.item.name}</span>
                  <span className="palette__meta">package, {r.item.count} classes</span>
                </>
              ) : (
                <>
                  <MethodTag method={r.item.httpMethod} />
                  <span className="mono palette__name">{r.item.path}</span>
                  <span className="palette__meta">trace request</span>
                </>
              )}
            </li>
          ))}
          {results.length === 0 && <li className="palette__empty">Nothing matches “{q}”.</li>}
        </ul>
        <p className="palette__hint">↑ ↓ to move, Enter to open, Esc to close</p>
      </div>
    </div>
  );
}
