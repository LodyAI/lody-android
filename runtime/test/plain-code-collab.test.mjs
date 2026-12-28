import test from 'node:test';
import assert from 'node:assert/strict';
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
