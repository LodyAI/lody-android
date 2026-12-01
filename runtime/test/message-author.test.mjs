import assert from 'node:assert/strict';
import test from 'node:test';
import { build } from 'esbuild';
import { LoroDoc, LoroList, LoroMap } from 'loro-crdt/base64';

async function loadModules() {
  const bundle = await build({
    entryPoints: ['vendor/cloud-runtime/src/runtime/project.ts'],
    bundle: true,
    format: 'esm',
    platform: 'node',
    external: ['loro-crdt/base64'],
    write: false,
  });
  return import(
    `data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`
  );
}

test('projectSession projects delegated AgentMessageAuthor snapshots alongside human userId', async () => {
  const { projectSession } = await loadModules();
  const doc = new LoroDoc();
  const history = doc.getList('history');

  const delegated = history.insertContainer(0, new LoroMap());
  delegated.set('id', 'turn-delegated');
  delegated.set('role', 'user');
  delegated.set('status', 'seen');
  delegated.set('finished', true);
  delegated.set('userId', 'user-tomahawkd');
  delegated.set('author', {
    v: 1,
    kind: 'agent',
    sessionId: 'planner-session',
    turnId: 'planner-turn-1',
    cliType: 'builtin',
    agentType: 'claude',
    brandId: 'deepseek',
    name: 'Claude Code',
    role: { id: 'planner', revision: 1, name: 'G3 阶段二 planner', emoji: '' },
    model: {
      id: '550e8400-e29b-41d4-a716-446655440000/codex%2Fgpt-6.2-sol',
      source: 'configured',
    },
    reasoningEffort: 'high',
    fastMode: true,
    planMode: false,
  });
  const items = delegated.setContainer('items', new LoroList());
  const textItem = items.insertContainer(0, new LoroMap());
  textItem.set('type', 'text');
  textItem.set('text', 'Stage 2 report');
  doc.commit();

  const envelope = projectSession(doc, 'live');
  assert.equal(envelope.entries.length, 1);
  assert.equal(envelope.entries[0]?.userId, 'user-tomahawkd');
  assert.deepEqual(envelope.entries[0]?.author, {
    kind: 'agent',
    sessionId: 'planner-session',
    turnId: 'planner-turn-1',
    cliType: 'builtin',
    agentType: 'claude',
    brandId: 'deepseek',
    name: 'Claude Code',
    role: {
      id: 'planner',
      revision: 1,
      name: 'G3 阶段二 planner',
      emoji: '🪼',
    },
    model: {
      id: '550e8400-e29b-41d4-a716-446655440000/codex%2Fgpt-6.2-sol',
      displayName: 'codex/gpt-6.2-sol',
      source: 'configured',
    },
    reasoningEffort: 'high',
    fastMode: true,
    planMode: false,
  });
});
