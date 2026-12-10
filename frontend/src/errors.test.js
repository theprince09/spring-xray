import { test } from 'node:test';
import assert from 'node:assert/strict';
import { repoInputProblem, describeError } from './errors.js';

test('accepts the ways people paste a repo', () => {
  for (const ok of ['github.com/spring-projects/spring-petclinic', 'https://github.com/a/b', 'https://github.com/a/b.git',
    'https://github.com/a/b/tree/main/src', 'a/b', 'www.github.com/a/b-c.d']) {
    assert.equal(repoInputProblem(ok), null, ok);
  }
});

test('explains what is wrong with other input', () => {
  assert.match(repoInputProblem(''), /Paste/);
  assert.match(repoInputProblem('gitlab.com/a/b'), /Only GitHub/);
  assert.match(repoInputProblem('https://bitbucket.org/a/b'), /Only GitHub/);
  assert.match(repoInputProblem('git@github.com:a/b.git'), /SSH/);
  assert.match(repoInputProblem('spring-petclinic'), /doesn’t look like a repo/);
});

test('every failure offers a next step', () => {
  for (const code of ['REPO_NOT_FOUND', 'REPO_TOO_LARGE', 'NOT_JAVA', 'INVALID_URL', 'GITHUB_UNAVAILABLE', 'RATE_LIMITED',
    'SERVER_BUSY', 'SERVER_UNREACHABLE', 'STREAM_CLOSED', undefined]) {
    const d = describeError({ code, message: 'x' });
    assert.ok(d.title && d.detail, code);
    assert.ok(d.retry || d.edit || d.example, `${code} has an action`);
  }
  assert.equal(describeError({ code: 'NOT_JAVA' }).retry, false, 'retrying a Kotlin repo changes nothing');
  assert.equal(describeError({ code: 'RATE_LIMITED', retryAfter: 42 }).waitSeconds, 42);
});
