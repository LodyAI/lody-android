// Android parity with iOS (`handlers/sessions.ts`): the first turn's MCP selection is resolved
// against the settings replica, and a transient settings read failure falls back to the workspace
// replica the runtime already synced instead of failing the turn. The vendored runtime is an
// unchanged snapshot, so the fallback lives here and reads the same catalog through the shared
// `mcpCatalog` command (replica-backed and replica-cached, as iOS's fallback is).
export async function sessionMcpSelectionWithCatalogFallback(select, readCatalog, persisted, projectKey) {
 try { return await select(); }
 catch (error) {
  if (!(error instanceof Error) || error.message !== 'mcp_catalog_unavailable') throw error;
  let catalog;
  try { catalog = await readCatalog(); }
  catch { throw error; }
  if (!Array.isArray(catalog?.servers)) throw error;
  const servers = catalog.servers.filter(server => server && typeof server.id === 'string');
  let selected;
  if (Array.isArray(persisted)) selected = persisted;
  else if (projectKey && Object.prototype.hasOwnProperty.call(catalog.projectDefaults ?? {}, projectKey)) selected = catalog.projectDefaults[projectKey];
  else selected = servers.filter(server => server.enabledByDefault === true).map(server => server.id);
  const available = new Map(servers.map(server => [server.id, server]));
  const ids = [...new Set((Array.isArray(selected) ? selected : []).filter(id => typeof id === 'string' && available.has(id)))];
  // The public snapshot strips `configured`, but `connectionSummary` is derived from the same
  // connection record, so a selected server without one has no usable connection and the
  // settings path would refuse the turn (`mcp_connection_missing`).
  if (ids.some(id => !available.get(id).connectionSummary)) throw new Error('mcp_connection_missing');
  return ids;
 }
}
