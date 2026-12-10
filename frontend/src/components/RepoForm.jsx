import { useState } from 'react';
import { repoInputProblem } from '../errors.js';

export default function RepoForm({ onSubmit, initial = '', large = false, autoFocus = false, busy = false }) {
  const [value, setValue] = useState(initial);
  const [hint, setHint] = useState('');

  function submit(e) {
    e.preventDefault();
    const v = value.trim();
    const problem = repoInputProblem(v);
    if (problem) {
      setHint(problem);
      return;
    }
    setHint('');
    onSubmit(v);
  }

  return (
    <form className={`repo-form ${large ? 'repo-form--large' : ''}`} onSubmit={submit} noValidate>
      <label htmlFor={large ? 'repo-large' : 'repo'} className="sr-only">
        GitHub repo link
      </label>
      <span className="repo-form__field">
      <span className="repo-form__prompt" aria-hidden="true">&gt;</span>
      <input
        id={large ? 'repo-large' : 'repo'}
        className="mono"
        value={value}
        onChange={(e) => {
          setValue(e.target.value);
          if (hint) setHint('');
        }}
        placeholder="github.com/spring-projects/spring-petclinic"
        autoComplete="off"
        spellCheck="false"
        autoFocus={autoFocus}
        aria-invalid={Boolean(hint)}
        aria-describedby={hint ? 'repo-hint' : undefined}
      />
      </span>
      <button type="submit" className="btn-primary" disabled={busy}>
        {busy ? 'Scanning' : 'Scan'}
      </button>
      {hint && (
        <p id="repo-hint" className="repo-form__hint" role="alert">
          {hint}
        </p>
      )}
    </form>
  );
}
