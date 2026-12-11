import test from 'node:test';
import assert from 'node:assert/strict';
import { build } from 'esbuild';
import { createRequire } from 'node:module';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { LoroDoc } from 'loro-crdt/base64';
import { encodeUvarU64 } from '@loro-dev/streams-client';
import { IDBFactory, IDBKeyRange } from 'fake-indexeddb';

const realStreamsClientPath = fileURLToPath(
  import.meta.resolve('@loro-dev/streams-client'),
);
const bundle = await build({
  stdin: {
    contents:
      "export * from './session.ts'; export { openPayload, sealPayload, resetSharedRpcReplies } from './machine-rpc.ts'; export { createUpstreamRoostHistory, suspendAllMobileRoostReplicas } from './upstream-roost-history.ts';",
    resolveDir: new URL(
      '../vendor/cloud-runtime/src/runtime/',
      import.meta.url,
    ).pathname,
    loader: 'ts',
  },
  bundle: true,
  format: 'esm',
  platform: 'browser',
  write: false,
  plugins: [
    {
      name: 'stream-fixture',
      setup(b) {
        b.onResolve({ filter: /^loro-crdt\/base64$/ }, () => ({
          path: pathToFileURL(
            createRequire(import.meta.url).resolve('loro-crdt/base64'),
          ).href,
          external: true,
        }));
        b.onResolve({ filter: /^@loro-dev\/streams-client$/ }, (args) => {
          if (args.namespace === 'fixture') return undefined;
          return { path: 'fake', namespace: 'fixture' };
        });
        b.onLoad({ filter: /.*/, namespace: 'fixture' }, () => ({
          contents: `
            export * from ${JSON.stringify(realStreamsClientPath)};
            import { StreamsClient as RealStreamsClient } from ${JSON.stringify(realStreamsClientPath)};
            export class StreamsClient {
              constructor(args) {
                const url = typeof args?.url === 'string' ? decodeURIComponent(args.url) : '';
                if (url.includes(':sh:')) return new RealStreamsClient(args);
                return new globalThis.__androidStream(args);
              }
            }
          `,
          resolveDir: '/',
        }));
      },
    },
  ],
});
const runtime = await import(
  `data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`
);
const ok = (result = {}) => ({ ok: true, result });
const args = {
  id: '22222222-2222-4222-8222-222222222222',
  sessionId: 's',
  machineId: 'm',
  userId: 'u',
  text: 'hello',
  cliType: 'builtin',
  agentType: 'codex',
  modelId: 'model',
};

function createMemoryLocalStorage() {
  const data = new Map();
  return {
    getItem(key) {
      return data.has(key) ? data.get(key) : null;
    },
    setItem(key, value) {
      data.set(key, String(value));
    },
    removeItem(key) {
      data.delete(key);
    },
    clear() {
      data.clear();
    },
  };
}

const textEncoder = new TextEncoder();
const streamOffset = (bytes) => String(bytes).padStart(20, '0');

function encodeStreamsFramedChunk(items) {
  let total = 0;
  const parts = [];
  for (const item of items) {
    const prefix = encodeUvarU64(BigInt(item.byteLength));
    parts.push(prefix, item);
    total += prefix.byteLength + item.byteLength;
  }
  const out = new Uint8Array(total);
  let pos = 0;
  for (const part of parts) {
    out.set(part, pos);
    pos += part.byteLength;
  }
  return out;
}

function decodeStreamsFramedChunk(bytes) {
  const items = [];
  let pos = 0;
  while (pos < bytes.byteLength) {
    let value = 0;
    let shift = 0;
    while (pos < bytes.byteLength) {
      const byte = bytes[pos++];
      value += (byte & 0x7f) * 2 ** shift;
      if ((byte & 0x80) === 0) break;
      shift += 7;
    }
    items.push(bytes.slice(pos, pos + value));
    pos += value;
  }
  return items;
}

