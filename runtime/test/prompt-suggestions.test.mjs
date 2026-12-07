import test from 'node:test';
import assert from 'node:assert/strict';
import {build} from 'esbuild';
import {mkdir, rm, writeFile} from 'node:fs/promises';
import {EphemeralStore} from 'loro-crdt';
import {decodeClientFrame, encodeServerFrame} from '@loro-dev/streams-client';
import {createReadAccess} from '../src/read-access.mjs';

async function loadBuiltModule(streamsWs = false) {
  const root = new URL('../', import.meta.url).pathname;
  const result = await build({
    absWorkingDir: root,
    entryPoints: ['src/prompt-suggestions.mjs'],
    bundle: true,
    packages: 'external',
    format: 'esm',
    platform: 'node',
    write: false,
    define: {LODY_MOBILE_STREAMS_WS: JSON.stringify(streamsWs)},
  });
  const dir = `${root}node_modules/.cache/lody-android-tests`;
  await mkdir(dir, {recursive: true});
  const file = `${dir}/prompt-suggestions-${streamsWs ? 'ws' : 'http'}-${process.pid}-${Date.now()}.mjs`;
  await writeFile(file, result.outputFiles[0].text);
  try {
    return await import(file);
  } finally {
    await rm(file, {force: true});
  }
}

test('promptSuggestionsURL routes to presence shard when shardHostSuffix is valid', async () => {
  const {promptSuggestionsURL} = await loadBuiltModule(false);
  assert.equal(
    promptSuggestionsURL({gatewayBaseUrl: 'https://api.streams.example.org', shardHostSuffix: 'streams.example.org'}, 'ws_1'),
    'https://presence.streams.example.org/ds/lody/ws_1%3Ameta?ephemeral=prompt-suggestions',
  );
  assert.equal(
    promptSuggestionsURL({gatewayBaseUrl: 'https://streams.example.org/'}, 'ws_1'),
    'https://streams.example.org/ds/lody/ws_1%3Ameta?ephemeral=prompt-suggestions',
  );
});

test('activePromptSuggestions validates schema, key binding, bounds and sorts deterministically', async () => {
  const {activePromptSuggestions, promptSuggestionKey} = await loadBuiltModule(false);
  const keyB = promptSuggestionKey('m/2', 's:b');
  const keyA = promptSuggestionKey('m1', 's1');
  const keyFailed = promptSuggestionKey('m1', 's2');
  const keyNull = promptSuggestionKey('m1', 's3');
  const keyBlank = promptSuggestionKey('m1', 's4');
  const keyOversize = promptSuggestionKey('m1', 's5');
  const states = {
    [keyB]: {
      machineId: 'm/2',
      sessionId: 's:b',
      sourceTurnId: 'turn-1',
      suggestionId: 'sug-1',
      result: {type: 'completed', text: 'Run unit tests'},
    },
    [keyA]: {
      machineId: 'm1',
      sessionId: 's1',
      result: {type: 'completed', text: 'Explain the diff'},
    },
    // Key mismatch must be ignored so one session cannot spoof another.
    [promptSuggestionKey('m1', 'spoofed')]: {
      machineId: 'm1',
      sessionId: 'real',
      result: {type: 'completed', text: 'Should be ignored'},
    },
    [keyFailed]: {
      machineId: 'm1',
      sessionId: 's2',
      result: {type: 'failed'},
    },
    [keyNull]: {
      machineId: 'm1',
      sessionId: 's3',
      result: {type: 'completed', text: null},
    },
    [keyBlank]: {
      machineId: 'm1',
      sessionId: 's4',
      result: {type: 'completed', text: '   \n\t '},
    },
    [keyOversize]: {
      machineId: 'm1',
      sessionId: 's5',
      result: {type: 'completed', text: 'x'.repeat(16_385)},
    },
    badShape: null,
  };

  assert.deepEqual(activePromptSuggestions(states), [
    {machineId: 'm/2', sessionId: 's:b', text: 'Run unit tests'},
    {machineId: 'm1', sessionId: 's1', text: 'Explain the diff'},
  ]);
});

