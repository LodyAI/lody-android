import test from 'node:test';
import assert from 'node:assert/strict';
import { createDispatcher } from '../src/dispatch.mjs';
import { withDiffScopeAndPage, withPageOptions } from '../src/diff-commands.mjs';

test('withPageOptions ignores AbortSignal and invalid values while clamping limit', () => {
  const signal = new AbortController().signal;
  assert.deepEqual(withPageOptions({ sessionId: 's' }, signal), { sessionId: 's' });
  assert.deepEqual(withPageOptions({ sessionId: 's' }, { cursor: '  c1  ', limit: 256 }), {
    sessionId: 's',
    cursor: 'c1',
    limit: 128,
  });
  assert.deepEqual(withPageOptions({ sessionId: 's' }, { cursor: '   ', limit: 0 }), {
    sessionId: 's',
  });
  assert.deepEqual(
    withPageOptions({ sessionId: 's', path: 'a.kt' }, { cursor: 'c2', limit: 64 }, { allowLimit: false }),
    { sessionId: 's', path: 'a.kt', cursor: 'c2' },
  );
});

test('withDiffScopeAndPage preserves legacy branch/uncommitted args and appends paging options', async () => {
  const replies = [];
  const dispatch = createDispatcher({}, (reply) => replies.push(reply), {
    workspaceChanges: (sessionId, scopeOrOptions, maybeOptions) =>
      withDiffScopeAndPage({ sessionId }, scopeOrOptions, maybeOptions),
    fileDiff: (sessionId, path, scopeOrOptions, maybeOptions) =>
      withDiffScopeAndPage({ sessionId, path }, scopeOrOptions, maybeOptions, { allowLimit: false }),
    listDir: (sessionId, relativePath, options) =>
      withPageOptions({ sessionId, relativePath }, options),
    turnDiff: (sessionId, entryId, path, options) =>
      withPageOptions({ sessionId, entryId, path }, options, { allowLimit: false }),
  });

  await dispatch({ id: '1', method: 'workspaceChanges', args: ['s'] });
  await dispatch({ id: '2', method: 'workspaceChanges', args: ['s', { limit: 64 }] });
  await dispatch({ id: '3', method: 'workspaceChanges', args: ['s', 'uncommitted', { cursor: 'c1', limit: 64 }] });
  await dispatch({ id: '4', method: 'fileDiff', args: ['s', 'a.kt', 'uncommitted', { cursor: 'd1', limit: 64 }] });
  await dispatch({ id: '5', method: 'listDir', args: ['s', 'src', { cursor: 'dir1', limit: 128 }] });
  await dispatch({ id: '6', method: 'turnDiff', args: ['s', 'e1', 'a.kt', { cursor: 't1' }] });

  assert.deepEqual(replies, [
    { type: 'reply', id: '1', value: { sessionId: 's' } },
    { type: 'reply', id: '2', value: { sessionId: 's', limit: 64 } },
    { type: 'reply', id: '3', value: { sessionId: 's', scope: 'uncommitted', cursor: 'c1', limit: 64 } },
    { type: 'reply', id: '4', value: { sessionId: 's', path: 'a.kt', scope: 'uncommitted', cursor: 'd1' } },
    { type: 'reply', id: '5', value: { sessionId: 's', relativePath: 'src', cursor: 'dir1', limit: 128 } },
    { type: 'reply', id: '6', value: { sessionId: 's', entryId: 'e1', path: 'a.kt', cursor: 't1' } },
  ]);
});