function backwardHistoryPage(messages, opts = {}) {
  const chunks = [Uint8Array.of(1)];
  let totalBytes = 0;
  for (const message of messages) {
    const length = encodeUvarU64(BigInt(message.byteLength));
    chunks.push(Uint8Array.of(0), length, message);
    totalBytes += message.byteLength;
  }
  const bodyLen = chunks.reduce((sum, chunk) => sum + chunk.byteLength, 0);
  const body = new Uint8Array(bodyLen);
  let pos = 0;
  for (const chunk of chunks) {
    body.set(chunk, pos);
    pos += chunk.byteLength;
  }
  const prevOffset = opts.prevOffset ?? 0;
  const endOffset = opts.endOffset ?? prevOffset + totalBytes;
  const atStart = opts.atStart ?? true;
  const atRetainedStart = opts.atRetainedStart ?? atStart;
  return new Response(body, {
    status: 200,
    headers: {
      'content-type': 'application/vnd.loro-streams.frames',
      'stream-prev-offset': streamOffset(prevOffset),
      'stream-end-offset': streamOffset(endOffset),
      'stream-at-start': atStart ? 'true' : 'false',
      'stream-at-retained-start': atRetainedStart ? 'true' : 'false',
    },
  });
}

function sseControlStream(nextOffset, signal, onRegister, initialBodies = []) {
  const stream = new ReadableStream({
    start(controller) {
      let closed = false;
      const close = () => {
        if (closed) return;
        closed = true;
        try {
          controller.close();
        } catch {}
      };
      const push = (body, updatedOffset) => {
        if (closed) return;
        try {
          controller.enqueue(
            textEncoder.encode(
              `event: data\ndata: ${Buffer.from(body).toString('base64')}\n\nevent: control\ndata: ${JSON.stringify({ streamNextOffset: updatedOffset, upToDate: true })}\n\n`,
            ),
          );
        } catch {}
      };
      onRegister?.({ close, push });
      for (const body of initialBodies) {
        controller.enqueue(
          textEncoder.encode(
            `event: data\ndata: ${Buffer.from(body).toString('base64')}\n\n`,
          ),
        );
      }
      controller.enqueue(
        textEncoder.encode(
          `event: control\ndata: ${JSON.stringify({ streamNextOffset: nextOffset, upToDate: true })}\n\n`,
        ),
      );
      if (signal?.aborted) {
        close();
        return;
      }
      signal?.addEventListener('abort', close, { once: true });
    },
  });
  return new Response(stream, {
    status: 200,
    headers: {
      'content-type': 'text/event-stream',
      'stream-sse-data-encoding': 'base64',
    },
  });
}

