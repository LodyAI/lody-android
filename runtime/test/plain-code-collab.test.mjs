import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { build } from 'esbuild';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const runtimeRoot = path.dirname(fileURLToPath(new URL('../package.json', import.meta.url)));

async function loadPlainCodeCollab() {
  const bundle = await build({
    stdin: {
      contents: "export { plainCodeCollab, resetPlainCodeCollab } from './plain-code-collab.ts';",
      resolveDir: path.join(runtimeRoot, 'vendor/cloud-runtime/src/runtime'),
      loader: 'ts',
    },
    bundle: true,
    format: 'esm',
    platform: 'node',
    write: false,
  });
  return import(`data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`);
}

const { plainCodeCollab, resetPlainCodeCollab } = await loadPlainCodeCollab();

function makeState(overrides = {}) {
  return {
    workspace: 'ws-1',
    userId: 'user-1',
    workspaceMode: 'plaintext',
    ...overrides,
  };
}

const VALID_HOST = 'a'.repeat(32);

test('plainCodeCollab allows teammate (omitted context) and explicit null context to fall back to legacy while denying absent machines', async () => {
  const state = makeState();
  const broker = async (kind) => {
    assert.equal(kind, 'rpcContext');
    return JSON.stringify({
      machines: [
        { machineId: 'm-teammate' },
        { machineId: 'm-null', context: null },
      ],
    });
  };

  const teammateCtx = await plainCodeCollab(state, broker, 'm-teammate').context();
  assert.equal(teammateCtx, undefined);

  const nullCtx = await plainCodeCollab(state, broker, 'm-null').context();
  assert.equal(nullCtx, undefined);

  await assert.rejects(
    () => plainCodeCollab(state, broker, 'm-absent').context(),
    (err) => err?.message === 'permission_denied' && err?.code === 'permission_denied',
  );
  resetPlainCodeCollab(state);
});

test('plainCodeCollab resolves partial capability subsets and implies browse/diffList', async () => {
  const state = makeState();
  const broker = async () =>
    JSON.stringify({
      machines: [
        {
          machineId: 'm-files-only',
          context: {
            hostInstance: VALID_HOST,
            capabilityGeneration: 2,
            capabilities: { codeCollabV3StreamsFiles: 1 },
          },
        },
        {
          machineId: 'm-diff-only',
          context: {
            hostInstance: VALID_HOST,
            capabilityGeneration: 3,
            capabilities: { codeCollabV3StreamsDiff: 1 },
          },
        },
      ],
    });

  const filesOnly = await plainCodeCollab(state, broker, 'm-files-only').context();
  assert.deepEqual(filesOnly?.capabilities, {
    codeCollabV3StreamsBrowse: 1,
    codeCollabV3StreamsFiles: 1,
  });

  const diffOnly = await plainCodeCollab(state, broker, 'm-diff-only').context();
  assert.deepEqual(diffOnly?.capabilities, {
    codeCollabV3StreamsDiffList: 1,
    codeCollabV3StreamsDiff: 1,
  });

  // Empty capabilities object must be rejected as invalid context.
  const badState = makeState();
  const badBroker = async () =>
    JSON.stringify({
      machines: [
        {
          machineId: 'm-empty-caps',
          context: {
            hostInstance: VALID_HOST,
            capabilityGeneration: 1,
            capabilities: {},
          },
        },
      ],
    });
  await assert.rejects(
    () => plainCodeCollab(badState, badBroker, 'm-empty-caps').context(),
    /rpc_identity_unavailable/,
  );
  resetPlainCodeCollab(state);
  resetPlainCodeCollab(badState);
});

test('plainCodeCollab records admittedV3 and refuses silent downgrade when a later directory refresh drops context', async () => {
  const realNow = Date.now;
  let now = 1_000_000;
  Date.now = () => now;
  try {
    const state = makeState();
    let call = 0;
    const broker = async () => {
      call += 1;
      if (call === 1) {
        return JSON.stringify({
          machines: [
            {
              machineId: 'm-1',
              context: {
                hostInstance: VALID_HOST,
                capabilityGeneration: 1,
                capabilities: { codeCollabV3StreamsFiles: 1 },
              },
            },
          ],
        });
      }
      return JSON.stringify({
        machines: [{ machineId: 'm-1', context: null }],
      });
    };

    const first = await plainCodeCollab(state, broker, 'm-1').context();
    assert.equal(first?.hostInstance, VALID_HOST);

    // Advance past the 120s directory cache TTL so a fresh directory is fetched.
    now += 121_000;
    await assert.rejects(
      () => plainCodeCollab(state, broker, 'm-1').context(),
      (err) => err?.message === 'permission_denied' && err?.code === 'permission_denied',
    );
    assert.equal(call, 2);
    resetPlainCodeCollab(state);
  } finally {
    Date.now = realNow;
  }
});

