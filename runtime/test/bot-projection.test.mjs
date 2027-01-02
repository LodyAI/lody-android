import test from 'node:test';
import assert from 'node:assert/strict';
import { build } from 'esbuild';
import { LoroDoc, LoroList, LoroMap } from 'loro-crdt/base64';

async function loadModule(entryPoint) {
  const bundle = await build({
    entryPoints: [entryPoint],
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

test('projectRows projects SessionMeta.bot and openedByBotId', async () => {
  const { projectRows, isBotSession, isBotBackgroundContextSession } = await loadModule(
    'vendor/cloud-runtime/src/protocol/catalog.ts',
  );
  const rows = [
    { key: ['e', 'session-bot-chat-1'], value: true },
    {
      key: ['m', 'session-bot-chat-1'],
      value: {
        machineId: 'm1',
        projectId: 'ws:unassigned',
        title: 'Lody Bot',
        status: 'idle',
        createdAt: '2026-06-01T10:00:00Z',
        bot: {
          version: 1,
          botId: 'bot:primary:ws:u1',
          contextKind: 'chat',
          pendingDecisionAt: 1700000000000,
          pendingDecisionTitle: 'Approve deploy',
        },
      },
    },
    { key: ['e', 'session-bot-bg-1'], value: true },
    {
      key: ['m', 'session-bot-bg-1'],
      value: {
        machineId: 'm1',
        projectId: 'ws:unassigned',
        title: 'Trigger run',
        status: 'running',
        createdAt: '2026-06-01T10:01:00Z',
        bot: {
          version: 1,
          botId: 'bot:specialist:u1:abc',
          contextKind: 'trigger',
          contextKey: 'trig-1',
        },
      },
    },
    { key: ['e', 'session-child-1'], value: true },
    {
      key: ['m', 'session-child-1'],
      value: {
        machineId: 'm1',
        projectId: 'github:acme/app',
        title: 'Fix bug',
        status: 'waiting',
        createdAt: '2026-06-01T10:02:00Z',
        openedByBotId: 'bot:primary:ws:u1',
      },
    },
  ];

  const projected = projectRows(rows, 'meta');
  const byId = new Map(projected.sessions.map((s) => [s.id, s]));

  const botChat = byId.get('bot-chat-1');
  assert.ok(botChat);
  assert.equal(isBotSession(botChat), true);
  assert.equal(isBotBackgroundContextSession(botChat), false);
  assert.equal(botChat.bot?.botId, 'bot:primary:ws:u1');
  assert.equal(botChat.bot?.pendingDecisionTitle, 'Approve deploy');

  const botBg = byId.get('bot-bg-1');
  assert.ok(botBg);
  assert.equal(isBotSession(botBg), true);
  assert.equal(isBotBackgroundContextSession(botBg), true);

  const child = byId.get('child-1');
  assert.ok(child);
  assert.equal(isBotSession(child), false);
  assert.equal(child.openedByBotId, 'bot:primary:ws:u1');
});

test('workspaceBotRows validates provenance and filters forged records', async () => {
  const { workspaceBotRows } = await loadModule('vendor/cloud-runtime/src/protocol/catalog.ts');
  const rows = [
    {
      key: ['bot', 'bot:primary:ws1:u1'],
      value: {
        v: 1,
        id: 'bot:primary:ws1:u1',
        kind: 'primary',
        ownerUserId: 'u1',
        visibility: 'private',
        name: 'Lody Bot',
        activeSessionId: 's-primary',
        machineId: 'm1',
        createdAt: 100,
        updatedAt: 200,
        revision: 1,
      },
    },
    {
      key: ['bot', 'bot:specialist:u2:ops'],
      value: {
        v: 1,
        id: 'bot:specialist:u2:ops',
        kind: 'specialist',
        ownerUserId: 'u2',
        visibility: 'workspace',
        name: 'Ops Bot',
        description: 'Handles deploys',
        avatarRev: 'rev-1',
        activeSessionId: 's-ops',
        machineId: 'm2',
        createdAt: 100,
        updatedAt: 300,
        revision: 2,
      },
    },
    {
      // Forged owner mismatch — must be rejected
      key: ['bot', 'bot:specialist:u1:forged'],
      value: {
        v: 1,
        id: 'bot:specialist:u1:forged',
        kind: 'specialist',
        ownerUserId: 'u2',
        visibility: 'workspace',
        name: 'Forged',
        activeSessionId: 's-forged',
        machineId: 'm2',
      },
    },
    {
      // Wrong workspace on primary bot — must be rejected
      key: ['bot', 'bot:primary:other-ws:u1'],
      value: {
        v: 1,
        id: 'bot:primary:other-ws:u1',
        kind: 'primary',
        ownerUserId: 'u1',
        visibility: 'private',
        name: 'Wrong WS',
        activeSessionId: 's-wrong',
        machineId: 'm1',
      },
    },
  ];

  const bots = workspaceBotRows(rows, 'ws1');
  assert.equal(bots.length, 2);
  assert.deepEqual(
    bots.map((b) => b.id).sort(),
    ['bot:primary:ws1:u1', 'bot:specialist:u2:ops'],
  );
  const ops = bots.find((b) => b.id === 'bot:specialist:u2:ops');
  assert.equal(ops?.visibility, 'workspace');
  assert.equal(ops?.avatarRev, 'rev-1');
});

test('botAvatarRows admits bounded image data URLs and rejects invalid ones', async () => {
  const { botAvatarRows } = await loadModule('vendor/cloud-runtime/src/protocol/catalog.ts');
  const validPng = 'data:image/png;base64,iVBORw0KGgo=';
  const tooLarge = 'data:image/png;base64,' + 'A'.repeat(25000);
  const rows = [
    { key: ['avatar', 'bot:1'], value: { rev: 'r1', dataUrl: validPng } },
    { key: ['avatar', 'bot:2'], value: { rev: 'r2', dataUrl: tooLarge } },
    { key: ['avatar', 'bot:3'], value: { rev: 'r3', dataUrl: 'https://evil.example/a.png' } },
  ];
  const map = botAvatarRows(rows);
  assert.deepEqual(Object.keys(map), ['bot:1']);
  assert.equal(map['bot:1']?.dataUrl, validPng);
});

test('catalogStatusView excludes all Bot sessions from status tiers and parent trees', async () => {
  const { catalogStatusView } = await loadModule(
    'vendor/cloud-runtime/src/runtime/status-view.ts',
  );
  const botSession = {
    id: 'bot-s1',
    machineId: 'm1',
    projectId: 'ws:unassigned',
    title: 'Lody Bot',
    status: 'idle',
    archived: false,
    pinned: true,
    createdAt: '2026-06-01T10:00:00Z',
    bot: { version: 1, botId: 'bot:primary:ws:u1', contextKind: 'chat' },
  };
  const regularSession = {
    id: 'reg-s1',
    machineId: 'm1',
    projectId: 'github:acme/app',
    title: 'Normal task',
    status: 'idle',
    archived: false,
    pinned: false,
    createdAt: '2026-06-01T10:05:00Z',
    openedBySessionId: 'bot-s1',
  };
  const view = catalogStatusView({
    catalog: {
      sessions: [botSession, regularSession],
      machineOwners: { m1: 'u1' },
    },
    machineCatalogs: new Map(),
    userId: 'u1',
    workspaceId: 'ws',
    workspaceMode: 'plaintext',
    readOnly: false,
    sections: [],
    sectionsLoaded: true,
    nowMs: Date.parse('2026-06-01T11:00:00Z'),
  });
  assert.equal(view.team.focus.some((r) => r.id === 'bot-s1'), false);
  assert.equal(view.team.pinned.some((g) => g.rows.some((r) => r.id === 'bot-s1')), false);
  assert.equal(view.team.focus.some((r) => r.id === 'reg-s1'), true);
  assert.equal(view.parents['reg-s1'], undefined);
});

test('projectSession projects authorKind, bot_message, bot_reaction, bot_status, and bot notices', async () => {
  const { projectSession } = await loadModule('vendor/cloud-runtime/src/runtime/project.ts');
  const doc = new LoroDoc();
  const history = doc.getList('history');

  const u1 = history.insertContainer(0, new LoroMap());
  u1.set('id', 'u1');
  u1.set('role', 'user');
  u1.set('status', 'seen');
  u1.set('finished', true);
  u1.set('author', { v: 1, kind: 'human' });
  const u1Items = u1.setContainer('items', new LoroList());
  const u1Text = u1Items.insertContainer(0, new LoroMap());
  u1Text.set('type', 'text');
  u1Text.set('text', 'Deploy staging');

  const uWake = history.insertContainer(1, new LoroMap());
  uWake.set('id', 'u-wake');
  uWake.set('role', 'user');
  uWake.set('status', 'seen');
  uWake.set('finished', true);
  uWake.set('author', { v: 1, kind: 'system' });
  const wakeItems = uWake.setContainer('items', new LoroList());
  const wakeText = wakeItems.insertContainer(0, new LoroMap());
  wakeText.set('type', 'text');
  wakeText.set('text', '<bot_watchdog_wake>check</bot_watchdog_wake>');

  const a1 = history.insertContainer(2, new LoroMap());
  a1.set('id', 'a1');
  a1.set('role', 'assistant');
  a1.set('status', 'running');
  a1.set('finished', false);
  const a1Items = a1.setContainer('items', new LoroList());

  const rx = a1Items.insertContainer(0, new LoroMap());
  rx.set('id', 'r1');
  rx.set('type', 'bot_reaction');
  rx.set('emoji', '🚀');
  rx.set('targetTurnId', 'u1');

  const st = a1Items.insertContainer(1, new LoroMap());
  st.set('id', 'st1');
  st.set('type', 'bot_status');
  st.set('status', 'Running staging checks…');

  const bm = a1Items.insertContainer(2, new LoroMap());
  bm.set('id', 'bm1');
  bm.set('type', 'bot_message');
  bm.set('body', 'Staging is green!');
  bm.set('replyTo', {
    target: { kind: 'user_turn', turnId: 'u1' },
    threadRootId: 'u1',
    author: 'user',
    previewText: 'Deploy staging',
  });
  bm.set('linkedSessionIds', ['child-1']);
  bm.set('card', {
    kind: 'decision',
    title: 'Promote to prod?',
    summary: 'All checks passed',
    actions: [
      {
        id: 'act-1',
        label: 'Promote',
        tone: 'primary',
        intent: { kind: 'bot_prompt', prompt: 'Promote now' },
      },
    ],
  });
  bm.set('actionResolutions', {
    'act-1': { status: 'executed', resolvedAt: 1700000000000 },
  });
  bm.set('createdAt', 1700000000000);

  const sn = a1Items.insertContainer(3, new LoroMap());
  sn.set('id', 'sn1');
  sn.set('type', 'system_notice');
  sn.set('name', 'bot_collab_request');
  sn.set('meta', {
    requestId: 'req-1',
    fromUserName: 'Alice',
    toBotName: 'Ops Bot',
    direction: 'outgoing',
    prompt: 'Checking rollout',
    status: 'draft_ready',
  });
  doc.commit();

  const envelope = projectSession(doc, 'live');
  assert.equal(envelope.entries.length, 3);
  assert.equal(envelope.entries[0]?.authorKind, 'human');
  assert.equal(envelope.entries[1]?.authorKind, 'system');

  const items = envelope.entries[2]?.items ?? [];
  const reaction = items.find((i) => i.type === 'bot_reaction');
  assert.equal(reaction?.emoji, '🚀');
  assert.equal(reaction?.targetTurnId, 'u1');

  const statusItem = items.find((i) => i.type === 'bot_status');
  assert.equal(statusItem?.status, 'Running staging checks…');

  const msg = items.find((i) => i.type === 'bot_message');
  assert.equal(msg?.body, 'Staging is green!');
  assert.equal(msg?.replyTo?.turnId, 'u1');
  assert.equal(msg?.replyTo?.previewText, 'Deploy staging');
  assert.deepEqual(msg?.linkedSessionIds, ['child-1']);
  assert.equal(msg?.card?.kind, 'decision');
  assert.equal(msg?.card?.title, 'Promote to prod?');
  assert.equal(msg?.card?.actions?.[0]?.intentKind, 'bot_prompt');
  assert.equal(msg?.actionResolutions?.['act-1']?.status, 'executed');

  const notice = items.find((i) => i.type === 'system_notice');
  assert.equal(notice?.name, 'bot_collab_request');
  assert.equal(notice?.meta?.toBotName, 'Ops Bot');
});