function createMockRoostStreamsServer() {
  let existed = false;
  let readOnlyPosts = false;
  const chunks = [];
  let totalBytes = 0;
  const postedBatches = [];
  const sseHandles = new Set();

  const appendRawBody = (raw) => {
    existed = true;
    const startOffset = totalBytes;
    totalBytes += raw.byteLength;
    chunks.push({
      index: chunks.length,
      startOffset,
      endOffset: totalBytes,
      body: raw,
    });
    const nextOffset = streamOffset(totalBytes);
    for (const handle of sseHandles) handle.push(raw, nextOffset);
    return startOffset;
  };

  const handleFetch = async (input, init = {}) => {
    const urlStr = typeof input === 'string' ? input : input.url;
    const method = (
      init.method ?? (input instanceof Request ? input.method : 'GET')
    ).toUpperCase();
    const url = new URL(urlStr);

    if (method === 'HEAD') {
      if (!existed) return new Response(null, { status: 404 });
      return new Response(null, {
        status: 200,
        headers: {
          'content-type': 'application/octet-stream',
          'stream-next-offset': streamOffset(totalBytes),
        },
      });
    }
    if (method === 'PUT') {
      if (readOnlyPosts) {
        return new Response(JSON.stringify({ code: 'space_read_only' }), {
          status: 403,
          headers: {
            'content-type': 'application/json',
            'stream-error-code': 'space_read_only',
          },
        });
      }
      const already = existed;
      existed = true;
      return new Response(null, {
        status: already ? 200 : 201,
        headers: { 'stream-next-offset': streamOffset(totalBytes) },
      });
    }
    if (method === 'POST') {
      if (readOnlyPosts) {
        return new Response(JSON.stringify({ code: 'space_read_only' }), {
          status: 403,
          headers: {
            'content-type': 'application/json',
            'stream-error-code': 'space_read_only',
          },
        });
      }
      if (!existed) return new Response(null, { status: 404 });
      const raw =
        init.body instanceof Uint8Array
          ? new Uint8Array(init.body)
          : init.body instanceof ArrayBuffer
            ? new Uint8Array(init.body)
            : new Uint8Array(await new Response(init.body).arrayBuffer());
      const startOffset = appendRawBody(raw);
      postedBatches.push(decodeStreamsFramedChunk(raw));
      return new Response(null, {
        status: 204,
        headers: {
          'stream-prev-offset': streamOffset(startOffset),
          'stream-next-offset': streamOffset(totalBytes),
        },
      });
    }
    if (method === 'GET') {
      if (!existed) return new Response(null, { status: 404 });
      if (url.searchParams.get('direction') === 'backward') {
        const beforeParam = url.searchParams.get('before');
        const before =
          beforeParam !== null ? Number(beforeParam) : totalBytes;
        let target;
        for (let i = chunks.length - 1; i >= 0; i -= 1) {
          if (chunks[i].endOffset <= before) {
            target = chunks[i];
            break;
          }
        }
        if (!target) {
          return backwardHistoryPage([], {
            prevOffset: 0,
            endOffset: 0,
            atStart: true,
          });
        }
        return backwardHistoryPage([target.body], {
          prevOffset: target.startOffset,
          endOffset: target.endOffset,
          atStart: target.index === 0,
        });
      }
      if (url.searchParams.get('live') === 'sse') {
        const sseOffset = url.searchParams.get('offset');
        const requestedSse =
          sseOffset && sseOffset !== 'now' && sseOffset !== '-1'
            ? Number(sseOffset)
            : totalBytes;
        const initialBodies =
          sseOffset && sseOffset !== 'now'
            ? chunks
                .filter((chunk) => chunk.startOffset >= requestedSse)
                .map((chunk) => chunk.body)
            : [];
        return sseControlStream(
          streamOffset(totalBytes),
          init.signal,
          (handle) => {
            sseHandles.add(handle);
          },
          initialBodies,
        );
      }
      const offsetParam = url.searchParams.get('offset');
      const requestedFrom =
        offsetParam && offsetParam !== '-1' ? Number(offsetParam) : 0;
      const pending = chunks.filter(
        (chunk) => chunk.startOffset >= requestedFrom,
      );
      const body = new Uint8Array(
        pending.reduce((sum, chunk) => sum + chunk.body.byteLength, 0),
      );
      let pos = 0;
      for (const chunk of pending) {
        body.set(chunk.body, pos);
        pos += chunk.body.byteLength;
      }
      return new Response(body, {
        status: 200,
        headers: {
          'content-type': 'application/octet-stream',
          'stream-next-offset': streamOffset(totalBytes),
          'stream-up-to-date': 'true',
        },
      });
    }
    return new Response(null, { status: 405 });
  };

  return {
    postedBatches,
    appendItems(items) {
      appendRawBody(encodeStreamsFramedChunk(items));
    },
    setReadOnlyPosts(value) {
      readOnlyPosts = value;
    },
    markExists() {
      existed = true;
    },
    handleFetch,
  };
}