test('handlers/content readFileChunk checks codeCollabV3StreamsFiles === 1 for cc3 revisions', async () => {
  const bundle = await build({
    stdin: {
      contents: `
        export { registerContent } from './content.ts';
        export { setNextFilesContext } from './context.ts';
        export { readFileChunkCalls } from '../files';
      `,
      resolveDir: path.join(runtimeRoot, 'vendor/cloud-runtime/src/runtime/handlers'),
      loader: 'ts',
    },
    bundle: true,
    format: 'esm',
    platform: 'node',
    write: false,
    plugins: [
      {
        name: 'stub-content-deps',
        setup(b) {
          b.onResolve({ filter: /^\.\/context(?:\.ts)?$/ }, () => ({ path: 'stub:context', namespace: 'stub' }));
          b.onResolve({ filter: /^\.\.\/files$/ }, () => ({ path: 'stub:files', namespace: 'stub' }));
          b.onResolve({ filter: /^\.\.\/create-session$/ }, () => ({ path: 'stub:create-session', namespace: 'stub' }));
          b.onResolve({ filter: /^\.\.\/session$/ }, () => ({ path: 'stub:session', namespace: 'stub' }));
          b.onLoad({ filter: /^stub:context$/, namespace: 'stub' }, () => ({
            contents: `
              let nextFilesContext = null;
              export function setNextFilesContext(v) { nextFilesContext = v; }
              export function machineFor() { return nextFilesContext; }
            `,
            loader: 'js',
          }));
          b.onLoad({ filter: /^stub:files$/, namespace: 'stub' }, () => ({
            contents: `
              export const readFileChunkCalls = [];
              export async function readFileChunk(files, args) {
                readFileChunkCalls.push(args);
                return { status: 'ok', path: args.path, revision: args.revision ?? 'cc3.1', sizeBytes: 4, offset: args.offset, data: 'dGVzdA==' };
              }
              export async function fileDiff() { throw new Error('unused'); }
              export async function listDirectory() { throw new Error('unused'); }
              export async function readFile() { throw new Error('unused'); }
              export async function turnDiff() { throw new Error('unused'); }
              export async function workspaceChanges() { throw new Error('unused'); }
            `,
            loader: 'js',
          }));
          b.onLoad({ filter: /^stub:create-session$/, namespace: 'stub' }, () => ({
            contents: 'export function machineMeta() { return undefined; }',
            loader: 'js',
          }));
          b.onLoad({ filter: /^stub:session$/, namespace: 'stub' }, () => ({
            contents: 'export async function itemDetail() { return {}; }',
            loader: 'js',
          }));
        },
      },
    ],
  });
  const mod = await import(`data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`);
  const handlers = new Map();
  const channel = { handle: (name, fn) => handlers.set(name, fn) };
  mod.registerContent({ channel, state: {} });
  const readFileChunk = handlers.get('readFileChunk');

  // Diff-only plain v3 context lacks codeCollabV3StreamsFiles -> cc3. revision rejected as stale.
  mod.setNextFilesContext({
    plainV3: {
      context: async () => ({
        hostInstance: VALID_HOST,
        capabilityGeneration: 1,
        capabilities: { codeCollabV3StreamsDiff: 1, codeCollabV3StreamsDiffList: 1 },
      }),
    },
  });
  const diffOnlyRes = await readFileChunk({ sessionId: 's1', path: 'a.png', offset: 0, revision: 'cc3.rev1' });
  assert.deepEqual(diffOnlyRes, { status: 'error', path: 'a.png', code: 'stale' });
  assert.equal(mod.readFileChunkCalls.length, 0);

  // Files-capable plain v3 context proceeds to readFileChunk.
  mod.setNextFilesContext({
    plainV3: {
      context: async () => ({
        hostInstance: VALID_HOST,
        capabilityGeneration: 1,
        capabilities: { codeCollabV3StreamsFiles: 1, codeCollabV3StreamsBrowse: 1 },
      }),
    },
  });
  const okRes = await readFileChunk({ sessionId: 's1', path: 'a.png', offset: 65536, revision: 'cc3.rev1' });
  assert.equal(okRes.status, 'ok');
  assert.equal(mod.readFileChunkCalls.length, 1);
});

