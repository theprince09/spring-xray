/** Renders the model's answer: prose paragraphs and ```fenced``` code. Text only, never HTML. */
export default function AiAnswer({ text }) {
  const parts = text.split(/```[a-zA-Z]*\n?/);
  return (
    <div className="ai-answer">
      {parts.map((part, i) =>
        i % 2 === 1 ? (
          <pre key={i} className="code" tabIndex={0}>
            <code>{part.replace(/\n$/, '')}</code>
          </pre>
        ) : (
          part
            .split(/\n{2,}/)
            .map((p) => p.trim())
            .filter(Boolean)
            .map((p, j) => <p key={`${i}-${j}`}>{p.replace(/\*\*(.+?)\*\*/g, '$1').replace(/`([^`]+)`/g, '$1')}</p>)
        ),
      )}
    </div>
  );
}
