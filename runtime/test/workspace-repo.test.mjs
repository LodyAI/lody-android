import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import { readFile, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { build, transform } from 'esbuild';
import { Flock } from '@loro-dev/flock-wasm/base64';
import { StreamsClient } from '@loro-dev/streams-client';
import 'fake-indexeddb/auto';
import { contractBridge } from '../src/contract-bridge.mjs';
import { machineCommands } from '../src/machine-commands.mjs';
import { decodeFrames } from '../vendor/cloud-runtime/src/frames.ts';
import { readCatalogRefresh, importCatalogUpdates, catalogBootstrapSlots } from '../vendor/cloud-runtime/src/runtime/catalog-sync.ts';
import { retrySessionRead } from '../vendor/cloud-runtime/src/runtime/session-read.ts';
import { bindMetaClient, retireMetaPeer, streamErrorFromResult } from '../vendor/cloud-runtime/src/runtime/flock-stage.ts';
import { createTailReader, streamsWebSocket, streamsWebSocketFor } from '../vendor/cloud-runtime/src/runtime/live-read.ts';

const runtimeRoot = new URL('../', import.meta.url);
const indexSource = await readFile(new URL('../vendor/cloud-runtime/src/runtime/index.ts', import.meta.url), 'utf8');
const liveReadSource = await readFile(new URL('../vendor/cloud-runtime/src/runtime/live-read.ts', import.meta.url), 'utf8');

async function importBundled(relPath, define = {}) {
  const entries = Array.isArray(relPath) ? relPath : [relPath];
  const result = await build({
    stdin: {
      resolveDir: runtimeRoot.pathname,
      contents: entries.map((entry) => `export * from ${JSON.stringify('./' + entry)};`).join('\n'),
    },
    bundle: true,
    format: 'esm',
    platform: 'node',
    external: ['@loro-dev/flock-wasm', '@loro-dev/streams-client', '@loro-dev/streams-crdt', 'loro-crdt', 'loro-repo'],
    define: {
      LODY_MOBILE_STORAGE_SUFFIX: JSON.stringify(''),
      LODY_MOBILE_STREAMS_WS: JSON.stringify(true),
      ...define,
    },
    write: false,
  });
  const tmpFile = path.join(runtimeRoot.pathname, `.tmp-workspace-repo-${Date.now()}-${Math.random().toString(36).slice(2)}.mjs`);
  await writeFile(tmpFile, result.outputFiles[0].text);
  try {
    return await import(tmpFile);
  } finally {
    await rm(tmpFile, { force: true });
  }
}

const turn = () => new Promise((resolve) => setImmediate(resolve));

test('Android machine edits reuse the acknowledged Meta peer across uncached reads and retire it on lost ACK', async (t) => {
  // Bundle together so the writer uses the same lease registry as openSettings.
  const runtime = await importBundled([
    'vendor/cloud-runtime/src/runtime/settings.ts',
    'vendor/cloud-runtime/src/runtime/flock-stage.ts',
  ]);
  const identity = { userId: 'user', workspace: 'ws' };
  runtime.setSettingsWorkspaceRepo(undefined, () => identity);
  const server = new Flock('fixture');
  server.set(['e', 'machine-a'], true);
  server.set(['m', 'machine-a'], { ownerUserId: 'user', name: 'A' });
  server.commit();
  const clocks = [];
  let dropAck = false;
  let onQueued;
  t.mock.method(StreamsClient.prototype, 'bootstrap', async () => ({
    ok: true, result: {
      snapshotOffset: '0', snapshot: { body: server.exportFile() },
      updates: [], nextOffset: '1', upToDate: true,
    },
  }));
  t.mock.method(StreamsClient.prototype, 'append', async ({ part }) => {
    const [frame] = decodeFrames(part.body);
    const update = JSON.parse(new TextDecoder().decode(frame));
    server.importJson(update);
    clocks.push(server.getEntry(JSON.parse(Object.keys(update.entries)[0])).clock);
    if (dropAck) throw Error('lost ack');
    return { ok: true };
  });
  const cancel = new AbortController();
  const { machineSettings } = machineCommands(
    { requestGrant: async () => ({ token: 'fixture', gatewayBaseUrl: 'https://example.org' }) },
    () => ({ workspaceId: 'ws', userId: 'user' }), undefined,
    () => ({ state: 'live', onlineMachineIds: [] }), {
      openSettings: runtime.openSettings,
      stageFlockAppend(...args) {
        const pending = runtime.stageFlockAppend(...args);
        onQueued?.();
        return pending;
      },
    },
  );
  const rename = (name) => machineSettings({ action: 'rename', machineId: 'a', name });
  for (let i = 0; i < 32; i++) {
    assert.equal((await rename(`Box ${i}`)).machines[0].name, `Box ${i}`);
  }
  dropAck = true;
  assert.deepEqual(await rename('Last'), { error: 'machine_write_unknown' });
  assert.equal(server.get(['m', 'machine-a', 'name']), 'Last');
  assert.equal(clocks.length, 33);
  assert.equal(new Set(clocks.map((clock) => clock.peerId)).size, 1);
  for (let i = 1; i < clocks.length; i++)
    assert.ok(clocks[i].physicalTime > clocks[i - 1].physicalTime);

  dropAck = false;
  assert.equal((await rename('Recovered')).machines[0].name, 'Recovered');
  const recoveredPeer = clocks.at(-1).peerId;
  assert.notEqual(recoveredPeer, clocks[0].peerId);
  const remove = { action: 'remove', machineId: 'a' };
  // Invalidate a queued operation after admission, before the microtask can stage it.
  onQueued = () => cancel.abort();
  assert.deepEqual(await machineSettings(remove, cancel.signal), { error: 'machine_write_unknown' });
  assert.equal(server.get(['e', 'machine-a']), true);
  onQueued = () => { identity.userId = 'other'; };
  assert.deepEqual(await rename('Stale'), { error: 'machine_write_unknown' });
  assert.equal(server.get(['m', 'machine-a', 'name']), 'Recovered');
  identity.userId = 'user';
  onQueued = undefined;
  assert.deepEqual((await machineSettings(remove)).machines, []);
  assert.equal(clocks.length, 35);
  assert.equal(clocks.at(-1).peerId, recoveredPeer);
});

test('workspace-repo-errors classifies IndexedDB storage errors separately from transport errors', async () => {
  const mod = await importBundled('vendor/cloud-runtime/src/runtime/workspace-repo-errors.ts');
  const { isWorkspaceRepoStorageError, workspaceRepoErrorCode, WorkspaceRepoStorageError } = mod;

  for (const name of ['QuotaExceededError', 'InvalidStateError', 'UnknownError', 'AbortError']) {
    const err = Object.assign(new Error('idb failed'), { name });
    assert.equal(isWorkspaceRepoStorageError(err), true, `${name} should classify as storage error`);
  }
  assert.equal(
    workspaceRepoErrorCode(Object.assign(new Error('quota'), { name: 'QuotaExceededError' })),
    'quota_exceeded_error',
  );
  assert.equal(
    workspaceRepoErrorCode(new WorkspaceRepoStorageError('timeout', undefined, 'storage_open_timeout')),
    'storage_open_timeout',
  );

  // Transport/network/auth errors are not storage errors.
  assert.equal(isWorkspaceRepoStorageError(new Error('network_unavailable')), false);
  assert.equal(isWorkspaceRepoStorageError(Object.assign(new Error('denied'), { code: 'unauthorized' })), false);
  assert.equal(workspaceRepoErrorCode(Object.assign(new Error('denied'), { code: 'unauthorized' })), 'unauthorized');
});

test('contractBridge keeps nativeRepoStorage unset on start and forwards DiagnosticEvent.code', async () => {
  const sent = [];
  const emitted = [];
  const fakeRuntime = {
    receive(raw) {
      const env = JSON.parse(raw);
      sent.push(env);
      if (env.kind === 'request') {
        const reply = { v: 1, gen: 1, kind: 'result', id: env.id, method: env.method, payload: {} };
        globalThis.androidRuntimeMessage({ type: 'envelope', envelope: JSON.stringify(reply) });
      }
    },
  };
  const bridge = contractBridge(fakeRuntime, (msg) => emitted.push(msg));
  await bridge.start('ws-1', 'user-1', true, false);

  const startCall = sent.find((m) => m.method === 'start');
  assert.ok(startCall, 'start request sent');
  assert.equal(startCall.payload.nativeRepoStorage, undefined, 'Android keeps nativeRepoStorage unset (IndexedDB)');

  globalThis.androidRuntimeMessage({
    type: 'envelope',
    envelope: JSON.stringify({
      v: 1,
      gen: 1,
      kind: 'event',
      method: 'diagnostic',
      payload: { stage: 'repo_storage_fallback', stream: 'meta', code: 'quota_exceeded_error' },
    }),
  });
  const diag = emitted.find((e) => e.type === 'diagnostic');
  assert.deepEqual(diag, {
    type: 'diagnostic',
    stage: 'repo_storage_fallback',
    stream: 'meta',
    code: 'quota_exceeded_error',
  });
});

test('live-read configures Streams WebSocket with probe: false to eliminate redundant startup RTT', async () => {
  const mod = await importBundled('vendor/cloud-runtime/src/runtime/live-read.ts', {
    LODY_MOBILE_STREAMS_WS: JSON.stringify(true),
  });
  const ws = mod.streamsWebSocket(async () => ({ token: 'tok', gatewayBaseUrl: 'https://streams.example.org' }), 'https://streams.example.org', 'ws-1', true);
  assert.equal(ws.enabled, true);
  assert.equal(ws.probe, false);
});

test('openWorkspaceRepo overlaps getGrant with IndexedDB LoroRepo hydration and cleans up on grant error', async (t) => {
  const mod = await importBundled('vendor/cloud-runtime/src/runtime/workspace-repo.ts', {
    LODY_MOBILE_STREAMS_WS: JSON.stringify(true),
  });
  let resolveGrant;
  let grantCalled = false;
  let idbOpenedBeforeGrantResolved = false;
  const origOpen = globalThis.indexedDB.open.bind(globalThis.indexedDB);
  globalThis.indexedDB.open = (...args) => {
    idbOpenedBeforeGrantResolved = true;
    return origOpen(...args);
  };
  t.after(() => {
    globalThis.indexedDB.open = origOpen;
  });

  const grantPromise = new Promise((resolve) => {
    resolveGrant = resolve;
  });

  const openPromise = mod.openWorkspaceRepo({
    accountId: 'acc-overlap',
    workspaceId: 'ws-overlap',
    getGrant: () => {
      grantCalled = true;
      return grantPromise;
    },
  });

  // Yield a tick so Promise.resolve().then(getGrant) and LoroRepo.create both kick off concurrently.
  await turn();
  assert.equal(grantCalled, true, 'getGrant started without waiting for IndexedDB hydration');
  assert.equal(idbOpenedBeforeGrantResolved, true, 'IndexedDB LoroRepo hydration started before getGrant resolved');

  resolveGrant({ token: 'tok-1', gatewayBaseUrl: 'https://streams.example.org' });
  const session = await openPromise;
  try {
    assert.equal(session.storageBackend, 'indexeddb');
    assert.equal(session.destroyed(), false);
  } finally {
    await session.destroy();
  }

  // If getGrant rejects, openWorkspaceRepo rejects cleanly without leaking the opened repo.
  await assert.rejects(
    () =>
      mod.openWorkspaceRepo({
        accountId: 'acc-fail',
        workspaceId: 'ws-fail',
        getGrant: () => Promise.reject(new Error('grant_unavailable')),
      }),
    /grant_unavailable/,
  );
});

test('LoroRepo room persistence error degrades cleanly to StreamsClient without false-offline syncError or grant invalidation', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const errorsMod = await importBundled('vendor/cloud-runtime/src/runtime/workspace-repo-errors.ts');
  const start = indexSource.indexOf('function watch(');
  const end = indexSource.indexOf('\nconst deviceNotes', start);
  const watchJs = (await transform(indexSource.slice(start, end !== -1 ? end : indexSource.indexOf('\nconst ctx', start)), {
    loader: 'ts',
    format: 'cjs',
  })).code;
  const liveJs = (await transform(liveReadSource, { loader: 'ts', format: 'cjs' })).code;
  const liveExports = {};
  const liveModule = { exports: liveExports };
  vm.runInNewContext(liveJs, { module: liveModule, exports: liveExports, LODY_MOBILE_STREAMS_WS: false, URL });

  const flock = new Flock('repo-meta-storage');
  flock.set(['e', 'session-s1'], true, 1);
  flock.set(['m', 'session-s1'], { id: 's1', title: 'Initial' }, 1);
  const fallbackFlock = new Flock('http-meta');
  fallbackFlock.set(['e', 'session-s2'], true, 2);
  fallbackFlock.set(['m', 'session-s2'], { id: 's2', title: 'Fallback' }, 2);
  const fallbackSnapshot = fallbackFlock.exportFile();

  const statusListeners = new Set();
  let unsubscribed = 0;
  const subscription = {
    status: 'joined',
    waitFor: async () => ({ status: 'complete' }),
    onStatusChange(fn) {
      statusListeners.add(fn);
      return () => statusListeners.delete(fn);
    },
    unsubscribe() {
      unsubscribed++;
      statusListeners.clear();
    },
  };
  const setStatus = (next) => {
    subscription.status = next;
    for (const fn of [...statusListeners]) fn(next);
  };

  let roomFailure = undefined;
  let cooldownEntered = 0;
  let fallbackBootstraps = 0;
  const events = [];
  const watchers = new Map();
  const catalogs = new Map();
  const unhealthy = new Set();

  const context = {
    createTailReader,
    streamsWebSocket,
    streamsWebSocketFor,
    streamsWebSocketEnabled: false,
    resolveStreamsBucketId: () => 'lody',
    attemptProvisionMissingMetaStream: async ({ alreadyAttempted }) => ({ attempted: alreadyAttempted, recovered: false }),
    bindMetaClient, retireMetaPeer,
    wrapProtectedStreamsClient: (client) => client,
    streamIdToStreamsRoomIdentity: (_workspace, stream) => stream,
    e2eeSession: undefined,
    isStreamNotFoundError: () => false,
    streamErrorFrom: streamErrorFromResult,
    retryAfterOf: () => 0,
    WORKSPACE_STREAM: '@wf:workspace',
    createStreamsPayloadProtectionResolver: () => undefined,
    e2eeSession: { isWorkspaceEncrypted: () => false, getStatus: () => ({ state: 'plaintext' }) },
    bumpFlockGeneration: () => {},
    streamsWebSocketFor: () => ({}),
    CATALOG_RETRY_MIN_MS: 2000,
    CATALOG_RETRY_MAX_MS: 30000,
    CATALOG_MAX_WINDOW_BYTES: 16 * 1024 * 1024,
    CATALOG_MAX_WINDOW_PAGES: 100,
    CATALOG_IMPORT_SLICE_MS: 12,
    META_REPO_APPLY_DEBOUNCE_MS: 120,
    REPO_ERROR_GRACE_MS: 3000,
    canUseWorkspaceRepo: () => cooldownEntered === 0,
    enterWorkspaceRepoCooldown: () => {
      cooldownEntered++;
    },
    ensureWorkspaceRepo: async () => ({
      gatewayBaseUrl: 'https://example.org',
      storageBackend: 'indexeddb',
      getRoomFailure: (key) => (key === 'meta' ? roomFailure : undefined),
      clearRoomFailure: () => {
        roomFailure = undefined;
      },
      joinMeta: async () => ({ flock, subscription }),
    }),
    raceSignal: (p) => p,
    isWorkspaceRepoStorageError: errorsMod.isWorkspaceRepoStorageError,
    workspaceRepoErrorCode: errorsMod.workspaceRepoErrorCode,
    extractDiagnosticErrorFields: errorsMod.extractDiagnosticErrorFields,
    WorkspaceRepoStorageError: errorsMod.WorkspaceRepoStorageError,
    readCatalogRefresh,
    importCatalogUpdates,
    catalogImportCheckpoint: () => async () => {},
    acquireCatalogBootstrap: catalogBootstrapSlots(),
    retrySessionRead,
    AbortController,
    DOMException,
    Error,
    Uint8Array,
    crypto,
    setTimeout,
    clearTimeout,
    watchers,
    catalogs,
    machineReplicas: new Map(),
    machineCatalogVersions: new Map(),
    unhealthy,
    state: { workspace: 'fixture', presence: { state: 'live', onlineMachineIds: [] }, catchingUp: new Map() },
    getGrant: async () => ({ gatewayBaseUrl: 'https://example.org', token: 'still-valid-grant' }),
    Flock,
    StreamsClient: class {
      async bootstrap() {
        fallbackBootstraps++;
        return { ok: true, result: { snapshotOffset: '0', snapshot: { body: fallbackSnapshot }, updates: [], nextOffset: '1', cursor: 'c1', upToDate: true } };
      }
      async readOnce(opts = {}) {
        return new Promise((_resolve, reject) => {
          const onAbort = () => reject(new DOMException('Aborted', 'AbortError'));
          if (opts.signal?.aborted) onAbort();
          else opts.signal?.addEventListener('abort', onAbort, { once: true });
        });
      }
    },
    apply() {},
    resumeSessions() {},
    providerRows: () => [],
    decompress: (b) => b,
    projectRows: (rows) => ({ projects: [], sessions: rows.filter((r) => r.key[0] === 'm').map((r) => r.value), machineIds: [] }),
    projectMeta: (f) => {
      catalogs.set('meta', { projects: [], sessions: f.scan().filter((r) => r.key[0] === 'm').map((r) => r.value), machineIds: [] });
      return true;
    },
    projectMetaRooms: (f) => {
      catalogs.set('meta', { projects: [], sessions: f.scan().filter((r) => r.key[0] === 'm').map((r) => r.value), machineIds: [] });
      return true;
    },
    recordMetaBatch() {},
    patchMetaSession: () => null,
    publish() {
      events.push({ type: 'published', sessions: catalogs.get('meta')?.sessions.map((s) => s.id) });
    },
    channel: {
      emit(type, payload) {
        events.push({ type, ...payload });
      },
    },
    delay: async (_ms, signal) => {
      signal.throwIfAborted();
      await turn();
      signal.throwIfAborted();
    },
    grant: { token: 'still-valid-grant', gatewayBaseUrl: 'https://example.org' },
  };

  vm.runInNewContext(watchJs + '\nwatch("meta");', context);
  t.after(() => watchers.get('meta')?.abort());

  for (let i = 0; i < 30 && !catalogs.has('meta'); i++) await turn();
  assert.deepEqual(catalogs.get('meta')?.sessions.map((s) => s.id), ['s1']);

  // Trigger a local IndexedDB persistence error on the meta room.
  roomFailure = {
    kind: 'storage',
    code: 'quota_exceeded_error',
    error: Object.assign(new Error('quota'), { name: 'QuotaExceededError' }),
    at: Date.now(),
  };
  setStatus('error');
  t.mock.timers.tick(3000);
  for (let i = 0; i < 40 && cooldownEntered === 0; i++) await turn();
  for (let i = 0; i < 40 && !catalogs.get('meta')?.sessions.some((s) => s.id === 's2'); i++) await turn();

  assert.equal(cooldownEntered, 1, 'entered workspace repo cooldown on storage error');
  assert.ok(unsubscribed >= 1, 'room subscription torn down cleanly');
  assert.equal(
    events.some((e) => e.type === 'diagnostic' && e.stage === 'repo_room_persistence_error' && e.code === 'quota_exceeded_error'),
    true,
    'emitted repo_room_persistence_error with code',
  );
  assert.equal(
    events.some((e) => e.type === 'diagnostic' && e.stage === 'repo_storage_fallback' && e.code === 'quota_exceeded_error'),
    true,
    'emitted repo_storage_fallback with code',
  );
  assert.equal(
    events.some((e) => e.type === 'syncError'),
    false,
    'local storage degradation must not emit false-offline syncError',
  );
  assert.equal(context.grant?.token, 'still-valid-grant', 'storage error must not invalidate cached Streams grant');
  assert.deepEqual(catalogs.get('meta')?.sessions.map((s) => s.id), ['s2'], 'degraded cleanly to StreamsClient HTTP fallback');
});