async function fixture({
  sessionId = 's',
  failAt,
  target,
  owner,
  readControl,
  observe,
  roostServer,
} = {}) {
  const prevIdb = globalThis.indexedDB;
  const prevKeyRange = globalThis.IDBKeyRange;
  const prevStorage = globalThis.localStorage;
  const prevFetch = globalThis.fetch;
  globalThis.indexedDB = new IDBFactory();
  globalThis.IDBKeyRange = IDBKeyRange;
  globalThis.localStorage = createMemoryLocalStorage();
  if (roostServer) {
    globalThis.fetch = roostServer.handleFetch;
  }

  const doc = new LoroDoc();
  const calls = [];
  const replies = new Map();
  globalThis.__androidStream = class {
    constructor({ url }) {
      this.url = decodeURIComponent(url);
    }
    async bootstrap() {
      return ok({
        snapshotOffset: '1',
        nextOffset: '1',
        upToDate: true,
        snapshot: { body: doc.export({ mode: 'snapshot' }) },
        updates: [],
      });
    }
    async create() {
      calls.push('reply-stream');
      return ok();
    }
    async append({ part }) {
      if (this.url.includes(':rpc:req:')) {
        calls.push('rpc');
        const request = JSON.parse(part.body);
        if (failAt === 'rpc') throw new Error('lost_ack');
        replies.set(request.replyTo, request);
      } else {
        calls.push('history');
        if (failAt === 'history-unsaved') throw new Error('network_error');
        doc.import(part.body.subarray(4));
        if (failAt === 'history') throw new Error('lost_ack');
      }
      return ok();
    }
    async readOnce({ signal, live } = {}) {
      if (this.url.includes(':rpc:res:')) {
        const request = replies.get(this.url.split('/ds/lody/')[1]);
        const result = owner
          ? await owner(request, signal)
          : { result: { accepted: true } };
        return ok({
          nextOffset: '1',
          payload: {
            body: new TextEncoder().encode(
              JSON.stringify({ id: request.id, ...result }),
            ),
          },
        });
      }
      if (this.url.endsWith(`:s:${sessionId}`)) {
        const read = readControl?.();
        if (read) return read;
        if (!live) return ok({ nextOffset: '1', upToDate: true, closed: false });
      }
      return new Promise((_resolve, reject) =>
        signal?.addEventListener('abort', () => reject(new Error('cancelled')), {
          once: true,
        }),
      );
    }
  };
  let ready;
  const opened = new Promise((resolve) => {
    ready = resolve;
  });
  const resolver = target
    ? () => ({
        accountId: 'u',
        protocolSupported: true,
        ...target,
      })
    : undefined;
  const getGrant = async () => ({
    token: 'fixture',
    gatewayBaseUrl: 'https://x.invalid',
  });
  const emit = (event) => {
    if (event.session && JSON.parse(event.session).status === 'live') ready();
    observe?.(event);
  };
  const markDispatch = async () => {
    calls.push('dispatch-pointer');
    if (failAt === 'dispatch-pointer') throw new Error('meta_failed');
  };
  const reopen = () =>
    runtime.openSession(
      sessionId,
      'w',
      getGrant,
      emit,
      markDispatch,
      true,
      resolver,
    );
  await reopen();
  await opened;
  return {
    doc,
    calls,
    getGrant,
    reopen,
    async close() {
      runtime.stopSessions();
      // One reply stream is shared per machine; each fixture counts its own.
      runtime.resetSharedRpcReplies();
      doc.free();
      delete globalThis.__androidStream;
      globalThis.indexedDB = prevIdb;
      globalThis.IDBKeyRange = prevKeyRange;
      globalThis.localStorage = prevStorage;
      globalThis.fetch = prevFetch;
      await runtime.suspendAllMobileRoostReplicas();
    },
  };
}

for (const [failure, expected, rpcAccepted] of [
  [undefined, 'accepted', undefined],
  ['history', 'unknown', undefined],
  ['dispatch-pointer', 'uploaded', undefined],
  ['rpc', 'accepted', false],
]) {
  test(`Loro send preserves durable ordering and does not replay after ${failure ?? 'success'}`, async () => {
    const f = await fixture({ failAt: failure });
    try {
      const result = await runtime.sendTurn(args);
      const duplicate = await runtime.sendTurn(args);
      assert.equal(result.state, expected);
      assert.equal(result.rpcAccepted, rpcAccepted);
      assert.equal(duplicate.state, 'unknown');
      assert.equal(f.doc.toJSON().history[0].items[0].text, 'hello');
      const expectedCalls =
        failure === 'history'
          ? ['history']
          : failure === 'dispatch-pointer'
            ? ['history', 'dispatch-pointer', 'reply-stream']
            : ['history', 'dispatch-pointer', 'reply-stream', 'rpc'];
      assert.deepEqual(f.calls, expectedCalls);
    } finally {
      await f.close();
    }
  });
}

test('Loro staging fork keeps local doc clean on unsaved upload and recovery returns deterministic states', async () => {
  let latestEnvelope = null;
  const f = await fixture({
    failAt: 'history-unsaved',
    observe(event) {
      if (event.type === 'session') latestEnvelope = JSON.parse(event.session);
    },
  });
  try {
    const failed = await runtime.sendTurn(args);
    assert.equal(failed.state, 'unknown');
    assert.deepEqual(
      latestEnvelope?.entries ?? [],
      [],
      'unconfirmed write must not pollute local transcript projection',
    );
    const duplicate = await runtime.sendTurn(args);
    assert.equal(duplicate.state, 'unknown');
    assert.equal(duplicate.reason, 'turn_already_exists');
    const recovered = await runtime.actOnPendingInput(
      's',
      args.id,
      'retry',
      () => ({ userId: 'u', machineId: 'm', latestUserMsgId: null }),
    );
    assert.deepEqual(recovered, { state: 'not_saved' });
    const tombstoned = await runtime.actOnPendingInput(
      's',
      args.id,
      'retry',
      () => ({ userId: 'u', machineId: 'm', missingHistory: true }),
    );
    assert.deepEqual(tombstoned, { state: 'terminal' });
  } finally {
    await f.close();
  }
});