async function loadFilesRuntime() {
  const bundle = await build({
    stdin: {
      contents: `
        export { clearDiffCursors, listDirectory, readFile, readFileChunk, fileDiff } from './files.ts';
        export { registerE2eeRpcHandler } from './machine-rpc.ts';
      `,
      resolveDir: path.join(runtimeRoot, 'vendor/cloud-runtime/src/runtime'),
      loader: 'ts',
    },
    bundle: true,
    format: 'esm',
    platform: 'node',
    write: false,
  });
  return import(`data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`);
}

const filesRuntime = await loadFilesRuntime();

function sha256Digest(bytes) {
  return 'sha256:' + createHash('sha256').update(bytes).digest('hex');
}

function makeE2eeFileCtx(overrides = {}) {
  return {
    workspaceId: 'w-e2ee-test',
    machineId: 'm1',
    ownerSessionId: 's1',
    userId: 'u1',
    workspaceMode: 'e2ee',
    getGrant: async () => ({
      token: 'tok',
      gatewayBaseUrl: 'https://streams.test',
      encrypted: true,
    }),
    signal: new AbortController().signal,
    ...overrides,
  };
}

test('E2EE context_mismatch refresh persists across readFileChunk without escalating caps and clears on Meta catch-up or clearDiffCursors', async () => {
  filesRuntime.clearDiffCursors();
  const hostA = 'a'.repeat(32);
  const hostB = 'b'.repeat(32);
  const hostC = 'c'.repeat(32);
  const fullData = Buffer.concat([
    Buffer.alloc(65_536, 0x41),
    Buffer.alloc(1024, 0x42),
  ]);
  const baseCtx = makeE2eeFileCtx({
    workspaceId: 'w-e2ee-restart',
    e2eeV3Context: {
      hostInstance: hostA,
      capabilityGeneration: 1,
      capabilities: {
        codeCollabV3E2eeBrowse: 1,
        codeCollabV3E2eeFiles: 1,
      },
    },
  });
  const seenCalls = [];
  filesRuntime.registerE2eeRpcHandler({
    isWorkspaceEncrypted: (ws) => ws === 'w-e2ee-restart',
    supportsMethod: () => true,
    reset: () => {},
    send: async ({ method, params }) => {
      seenCalls.push(`${method}:${params.hostInstance ?? 'legacy'}`);
      if (method === 'code-collab/v3-query') {
        if (params.hostInstance === hostA) {
          return {
            result: {
              status: 'error',
              code: 'context_mismatch',
              hostInstance: hostB,
              capabilityGeneration: 2,
              capabilities: {
                codeCollabV3E2eeBrowse: 1,
                codeCollabV3E2eeFiles: 1,
                // Attempted escalation beyond trusted Meta must be intersected out.
                codeCollabV3E2eeDiff: 1,
              },
            },
          };
        }
        return {
          result: {
            status: 'ok',
            file: {
              handle: `fh-${params.hostInstance}`,
              version: 'v1',
              rawBytes: fullData.length,
              kind: 'text',
              blockBytes: 65_536,
            },
          },
        };
      }
      if (method === 'code-collab/v3-read') {
        const slice = fullData.subarray(params.offset, params.offset + params.length);
        return {
          result: {
            status: 'ok',
            blocks: [
              {
                version: 'v1',
                offset: params.offset,
                rawLength: slice.length,
                totalBytes: fullData.length,
                encoding: 'raw',
                encodedLength: slice.length,
                blockDigest: sha256Digest(slice),
                data: slice.toString('base64'),
              },
            ],
            nextOffset: null,
          },
        };
      }
      if (method === 'code-collab/open-current-diff') {
        return {
          result: {
            status: 'unavailable',
            path: params.path,
            reason: 'not_changed',
          },
        };
      }
      throw new Error(`unexpected method ${method}`);
    },
  });
  try {
    const chunk0 = await filesRuntime.readFileChunk(baseCtx, {
      sessionId: 's1',
      path: 'big.txt',
      offset: 0,
    });
    assert.equal(chunk0.status, 'ok');
    assert.equal(Buffer.from(chunk0.data, 'base64').length, 65_536);

    // Meta still carries stale hostA, yet chunk 1 reuses persisted hostB instead of failing stale.
    const chunk1 = await filesRuntime.readFileChunk(baseCtx, {
      sessionId: 's1',
      path: 'big.txt',
      offset: 65_536,
      revision: chunk0.revision,
    });
    assert.equal(chunk1.status, 'ok');
    assert.equal(Buffer.from(chunk1.data, 'base64').length, 1024);

    // Persisted override must NOT escalate codeCollabV3E2eeDiff beyond Meta's Browse/Files caps.
    const diffRes = await filesRuntime.fileDiff(baseCtx, {
      sessionId: 's1',
      path: 'big.txt',
    });
    assert.equal(diffRes.status, 'unavailable');
    assert.equal(diffRes.reason, 'not_changed');

    assert.deepEqual(seenCalls, [
      `code-collab/v3-query:${hostA}`,
      `code-collab/v3-query:${hostB}`,
      `code-collab/v3-read:${hostB}`,
      `code-collab/v3-read:${hostB}`,
      'code-collab/open-current-diff:legacy',
    ]);

    // When Meta catches up to a new hostC/gen3, the stale override for hostA/gen1 is cleared.
    seenCalls.length = 0;
    const caughtUpCtx = {
      ...baseCtx,
      e2eeV3Context: {
        hostInstance: hostC,
        capabilityGeneration: 3,
        capabilities: {
          codeCollabV3E2eeBrowse: 1,
          codeCollabV3E2eeFiles: 1,
        },
      },
    };
    const chunkC = await filesRuntime.readFileChunk(caughtUpCtx, {
      sessionId: 's1',
      path: 'big.txt',
      offset: 0,
    });
    assert.equal(chunkC.status, 'ok');
    assert.deepEqual(seenCalls, [
      `code-collab/v3-query:${hostC}`,
      `code-collab/v3-read:${hostC}`,
    ]);

    // Calling clearDiffCursors() also drops any persisted context_mismatch override.
    seenCalls.length = 0;
    const beforeClear = await filesRuntime.readFileChunk(baseCtx, {
      sessionId: 's1',
      path: 'big.txt',
      offset: 0,
    });
    assert.equal(beforeClear.status, 'ok');
    filesRuntime.clearDiffCursors();
    seenCalls.length = 0;
    const afterClear = await filesRuntime.readFileChunk(baseCtx, {
      sessionId: 's1',
      path: 'big.txt',
      offset: 0,
    });
    assert.equal(afterClear.status, 'ok');
    // Must re-probe hostA after clearDiffCursors() rather than reusing old hostB override.
    assert.equal(seenCalls[0], `code-collab/v3-query:${hostA}`);
    assert.equal(seenCalls[1], `code-collab/v3-query:${hostB}`);
  } finally {
    filesRuntime.clearDiffCursors();
    filesRuntime.registerE2eeRpcHandler(undefined);
  }
});