test('LoroRepo watcher races initial waitFor(caught-up) against terminal disconnect and tears down before retry', async (t) => {
  const errorsMod = await importBundled('vendor/cloud-runtime/src/runtime/workspace-repo-errors.ts');
  const start = indexSource.indexOf('function watch(');
  const end = indexSource.indexOf('\nconst deviceNotes', start);
  const watchJs = (await transform(indexSource.slice(start, end !== -1 ? end : indexSource.indexOf('\nconst ctx', start)), {
    loader: 'ts',
    format: 'cjs',
  })).code;
  const liveJs = (await transform(liveReadSource, { loader: 'ts', format: 'cjs' })).code;
  const liveExports = {};
  const liveModule = { exports: liveExports };
  vm.runInNewContext(liveJs, { module: liveModule, exports: liveExports, LODY_MOBILE_STREAMS_WS: false, URL });

  const flock = new Flock('repo-meta-race');
  flock.set(['e', 'session-ok'], true, 1);
  flock.set(['m', 'session-ok'], { id: 'ok', title: 'Recovered' }, 1);

  let joinCalls = 0;
  let firstUnsubscribed = false;
  let delayCalledAfterFirstUnsub = false;
  let statusFnFirst;
  const watchers = new Map();
  const catalogs = new Map();
  const events = [];

  const context = {
    createTailReader,
    streamsWebSocket,
    streamsWebSocketFor,
    streamsWebSocketEnabled: false,
    resolveStreamsBucketId: () => 'lody',
    attemptProvisionMissingMetaStream: async ({ alreadyAttempted }) => ({ attempted: alreadyAttempted, recovered: false }),
    bindMetaClient, retireMetaPeer,
    wrapProtectedStreamsClient: (client) => client,
    streamIdToStreamsRoomIdentity: (_workspace, stream) => stream,
    e2eeSession: undefined,
    isStreamNotFoundError: () => false,
    streamErrorFrom: (err) => err,
    retryAfterOf: () => 0,
    WORKSPACE_STREAM: '@wf:workspace',
    createStreamsPayloadProtectionResolver: () => undefined,
    e2eeSession: { isWorkspaceEncrypted: () => false, getStatus: () => ({ state: 'plaintext' }) },
    bumpFlockGeneration: () => {},
    streamsWebSocketFor: () => ({}),
    CATALOG_RETRY_MIN_MS: 2000,
    CATALOG_RETRY_MAX_MS: 30000,
    CATALOG_MAX_WINDOW_BYTES: 16 * 1024 * 1024,
    CATALOG_MAX_WINDOW_PAGES: 100,
    CATALOG_IMPORT_SLICE_MS: 12,
    META_REPO_APPLY_DEBOUNCE_MS: 120,
    REPO_ERROR_GRACE_MS: 3000,
    canUseWorkspaceRepo: () => true,
    enterWorkspaceRepoCooldown() {},
    ensureWorkspaceRepo: async () => ({
      gatewayBaseUrl: 'https://example.org',
      storageBackend: 'indexeddb',
      getRoomFailure: () => undefined,
      clearRoomFailure() {},
      joinMeta: async () => {
        joinCalls++;
        if (joinCalls === 1) {
          return {
            flock,
            subscription: {
              status: 'joining',
              // Deliberately never resolves on its own to prove terminalLoss races it.
              waitFor: () => new Promise(() => {}),
              onStatusChange(fn) {
                statusFnFirst = fn;
                return () => {};
              },
              unsubscribe() {
                firstUnsubscribed = true;
              },
            },
          };
        }
        return {
          flock,
          subscription: {
            status: 'joined',
            waitFor: async () => ({ status: 'complete' }),
            onStatusChange() {
              return () => {};
            },
            unsubscribe() {},
          },
        };
      },
    }),
    raceSignal: (p) => p,
    isWorkspaceRepoStorageError: errorsMod.isWorkspaceRepoStorageError,
    workspaceRepoErrorCode: errorsMod.workspaceRepoErrorCode,
    extractDiagnosticErrorFields: errorsMod.extractDiagnosticErrorFields,
    WorkspaceRepoStorageError: errorsMod.WorkspaceRepoStorageError,
    readCatalogRefresh: async () => ({ mode: 'bootstrap', result: { updates: [], nextOffset: '0', upToDate: true } }),
    importCatalogUpdates: async () => ({ bytes: 0, frames: 0, sliceStart: 0 }),
    catalogImportCheckpoint: () => async () => {},
    acquireCatalogBootstrap: () => async () => () => {},
    retrySessionRead: async (_sig, fn) => fn(),
    AbortController,
    DOMException,
    Error,
    Uint8Array,
    crypto,
    setTimeout,
    clearTimeout,
    watchers,
    catalogs,
    machineReplicas: new Map(),
    machineCatalogVersions: new Map(),
    unhealthy: new Set(),
    state: { workspace: 'fixture', presence: { state: 'live', onlineMachineIds: [] }, catchingUp: new Map() },
    getGrant: async () => ({ gatewayBaseUrl: 'https://example.org', token: 'tok' }),
    Flock,
    StreamsClient: class {},
    apply() {},
    resumeSessions() {},
    providerRows: () => [],
    decompress: (b) => b,
    projectRows: (rows) => ({ projects: [], sessions: rows.filter((r) => r.key[0] === 'm').map((r) => r.value), machineIds: [] }),
    projectMeta: (f) => {
      catalogs.set('meta', { projects: [], sessions: f.scan().filter((r) => r.key[0] === 'm').map((r) => r.value), machineIds: [] });
      return true;
    },
    projectMetaRooms: (f) => {
      catalogs.set('meta', { projects: [], sessions: f.scan().filter((r) => r.key[0] === 'm').map((r) => r.value), machineIds: [] });
      return true;
    },
    recordMetaBatch() {},
    patchMetaSession: () => null,
    publish() {},
    channel: {
      emit(type, payload) {
        events.push({ type, ...payload });
      },
    },
    delay: async (_ms, signal) => {
      signal.throwIfAborted();
      if (joinCalls === 1) delayCalledAfterFirstUnsub = firstUnsubscribed;
      await turn();
      signal.throwIfAborted();
    },
    grant: { token: 'tok', gatewayBaseUrl: 'https://example.org' },
  };

  vm.runInNewContext(watchJs + '\nwatch("meta");', context);
  t.after(() => watchers.get('meta')?.abort());

  for (let i = 0; i < 30 && !statusFnFirst; i++) await turn();
  assert.ok(statusFnFirst, 'first room status listener registered');

  // Room disconnects before initial waitFor(caught-up) completes!
  statusFnFirst('disconnected');
  for (let i = 0; i < 50 && !catalogs.has('meta'); i++) await turn();

  assert.equal(joinCalls, 2, 'retried after initial terminal disconnect without hanging');
  assert.equal(firstUnsubscribed, true, 'old room subscription torn down');
  assert.equal(delayCalledAfterFirstUnsub, true, 'old room subscription torn down BEFORE retry backoff delay');
  assert.deepEqual(catalogs.get('meta')?.sessions.map((s) => s.id), ['ok']);
});