test('watchPromptSuggestions joins prompt-suggestions read-only over the gated socket and releases on stop', async t => {
  const {watchPromptSuggestions, promptSuggestionKey, PROMPT_SUGGESTION_TTL_MS} = await loadBuiltModule(true);
  const config = {gatewayBaseUrl: 'https://streams.example.org', workspaceId: 'workspace'};
  const sent = [], natives = [];
  let activeAlias;
  class NativeWebSocket {
    constructor(url) {
      this.url = url;
      this.protocol = 'loro-ds-v1.1';
      this.closed = false;
      natives.push(this);
      queueMicrotask(() => this.onopen?.({}));
    }
    push(frame) {
      const data = encodeServerFrame(frame, true).slice().buffer;
      queueMicrotask(() => this.closed || this.onmessage?.({data}));
    }
    send(data) {
      const frame = decodeClientFrame(data, true);
      sent.push(frame);
      if (frame.type === 'auth') {
        this.push({type: 'auth_ok', reqId: frame.reqId, expiresAtUnixSec: BigInt(Math.floor(Date.now() / 1000) + 3600)});
      }
      if (frame.type === 'eph_join') {
        activeAlias = frame.alias;
        this.push({type: 'eph_join_ok', alias: frame.alias});
        const store = new EphemeralStore(PROMPT_SUGGESTION_TTL_MS);
        store.set(promptSuggestionKey('m1', 's1'), {
          machineId: 'm1',
          sessionId: 's1',
          result: {type: 'completed', text: 'Run tests and check lint'},
        });
        this.push({type: 'eph_data', alias: frame.alias, isBootstrap: true, payload: store.encodeAll()});
        store.destroy();
      }
      if (frame.type === 'leave') {
        this.push({type: 'left', alias: frame.alias, serverInitiated: false});
      }
    }
    close(code) {
      this.closed = true;
      this.onclose?.({code: code ?? 1000});
    }
  }

  const access = createReadAccess(
    async () => new Response(null, {status: 426, headers: {'Sec-WebSocket-Protocol': 'loro-ds-v1.1'}}),
    () => {},
    {NativeWebSocket},
  );
  access.configure(config);
  const previous = {fetch: globalThis.fetch, WebSocket: globalThis.WebSocket};
  globalThis.fetch = access.fetch;
  globalThis.WebSocket = access.WebSocket;
  const published = [];
  const stop = watchPromptSuggestions(
    'workspace',
    async () => ({token: 'grant', gatewayBaseUrl: config.gatewayBaseUrl}),
    value => published.push(value),
  );
  t.after(() => {
    stop();
    Object.assign(globalThis, previous);
  });

  for (let i = 0; i < 2000 && (published.at(-1)?.length ?? 0) === 0; i++) {
    await new Promise(resolve => setTimeout(resolve, 0));
  }
  assert.deepEqual(published.at(-1), [
    {machineId: 'm1', sessionId: 's1', text: 'Run tests and check lint'},
  ]);
  assert.equal(natives[0].closed, false);
  assert.deepEqual(
    sent.filter(frame => frame.type.startsWith('eph')).map(frame => [frame.type, frame.stream, frame.channel]),
    [['eph_join', 'lody/workspace:meta', 'prompt-suggestions']],
  );

  // Live update replaces the suggestion text.
  const nextStore = new EphemeralStore(PROMPT_SUGGESTION_TTL_MS);
  nextStore.set(promptSuggestionKey('m1', 's1'), {
    machineId: 'm1',
    sessionId: 's1',
    result: {type: 'completed', text: 'Commit the changes'},
  });
  natives[0].push({type: 'eph_data', alias: activeAlias, isBootstrap: false, payload: nextStore.encodeAll()});
  nextStore.destroy();

  for (let i = 0; i < 2000 && published.at(-1)?.[0]?.text !== 'Commit the changes'; i++) {
    await new Promise(resolve => setTimeout(resolve, 0));
  }
  assert.deepEqual(published.at(-1), [
    {machineId: 'm1', sessionId: 's1', text: 'Commit the changes'},
  ]);

  stop();
  for (let i = 0; i < 2000 && !natives[0].closed; i++) {
    await new Promise(resolve => setTimeout(resolve, 0));
  }
  assert.equal(natives[0].closed, true);
  assert.deepEqual(published.at(-1), []);
});
