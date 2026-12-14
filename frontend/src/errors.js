/**
 * Every way a scan can fail, in words people can act on: what happened, and what to do next.
 * The server sends a stable `code`; when it can't be reached at all, the browser gives us nothing,
 * so those cases are named here.
 */

/** Accepts github.com/owner/repo links (with or without https, .git, /tree/branch...) and plain owner/repo. */
const REPO_RE = /^(?:https?:\/\/)?(?:www\.)?(?:github\.com\/)?([A-Za-z0-9-]{1,39})\/([A-Za-z0-9._-]{1,100}?)(?:\.git)?(?:\/.*)?$/;

/** A hint when the text can't be a GitHub repo, or null when it looks fine. */
export function repoInputProblem(text) {
  const v = text.trim();
  if (!v) return 'Paste a GitHub repo link first, like github.com/owner/repo';
  if (/^(git@|ssh:)/.test(v)) return 'Use the web link (github.com/owner/repo), not the SSH address.';
  const host = v.replace(/^https?:\/\//, '').split('/')[0];
  if (host.includes('.') && !/^(www\.)?github\.com$/i.test(host)) {
    return 'Only GitHub repos for now. Paste a github.com/owner/repo link.';
  }
  if (!REPO_RE.test(v)) return 'That doesn’t look like a repo. It should look like github.com/owner/repo';
  return null;
}

/** How a failure is shown: title, explanation, and which next steps make sense. */
export function describeError(err) {
  const code = err?.code;
  const detail = err?.message || '';
  switch (code) {
    case 'REPO_NOT_FOUND':
      return {
        title: 'Repo not found',
        detail,
        hint: 'Open the link in your browser: if GitHub asks you to sign in, the repo is private. Company code should stay off public tools anyway.',
        retry: false, edit: true, example: true,
      };
    case 'REPO_TOO_LARGE':
      return {
        title: 'This repo is too big to scan here',
        detail,
        hint: 'Very large repos and monorepos need more memory than the free server has. Try one of its smaller services as a separate repo.',
        retry: false, edit: true, example: true,
      };
    case 'NOT_JAVA':
      return { title: 'Not a Java project', detail, retry: false, edit: true, example: true };
    case 'INVALID_URL':
    case 'BAD_REQUEST':
      return { title: 'That link doesn’t look like a GitHub repo', detail, retry: false, edit: true, example: true };
    case 'GITHUB_UNAVAILABLE':
      return {
        title: 'GitHub didn’t answer',
        detail: 'GitHub is slow, down, or limiting how often we can download right now. Nothing is wrong with the repo.',
        hint: 'Try again in a minute. Repos scanned before open instantly from the saved copy.',
        retry: true, edit: false, example: true,
      };
    case 'RATE_LIMITED':
      return {
        title: 'Too many scans in a row',
        detail,
        hint: 'Limits keep the free server fair for everyone.',
        retry: true, waitSeconds: err.retryAfter || 60, edit: false, example: true,
      };
    case 'SERVER_BUSY':
      return {
        title: 'The server is busy',
        detail: 'It is scanning other repos at the moment. Retrying on its own in a few seconds.',
        retry: true, waitSeconds: 10, auto: true, edit: false, example: false,
      };
    case 'SERVER_UNREACHABLE':
      return {
        title: 'Can’t reach the server',
        detail: typeof navigator !== 'undefined' && navigator.onLine === false
          ? 'You seem to be offline. Check your connection.'
          : 'The analysis server didn’t answer. It may be restarting.',
        hint: 'The sample app works offline.',
        retry: true, edit: false, example: true,
      };
    case 'STREAM_CLOSED':
      return {
        title: 'The connection dropped',
        detail: 'The scan stopped before it finished, usually because the network changed or the server restarted.',
        retry: true, edit: false, example: false,
      };
    default:
      return {
        title: 'Something went wrong',
        detail: detail || 'The scan failed unexpectedly.',
        hint: 'Try again. If it keeps happening, open an issue on GitHub with the repo link.',
        retry: true, edit: true, example: true,
      };
  }
}