test('session-limit, non-retryable bootstrap internal_error, snapshot cap, and prefetch crash guard stay isolated', async () => {
  const errMod = await importBundled('vendor/cloud-runtime/src/runtime/workspace-repo-errors.ts');
  const repoMod = await importBundled('vendor/cloud-runtime/src/runtime/workspace-repo.ts');
  const prefetchMod = await importBundled('vendor/cloud-runtime/src/runtime/session-prefetch.ts');

  const limitErr = new errMod.SessionLimitError('session_limit');
  assert.equal(errMod.isSessionLimitError(limitErr), true);
  assert.equal(errMod.isWorkspaceRepoStorageError(limitErr), false);

  const nonRetryableInternal = Object.assign(new Error('Streams sync failed: internal_error'), {
    streamsCode: 'internal_error',
    retryable: false,
  });
  const retryableInternal = Object.assign(new Error('transient'), {
    streamsCode: 'internal_error',
    retryable: true,
  });
  assert.equal(errMod.isNonRetryableRepoInternalError(nonRetryableInternal), true);
  assert.equal(errMod.isNonRetryableRepoInternalError(retryableInternal), false);

  await assert.rejects(
    () => repoMod.mobileSnapshotCodec.decompress(new Uint8Array(repoMod.MAX_MOBILE_SNAPSHOT_BYTES + 1)),
    (error) => errMod.isSessionLimitError(error) && !errMod.isWorkspaceRepoStorageError(error),
  );

  // Crash guard persists inFlight and quarantines a crashed session on reboot until self-healed.
  const store = new Map();
  const storage = {
    getItem: (key) => store.get(key) ?? null,
    setItem: (key, value) => store.set(key, value),
  };
  let now = 1_000_000;
  const guard1 = prefetchMod.createLocalStoragePrefetchCrashGuard('acc', 'ws', {
    storage,
    clock: { now: () => now },
  });
  guard1.markInFlight('s-crash');
  // Simulate WebView death without clearInFlight -> fresh guard quarantines s-crash.
  now += 5_000;
  const guard2 = prefetchMod.createLocalStoragePrefetchCrashGuard('acc', 'ws', {
    storage,
    clock: { now: () => now },
  });
  assert.equal(guard2.isQuarantined('s-crash', now), true);
  assert.equal(guard2.isQuarantined('s-other', now), false);
  guard2.clearQuarantined('s-crash');
  assert.equal(guard2.isQuarantined('s-crash', now), false);

  // Diagnostic error extraction preserves structured Streams provenance and redacts sensitive detail.
  const extracted = errMod.extractDiagnosticErrorFields(
    Object.assign(new Error('Failed to join doc room: internal_error'), {
      streamsCode: 'internal_error',
      retryable: false,
      failureKind: 'local-crdt',
      streamsContext: {
        source: 'crdt',
        stage: 'crdt_apply',
        operation: 'join',
        status: 502,
        retryable: false,
      },
    }),
    {
      fallbackDetail: 'join first sync failed: memory access out of bounds at https://streams.lody.ai/ds/lody/ws123456:s:abc Bearer secret',
      code: 'internal_error',
    },
  );
  assert.equal(extracted.failureKind, 'local_crdt');
  assert.equal(extracted.errorSource, 'crdt');
  assert.equal(extracted.errorStage, 'crdt_apply');
  assert.equal(extracted.errorOp, 'join');
  assert.equal(extracted.httpStatus, 502);
  assert.equal(extracted.retryable, false);
  assert.ok(extracted.errorDetail?.includes('memory access out of bounds'));
  assert.equal(extracted.errorDetail?.includes('streams.lody.ai'), false);
  assert.equal(extracted.errorDetail?.includes('secret'), false);
});