test('listDirV3 and listDirOnDemand mark symlink/special-filtered directories as coverage limited', async () => {
  filesRuntime.clearDiffCursors();
  const hostA = 'd'.repeat(32);
  let nextEntries = [];
  filesRuntime.registerE2eeRpcHandler({
    isWorkspaceEncrypted: (ws) => ws === 'w-e2ee-dir',
    supportsMethod: () => true,
    reset: () => {},
    send: async ({ method }) => {
      if (method === 'code-collab/v3-query' || method === 'code-collab/list-dir') {
        return {
          result: {
            status: 'ok',
            entries: nextEntries,
            nextCursor: null,
            truncated: false,
            ...(method === 'code-collab/v3-query' ? { coverage: 'complete' } : {}),
          },
        };
      }
      throw new Error(`unexpected method ${method}`);
    },
  });
  try {
    const v3Ctx = makeE2eeFileCtx({
      workspaceId: 'w-e2ee-dir',
      e2eeV3Context: {
        hostInstance: hostA,
        capabilityGeneration: 1,
        capabilities: { codeCollabV3E2eeBrowse: 1 },
      },
    });
    const onDemandCtx = makeE2eeFileCtx({
      workspaceId: 'w-e2ee-dir',
      capabilities: { codeCollabOnDemandQueries: 1 },
    });

    // Symlink/special filtered -> coverage: 'limited' on both v3 and on-demand.
    nextEntries = [
      { name: 'src', kind: 'dir' },
      { name: 'README.md', kind: 'file' },
      { name: 'link', kind: 'symlink' },
      { name: 'sock', kind: 'special' },
    ];
    const v3Limited = await filesRuntime.listDirectory(v3Ctx, {
      sessionId: 's1',
      relativePath: '',
    });
    assert.equal(v3Limited.coverage, 'limited');
    assert.equal(v3Limited.truncated, true);
    assert.deepEqual(
      v3Limited.entries.map((e) => `${e.type}:${e.name}`),
      ['directory:src', 'file:README.md'],
    );

    const onDemandLimited = await filesRuntime.listDirectory(onDemandCtx, {
      sessionId: 's1',
      relativePath: '',
    });
    assert.equal(onDemandLimited.coverage, 'limited');
    assert.equal(onDemandLimited.truncated, true);
    assert.deepEqual(
      onDemandLimited.entries.map((e) => `${e.type}:${e.name}`),
      ['directory:src', 'file:README.md'],
    );

    // Regular entries only -> coverage: 'complete'.
    nextEntries = [{ name: 'README.md', kind: 'file' }];
    const v3Complete = await filesRuntime.listDirectory(v3Ctx, {
      sessionId: 's1',
      relativePath: '',
    });
    assert.equal(v3Complete.coverage, 'complete');
    assert.equal(v3Complete.truncated, false);
  } finally {
    filesRuntime.clearDiffCursors();
    filesRuntime.registerE2eeRpcHandler(undefined);
  }
});

