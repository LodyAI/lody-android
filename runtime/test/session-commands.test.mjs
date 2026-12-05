import test from 'node:test';
import assert from 'node:assert/strict';
import {sessionCommands} from '../src/session-commands.mjs';

function fixture(identity = {workspaceId: 'w'}) {
 const calls = [];
 const runtime = new Proxy({}, {
  get: (_, method) => args => {
   calls.push([method, args]);
   return {method};
  },
 });
 return {commands: sessionCommands(runtime, () => identity), calls};
}

test('session actions require a connected identity', () => {
 const {commands, calls} = fixture(null);
 for (const run of [
  () => commands.renameSession('s', 'T'),
  () => commands.setSessionOwner('s', 'u'),
  () => commands.deleteSession('s', ['s']),
  () => commands.sessionWorkspacePath('s'),
  () => commands.conversationMarkdown('s', {}),
 ]) assert.throws(run, /not_connected/);
 assert.deepEqual(calls, []);
});

test('renameSession trims the title and refuses blank, non-string or over-200 titles', () => {
 const {commands, calls} = fixture();
 for (const bad of ['', '   ', 'x'.repeat(201), 7, null]) assert.throws(() => commands.renameSession('s', bad), /invalid_action/);
 assert.deepEqual(calls, []);
 assert.deepEqual(commands.renameSession('s', '  New name  '), {method: 'renameSession'});
 assert.deepEqual(calls, [['renameSession', {workspaceId: 'w', sessionId: 's', title: 'New name'}]]);
});

test('setSessionOwner requires a non-empty user id', () => {
 const {commands, calls} = fixture();
 for (const bad of ['', 3, null]) assert.throws(() => commands.setSessionOwner('s', bad), /invalid_action/);
 assert.deepEqual(calls, []);
 commands.setSessionOwner('s', 'u1');
 assert.deepEqual(calls, [['setSessionOwner', {workspaceId: 'w', sessionId: 's', userId: 'u1'}]]);
});

test('deleteSession requires at least one non-empty session id', () => {
 const {commands, calls} = fixture();
 for (const bad of [undefined, [], 's', ['s', ''], ['s', 4]]) assert.throws(() => commands.deleteSession('s', bad), /invalid_action/);
 assert.deepEqual(calls, []);
 commands.deleteSession('s', ['s', 'child']);
 assert.deepEqual(calls, [['deleteSession', {workspaceId: 'w', sessionId: 's', sessionIds: ['s', 'child']}]]);
});

test('the Copy reads require a session id and a participant map', () => {
 const {commands, calls} = fixture();
 assert.throws(() => commands.sessionWorkspacePath(''), /invalid_action/);
 assert.throws(() => commands.sessionWorkspacePath(4), /invalid_action/);
 assert.throws(() => commands.conversationMarkdown('', {}), /invalid_action/);
 assert.throws(() => commands.conversationMarkdown('s', null), /invalid_action/);
 assert.throws(() => commands.conversationMarkdown('s', ['u']), /invalid_action/);
 assert.throws(() => commands.conversationMarkdown('s', {}, '', ''), /invalid_action/);
 assert.throws(() => commands.conversationMarkdown('s', {}, '', 42), /invalid_action/);
 assert.deepEqual(calls, []);
 commands.sessionWorkspacePath('s');
 commands.conversationMarkdown('s', {u: 'U'}, 'incomplete');
 commands.conversationMarkdown('s', {u: 'U'}, 7);
 commands.conversationMarkdown('s', {u: 'U'}, 'incomplete', 'turn-3');
 assert.deepEqual(calls, [
  ['sessionWorkspacePath', {workspaceId: 'w', sessionId: 's'}],
  ['conversationMarkdown', {workspaceId: 'w', sessionId: 's', participants: {u: 'U'}, incompleteNotice: 'incomplete'}],
  ['conversationMarkdown', {workspaceId: 'w', sessionId: 's', participants: {u: 'U'}, incompleteNotice: ''}],
  ['conversationMarkdown', {workspaceId: 'w', sessionId: 's', participants: {u: 'U'}, incompleteNotice: 'incomplete', throughMessageId: 'turn-3'}],
 ]);
});
