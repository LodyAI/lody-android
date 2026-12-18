import test from 'node:test';
import assert from 'node:assert/strict';
import { build } from 'esbuild';

async function loadMachineFor() {
  const bundle = await build({
    stdin: {
      contents: "export { machineFor } from './context.ts';",
      resolveDir: new URL('../vendor/cloud-runtime/src/runtime/handlers/', import.meta.url).pathname,
      loader: 'ts',
    },
    bundle: true,
    format: 'cjs',
    platform: 'node',
    write: false,
  });
  const mod = { exports: {} };
  new Function('require', 'module', 'exports', bundle.outputFiles[0].text)(
    () => ({}),
    mod,
    mod.exports,
  );
  return mod.exports.machineFor;
}

const machineFor = await loadMachineFor();

function makeCtx(options = {}) {
  const metaReplica = 'metaReplica' in options ? options.metaReplica : { flock: { get: () => undefined }, client: {} };
  const unhealthy = options.unhealthy ?? new Set();
  const machineReplicas = options.machineReplicas ?? new Map();
  const sessions = 'sessions' in options ? options.sessions : [
    {
      id: 'session-1',
      machineId: 'machine-a',
      projectId: 'machine-a:local:proj-1',
    },
  ];
  const catalogs = new Map();
  if (sessions !== null) catalogs.set('meta', { sessions });
  return {
    state: {
      workspace: 'ws-1',
      metaReplica,
      unhealthy,
      machineReplicas,
      catalogs,
    },
    getGrant: async () => ({ token: 'tok', gatewayBaseUrl: 'https://streams.test' }),
  };
}

test('machineFor succeeds when another machine is unhealthy and target machine replica is not bootstrapped', () => {
  const ctx = makeCtx({
    unhealthy: new Set(['machine-other', 'machine-a']),
    machineReplicas: new Map(),
  });
  const result = machineFor(ctx, 'session-1', 'README.md');
  assert.equal(result.workspaceId, 'ws-1');
  assert.equal(result.machineId, 'machine-a');
  assert.equal(result.ownerSessionId, 'session-1');
  assert.equal(result.localProjectId, 'proj-1');
});

test('machineFor throws metadata_not_ready when metaReplica is missing or meta is unhealthy', () => {
  assert.throws(
    () => machineFor(makeCtx({ metaReplica: undefined }), 'session-1', 'README.md'),
    /metadata_not_ready/,
  );
  assert.throws(
    () => machineFor(makeCtx({ unhealthy: new Set(['meta']) }), 'session-1', 'README.md'),
    /metadata_not_ready/,
  );
});

test('machineFor throws invalid_path on invalid paths', () => {
  const ctx = makeCtx();
  assert.throws(() => machineFor(ctx, 'session-1', 'bad\0path'), /invalid_path/);
  assert.throws(() => machineFor(ctx, 'session-1', 'a'.repeat(32769)), /invalid_path/);
});

test('machineFor throws machine_unavailable when session or machineId is missing', () => {
  assert.throws(
    () => machineFor(makeCtx({ sessions: [] }), 'session-1', 'README.md'),
    /machine_unavailable/,
  );
  assert.throws(
    () =>
      machineFor(
        makeCtx({
          sessions: [{ id: 'session-1', machineId: '', projectId: 'p' }],
        }),
        'session-1',
        'README.md',
      ),
    /machine_unavailable/,
  );
});

test('machineFor resolves child tab ownerSessionId and parent mounts from meta', () => {
  const ctx = makeCtx({
    unhealthy: new Set(['machine-b']),
    machineReplicas: new Map(),
    sessions: [
      {
        id: 'parent-1',
        machineId: 'machine-a',
        projectId: 'github:owner/repo',
        projectRun: {
          id: 'group-1',
          name: 'Group',
          members: [
            {
              id: 'm1',
              path: 'docs',
              kind: 'local',
              depth: 0,
              submodule: false,
              access: 'additional',
            },
          ],
        },
      },
      {
        id: 'child-1',
        parentSessionId: 'parent-1',
        machineId: 'machine-a',
        projectId: 'github:owner/repo',
      },
    ],
  });
  const result = machineFor(ctx, 'child-1', 'docs/guide.md');
  assert.equal(result.ownerSessionId, 'parent-1');
  assert.equal(result.machineId, 'machine-a');
  assert.equal(result.localProjectId, undefined);
  assert.equal(result.mounts.length, 1);
  assert.equal(result.mounts[0].rootId, 'member:m1');
});