test('readFileV3 decodes strict UTF-8 with NUL check and preserves raw binary bytes on late invalid UTF-8', async () => {
  filesRuntime.clearDiffCursors();
  const hostA = 'e'.repeat(32);
  // First 9 KiB valid ASCII (past Host 8 KiB prefix probe), followed by invalid UTF-8 bytes.
  const lateInvalidUtf8 = Buffer.concat([
    Buffer.alloc(9000, 0x61),
    Buffer.from([0xff, 0xfe, 0x80]),
  ]);
  const nulEmbedded = Buffer.concat([
    Buffer.from('hello'),
    Buffer.from([0x00]),
    Buffer.from('world'),
  ]);
  const cleanUtf8 = Buffer.from('hello 世界\n', 'utf8');
  const payloads = {
    'late-invalid.bin': lateInvalidUtf8,
    'nul.bin': nulEmbedded,
    'clean.txt': cleanUtf8,
  };
  filesRuntime.registerE2eeRpcHandler({
    isWorkspaceEncrypted: (ws) => ws === 'w-e2ee-utf8',
    supportsMethod: () => true,
    reset: () => {},
    send: async ({ method, params }) => {
      if (method === 'code-collab/v3-query') {
        const bytes = payloads[params.path];
        return {
          result: {
            status: 'ok',
            file: {
              handle: `fh-${params.path}`,
              version: 'v1',
              rawBytes: bytes.length,
              digest: sha256Digest(bytes),
              // Simulate Host classifying all three as 'text' based on prefix probe.
              kind: 'text',
              blockBytes: 65_536,
            },
          },
        };
      }
      if (method === 'code-collab/v3-read') {
        const filePath = params.handle.replace(/^fh-/, '');
        const bytes = payloads[filePath];
        return {
          result: {
            status: 'ok',
            blocks: [
              {
                version: 'v1',
                offset: 0,
                rawLength: bytes.length,
                totalBytes: bytes.length,
                encoding: 'raw',
                encodedLength: bytes.length,
                blockDigest: sha256Digest(bytes),
                data: bytes.toString('base64'),
              },
            ],
            nextOffset: null,
          },
        };
      }
      throw new Error(`unexpected method ${method}`);
    },
  });
  try {
    const ctx = makeE2eeFileCtx({
      workspaceId: 'w-e2ee-utf8',
      e2eeV3Context: {
        hostInstance: hostA,
        capabilityGeneration: 1,
        capabilities: { codeCollabV3E2eeFiles: 1 },
      },
    });

    const invalidRes = await filesRuntime.readFile(ctx, {
      sessionId: 's1',
      path: 'late-invalid.bin',
    });
    assert.equal(invalidRes.status, 'ok');
    assert.equal(invalidRes.kind, 'binary');
    assert.deepEqual(Buffer.from(invalidRes.base64, 'base64'), lateInvalidUtf8);

    const nulRes = await filesRuntime.readFile(ctx, {
      sessionId: 's1',
      path: 'nul.bin',
    });
    assert.equal(nulRes.status, 'ok');
    assert.equal(nulRes.kind, 'binary');
    assert.deepEqual(Buffer.from(nulRes.base64, 'base64'), nulEmbedded);

    const cleanRes = await filesRuntime.readFile(ctx, {
      sessionId: 's1',
      path: 'clean.txt',
    });
    assert.equal(cleanRes.status, 'ok');
    assert.equal(cleanRes.kind, 'text');
    assert.equal(cleanRes.text, 'hello 世界\n');
  } finally {
    filesRuntime.clearDiffCursors();
    filesRuntime.registerE2eeRpcHandler(undefined);
  }
});