test('Android Roost waits for control-stream recovery even after :sh: history catches up', { timeout: 10_000 }, async (t) => {
  const roostServer = createMockRoostStreamsServer();
  roostServer.markExists();
  const blocked = Promise.withResolvers();
  const recovered = Promise.withResolvers();
  const retrying = Promise.withResolvers();
  const synced = Promise.withResolvers();
  let polls = 0;
  let controlUnavailable = false;
  let latest;
  const earlySync = [];

  const f = await fixture({
    sessionId: 's-recovery',
    target: { backend: 'roost', machineId: 'm', protocolSupported: true },
    roostServer,
    readControl: () => [blocked, recovered][polls++]?.promise,
    observe(event) {
      if (event.type !== 'session') return;
      latest = JSON.parse(event.session);
      if (controlUnavailable) {
        if (event.synced) earlySync.push(latest.status);
        if (latest.status === 'syncing' && latest.reason === 'network_error') {
          retrying.resolve();
        }
      } else if (
        event.synced &&
        latest.entries.some((entry) => entry.id === 'peer-turn-1')
      ) {
        synced.resolve();
      }
    },
  });
  const peerAbort = new AbortController();
  t.after(async () => {
    peerAbort.abort();
    recovered.resolve({ ok: false, result: { code: 'cancelled' } });
    await f.close();
  });

  controlUnavailable = true;
  blocked.resolve({ ok: false, result: { code: 'network_error' } });
  await retrying.promise;

  // A peer device writes directly to :sh: while Android's :s: control stream is retrying.
  const peerSeed = new Uint8Array(32).fill(7);
  const peer = runtime.createUpstreamRoostHistory({
    accountId: 'peer',
    workspaceId: 'w',
    sessionId: 's-recovery',
    getGrant: f.getGrant,
    signal: peerAbort.signal,
    dbName: 'lody-android-peer-recovery-test',
    deviceSeed: peerSeed,
  });
  await peer.acceptUserTurn({
    id: 'peer-turn-1',
    role: 'user',
    status: 'completed',
    timestamp: '2026-11-01T00:00:01.000Z',
    items: [{ itemId: 'p1', type: 'text', text: 'From peer device' }],
  });
  assert.equal(await peer.waitForUploadAck(5_000), true);
  peer.dispose();

  for (let i = 0; i < 100 && !latest?.entries?.some((e) => e.id === 'peer-turn-1'); i += 1) {
    await new Promise((resolve) => setTimeout(resolve, 25));
  }
  assert.equal(latest.entries.some((e) => e.id === 'peer-turn-1'), true);
  assert.equal(latest.status, 'syncing');
  assert.equal(latest.sendReady, false);
  assert.equal(latest.controlReady, false);
  assert.deepEqual(earlySync, []);

  controlUnavailable = false;
  recovered.resolve(ok({ nextOffset: '2', upToDate: true, closed: false }));
  await synced.promise;
  assert.equal(latest.status, 'live');
  assert.equal(latest.sendReady, true);
  assert.equal(latest.controlReady, true);
});

test('Android Roost 0.4.0 writes user turns directly to :sh:, marks dispatch, and refuses v4 daemons', async () => {
  const roostServer = createMockRoostStreamsServer();
  roostServer.markExists();
  const f = await fixture({
    sessionId: 's-send',
    target: { backend: 'roost', machineId: 'm', protocolSupported: true },
    roostServer,
    failAt: 'rpc',
  });
  try {
    const sent = await runtime.sendTurn({
      ...args,
      sessionId: 's-send',
      id: '44444444-4444-4444-8444-444444444441',
    });
    assert.equal(sent.state, 'accepted');
    assert.equal(sent.rpcAccepted, false);
    assert.ok(roostServer.postedBatches.length > 0);
    assert.deepEqual(f.doc.toJSON().history ?? [], []);
    assert.ok(f.calls.includes('dispatch-pointer'));
  } finally {
    await f.close();
  }

  // v4 daemon refusal happens before any :sh: write.
  const v4Server = createMockRoostStreamsServer();
  v4Server.markExists();
  const v4 = await fixture({
    sessionId: 's-v4',
    target: { backend: 'roost', machineId: 'm', protocolSupported: false },
    roostServer: v4Server,
  });
  try {
    const refused = await runtime.sendTurn({
      ...args,
      sessionId: 's-v4',
      id: '44444444-4444-4444-8444-444444444442',
    });
    assert.equal(refused.state, 'not_sent');
    assert.equal(refused.reason, 'roost_input_unsupported');
    assert.equal(v4Server.postedBatches.length, 0);
  } finally {
    await v4.close();
  }
});

