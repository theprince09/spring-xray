import { useEffect, useRef, useState } from 'react';

const ITEMS = [
  ['markdown', 'Markdown report', 'One .md file: diagram, endpoints, findings and score. GitHub shows the diagram.'],
  ['mermaid', 'Mermaid diagram', 'The architecture as a .mmd file for READMEs, Notion and docs.'],
  ['copyMermaid', 'Copy Mermaid', 'Same diagram, straight to the clipboard.'],
  ['png', 'Graph as PNG', 'The whole architecture picture, not just the visible part.'],
  ['print', 'Print or save as PDF', 'A clean report page for your browser’s print dialog.'],
];

export default function ExportMenu({ onExport }) {
  const [open, setOpen] = useState(false);
  const [state, setState] = useState({ busy: null, done: null, error: '' });
  const ref = useRef(null);

  useEffect(() => {
    if (!open) return undefined;
    const onDown = (e) => {
      if (ref.current && !ref.current.contains(e.target)) setOpen(false);
    };
    const onKey = (e) => {
      if (e.key === 'Escape') {
        e.stopPropagation();
        setOpen(false);
      }
    };
    document.addEventListener('mousedown', onDown);
    document.addEventListener('keydown', onKey, true);
    return () => {
      document.removeEventListener('mousedown', onDown);
      document.removeEventListener('keydown', onKey, true);
    };
  }, [open]);

  async function pick(kind) {
    setState({ busy: kind, done: null, error: '' });
    try {
      await onExport(kind);
      setState({ busy: null, done: kind, error: '' });
      setTimeout(() => setState((s) => (s.done === kind ? { ...s, done: null } : s)), 1800);
      if (kind !== 'copyMermaid') setOpen(false);
    } catch (e) {
      setState({ busy: null, done: null, error: e.message || 'Export failed.' });
    }
  }

  return (
    <div className="export" ref={ref}>
      <button className="btn-quiet" aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen((o) => !o)}>
        Export
      </button>
      {open && (
        <div className="export__menu" role="menu" aria-label="Export">
          {ITEMS.map(([kind, label, help]) => (
            <button key={kind} role="menuitem" className="export__item" onClick={() => pick(kind)} disabled={!!state.busy}>
              <span className="export__label">
                {state.busy === kind ? 'Working…' : state.done === kind ? (kind === 'copyMermaid' ? 'Copied' : 'Done') : label}
              </span>
              <span className="export__help">{help}</span>
            </button>
          ))}
          {state.error && <p className="error export__error" role="alert">{state.error}</p>}
        </div>
      )}
    </div>
  );
}
