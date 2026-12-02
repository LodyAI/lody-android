import test from 'node:test';
import assert from 'node:assert/strict';
import {sessionMcpSelectionWithCatalogFallback} from '../src/mcp-selection.mjs';

const catalog = {
  servers: [
    {id: 'github', name: 'GitHub', enabledByDefault: true, connectionSummary: 'https://mcp.example'},
    {id: 'linear', name: 'Linear', enabledByDefault: false, connectionSummary: 'linear-mcp'},
    {id: 'sentry', name: 'Sentry', enabledByDefault: true, connectionSummary: 'https://sentry.example'},
  ],
  projectDefaults: {'github:acme/repo': ['linear']},
  synced: true,
};
const unavailable = () => { throw Error('mcp_catalog_unavailable'); };
const reads = (value) => {
  let count = 0;
  return {read: async () => { count += 1; return value; }, count: () => count};
};

test('a failed settings read falls back to the replica catalog defaults', async () => {
  const ids = await sessionMcpSelectionWithCatalogFallback(unavailable, async () => catalog, undefined, undefined);
  assert.deepEqual(ids, ['github', 'sentry']);
});

test('the fallback keeps an explicit selection and drops servers it cannot see', async () => {
  const ids = await sessionMcpSelectionWithCatalogFallback(unavailable, async () => catalog, ['linear', 'gone', 'linear'], undefined);
  assert.deepEqual(ids, ['linear']);
});

test('the fallback honors a project default over the workspace defaults', async () => {
  const ids = await sessionMcpSelectionWithCatalogFallback(unavailable, async () => catalog, undefined, 'github:acme/repo');
  assert.deepEqual(ids, ['linear']);
  const other = await sessionMcpSelectionWithCatalogFallback(unavailable, async () => catalog, undefined, 'github:other/repo');
  assert.deepEqual(other, ['github', 'sentry']);
});

test('the fallback refuses a selected server without a connection', async () => {
  const unconnected = {
    servers: [
      {id: 'github', name: 'GitHub', enabledByDefault: true, connectionSummary: 'https://mcp.example'},
      {id: 'sentry', name: 'Sentry', enabledByDefault: true},
    ],
    projectDefaults: {},
    synced: true,
  };
  await assert.rejects(
    sessionMcpSelectionWithCatalogFallback(unavailable, async () => unconnected, undefined, undefined),
    /mcp_connection_missing/,
  );
});

test('an unselected server without a connection does not block the fallback', async () => {
  const partial = {
    servers: [
      {id: 'github', name: 'GitHub', enabledByDefault: true, connectionSummary: 'https://mcp.example'},
      {id: 'sentry', name: 'Sentry', enabledByDefault: false},
    ],
    projectDefaults: {},
    synced: true,
  };
  const ids = await sessionMcpSelectionWithCatalogFallback(unavailable, async () => partial, undefined, undefined);
  assert.deepEqual(ids, ['github']);
});

test('a successful settings read never reads the catalog', async () => {
  const source = reads(catalog);
  const ids = await sessionMcpSelectionWithCatalogFallback(async () => ['sentry'], source.read, undefined, undefined);
  assert.deepEqual(ids, ['sentry']);
  assert.equal(source.count(), 0);
});

test('a failure the replica cannot explain is not retried through the catalog', async () => {
  const source = reads(catalog);
  await assert.rejects(
    sessionMcpSelectionWithCatalogFallback(() => { throw Error('mcp_connection_missing'); }, source.read, undefined, undefined),
    /mcp_connection_missing/,
  );
  assert.equal(source.count(), 0);
});

test('a failed catalog read keeps the original refusal', async () => {
  await assert.rejects(
    sessionMcpSelectionWithCatalogFallback(unavailable, async () => { throw Error('runtime_timeout'); }, undefined, undefined),
    /mcp_catalog_unavailable/,
  );
});