test('Android Roost 0.4.0 RetryPendingInput repairs missing dispatch pointer without overwriting newer turns', async () => {
  const roostServer = createMockRoostStreamsServer();
  roostServer.markExists();
  const f = await fixture({
    sessionId: 's-retry',
    target: { backend: 'roost', machineId: 'm', protocolSupported: true },
    roostServer,
  });
  const peerAbort = new AbortController();
  try {
    const olderId = '55555555-5555-4555-8555-555555555551';
    const newerId = '55555555-5555-4555-8555-555555555552';
    const peer = runtime.createUpstreamRoostHistory({
      accountId: 'peer',
      workspaceId: 'w',
      sessionId: 's-retry',
      getGrant: f.getGrant,
      signal: peerAbort.signal,
      dbName: 'lody-android-peer-retry-test',
      deviceSeed: new Uint8Array(32).fill(9),
    });
    await peer.acceptUserTurn({
      id: olderId,
      role: 'user',
      status: 'pending',
      timestamp: '2026-11-01T00:00:01.000Z',
      items: [{ itemId: 'o1', type: 'text', text: 'first' }],
    });
    await peer.acceptUserTurn({
      id: newerId,
      role: 'user',
      status: 'pending',
      timestamp: '2026-11-01T00:00:02.000Z',
      items: [{ itemId: 'n1', type: 'text', text: 'second' }],
    });
    assert.equal(await peer.waitForUploadAck(5_000), true);
    peer.dispose();
    f.calls.length = 0;

    // Older turn must NOT overwrite a newer latestUserMsgId pointer.
    assert.deepEqual(
      await runtime.actOnPendingInput('s-retry', olderId, 'retry', () => ({
        userId: 'u',
        machineId: 'm',
        latestUserMsgId: newerId,
      })),
      { state: 'accepted' },
    );
    assert.deepEqual(f.calls.filter((c) => c === 'dispatch-pointer'), []);

    // Newer turn repairs an older latestUserMsgId pointer.
    assert.deepEqual(
      await runtime.actOnPendingInput('s-retry', newerId, 'retry', () => ({
        userId: 'u',
        machineId: 'm',
        latestUserMsgId: olderId,
      })),
      { state: 'accepted' },
    );
    assert.deepEqual(f.calls.filter((c) => c === 'dispatch-pointer'), ['dispatch-pointer']);

    // Absent turn reports not_saved so native Outbox can safely retry.
    assert.deepEqual(
      await runtime.actOnPendingInput('s-retry', '55555555-5555-4555-8555-555555555553', 'retry', () => ({
        userId: 'u',
        machineId: 'm',
        latestUserMsgId: newerId,
      })),
      { state: 'not_saved' },
    );
  } finally {
    peerAbort.abort();
    await f.close();
  }
});

test('Android Roost 0.4.0 surfaces 403 space_read_only as workspace_read_only and latches writeBlocked', async () => {
  const roostServer = createMockRoostStreamsServer();
  roostServer.markExists();
  roostServer.setReadOnlyPosts(true);
  let latest;
  const f = await fixture({
    sessionId: 's-ro',
    target: { backend: 'roost', machineId: 'm', protocolSupported: true },
    roostServer,
    observe(event) {
      if (event.type === 'session') latest = JSON.parse(event.session);
    },
  });
  try {
    const firstBlocked = await runtime.sendTurn({
      ...args,
      sessionId: 's-ro',
      id: '66666666-6666-4666-8666-666666666661',
    });
    assert.equal(firstBlocked.state, 'unknown');
    assert.equal(firstBlocked.reason, 'workspace_read_only');
    assert.equal(latest.historySync?.writeBlocked, true);
    assert.equal(latest.status, 'live');
    const postsAfterLatch = roostServer.postedBatches.length;
    const secondBlocked = await runtime.sendTurn({
      ...args,
      sessionId: 's-ro',
      id: '66666666-6666-4666-8666-666666666662',
    });
    assert.equal(secondBlocked.state, 'not_sent');
    assert.equal(secondBlocked.reason, 'workspace_read_only');
    assert.equal(roostServer.postedBatches.length, postsAfterLatch);
  } finally {
    await f.close();
  }
});
