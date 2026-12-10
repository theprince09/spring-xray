import { useEffect, useRef } from 'react';

const MAC = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform || navigator.userAgent);
const MOD = MAC ? '⌘' : 'Ctrl';

export const SHORTCUTS = [
  ['Search', [
    [[`${MOD} K`, '/'], 'Find a class, package or endpoint'],
    [['↑', '↓', 'Enter'], 'Move through results and open one', ' '],
  ]],
  ['Views', [
    [['1 … 6'], 'Overview, Architecture, Endpoints, Database, Health, Security'],
    [['←', '→'], 'Previous or next tab, when a tab has focus', ' '],
  ]],
  ['Map', [
    [['Tab'], 'Move between classes'],
    [['Enter'], 'Open the focused class or package'],
    [['Esc'], 'Close the class panel, then leave a trace or focus view'],
    [[`${MOD} + scroll`], 'Zoom; plain scroll moves the map'],
  ]],
  ['Anywhere', [
    [['?'], 'Show this list'],
  ]],
];

/** "?" opens this: every keyboard shortcut, in one place. */
export default function ShortcutSheet({ onClose }) {
  const closeRef = useRef(null);
  const before = useRef(document.activeElement);
  useEffect(() => {
    closeRef.current?.focus();
    const back = before.current;
    return () => back?.focus?.();
  }, []);

  function onKeyDown(e) {
    if (e.key === 'Escape' || e.key === '?') {
      e.preventDefault();
      e.stopPropagation();
      onClose();
    }
    // Keep Tab inside the dialog: it has a single button.
    if (e.key === 'Tab') {
      e.preventDefault();
      closeRef.current?.focus();
    }
  }

  return (
    <div className="palette-backdrop" onMouseDown={onClose}>
      <div
        className="sheet"
        role="dialog"
        aria-modal="true"
        aria-labelledby="sheet-title"
        onMouseDown={(e) => e.stopPropagation()}
        onKeyDown={onKeyDown}
      >
        <div className="sheet__head">
          <h2 id="sheet-title">Keyboard shortcuts</h2>
          <button ref={closeRef} className="btn-quiet" onClick={onClose}>Close</button>
        </div>
        {SHORTCUTS.map(([group, rows]) => (
          <section key={group}>
            <h3>{group}</h3>
            <dl>
              {rows.map(([keys, what, sep = ' or ']) => (
                <div key={what}>
                  <dt>{keys.map((k, i) => <span key={k}>{i > 0 && sep}<kbd>{k}</kbd></span>)}</dt>
                  <dd>{what}</dd>
                </div>
              ))}
            </dl>
          </section>
        ))}
      </div>
    </div>
  );
}
