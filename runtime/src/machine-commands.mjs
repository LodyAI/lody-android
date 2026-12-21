// Workspace Machines settings (list, rename, offline remove, ping) with the native identity.

const actions = new Set(['list', 'rename', 'remove', 'ping']);
const known = new Set([
 'machine_read_only',
 'machine_conflict',
 'machine_online',
 'machine_not_found',
 'machine_invalid',
 'machine_unavailable',
 'machine_ping_failed',
 'machine_ping_timeout',
]);

const obj = value => value && typeof value === 'object' && !Array.isArray(value) ? value : {};
const str = value => typeof value === 'string' ? value : '';

function readMachineResources(machineId, flock) {
 const projects = [];
 const agents = [];
 if (!flock) return {projects, agents};
 for (const row of flock.scan()) {
  if (row.key.length !== 2 || row.value === undefined) continue;
  const kind = row.key[0];
  const entryId = str(row.key[1]);
  if (!entryId) continue;
  const value = obj(row.value);
  if (kind === 'localProject') {
   const rootPath = str(value.rootPath);
   if (!rootPath) continue;
   projects.push({
    id: `${machineId}:local:${entryId}`,
    localProjectId: entryId,
    name: str(value.name) || entryId,
    rootPath,
   });
  } else if (kind === 'agentConfig' && value.id === entryId) {
   const cliType = str(value.cliType) || undefined;
   const agentType = str(value.agentType) || undefined;
   agents.push({
    id: entryId,
    name: str(value.name) || entryId,
    ...(cliType ? {cliType} : {}),
    ...(agentType ? {agentType} : {}),
   });
  }
 }
 projects.sort((a, b) => a.name.localeCompare(b.name));
 agents.sort((a, b) => a.name.localeCompare(b.name));
 return {projects, agents};
}

export function projectMachines(metaFlock, machineFlocks, presence) {
 const active = new Set();
 const metadata = new Map();
 for (const row of metaFlock.scan({includeRaw: false})) {
  const id = str(row.key[1]);
  if (!id.startsWith('machine-')) continue;
  if (row.key[0] === 'e' && row.value === true) active.add(id);
  if (row.key[0] !== 'm') continue;
  const fields = metadata.get(id) ?? Object.create(null);
  if (row.key.length === 2) Object.assign(fields, obj(row.value));
  else if (typeof row.key[2] === 'string') {
   if (row.value === undefined) delete fields[row.key[2]];
   else fields[row.key[2]] = row.value;
  }
  metadata.set(id, fields);
 }
 const onlineSet = presence.state === 'live' ? new Set(presence.onlineMachineIds) : new Set();
 const items = [];
 for (const roomId of active) {
  const machineId = roomId.slice('machine-'.length);
  if (!machineId) continue;
  const fields = metadata.get(roomId) ?? {};
  const ownerUserId = str(fields.ownerUserId);
  const hostType = str(fields.hostType) === 'cloud' || ownerUserId.startsWith('svc_ws_') ? 'cloud' : 'personal';
  const {projects, agents} = readMachineResources(machineId, machineFlocks.get(machineId));
  items.push({
   id: machineId,
   name: str(fields.name) || machineId,
   os: str(fields.os),
   cliVersion: str(fields.cliVersion),
   ownerUserId,
   hostType,
   online: onlineSet.has(machineId),
   projects,
   agents,
  });
 }
 return items.sort((a, b) => {
  if (a.online !== b.online) return a.online ? -1 : 1;
  return a.name.localeCompare(b.name);
 });
}

function readMachineRecord(metaFlock, machineId) {
 const roomId = `machine-${machineId}`;
 if (metaFlock.get(['e', roomId]) !== true) return undefined;
 const fields = {...obj(metaFlock.get(['m', roomId]))};
 for (const field of ['name', 'os', 'cliVersion', 'ownerUserId', 'hostType']) {
  const value = metaFlock.get(['m', roomId, field]);
  if (value !== undefined) fields[field] = value;
 }
 return {roomId, fields};
}

export function machineCommands(runtime, identity, machineRpc, getPresence, {openSettings, stageFlockAppend}) {
 return {
  async machineSettings(input, signal) {
   signal?.throwIfAborted();
   const scope = identity();
   if (!scope?.workspaceId || !scope?.userId) return {error: 'not_connected'};
   if (!input || !actions.has(input.action)) return {error: 'machine_invalid'};
   const workspaceId = scope.workspaceId;
   const userId = scope.userId;
   const check = () => {
    const current = identity();
    if (!current || current.workspaceId !== workspaceId || current.userId !== userId) throw Error('workspace_changed');
   };
   const grant = Object.assign(
    async () => {
     check();
     const value = await runtime.requestGrant();
     check();
     return value;
    },
    {invalidate: failedToken => runtime.invalidateGrant?.(failedToken)},
   );
   const opSignal = signal ? AbortSignal.any([signal, AbortSignal.timeout(35_000)]) : AbortSignal.timeout(35_000);
   const presence = getPresence();

   try {
    if (input.action === 'ping') {
     const machineId = str(input.machineId);
     if (!machineId) throw Error('machine_invalid');
     if (presence.state !== 'live' || !presence.onlineMachineIds.includes(machineId)) throw Error('machine_unavailable');
     const startedAt = Date.now();
     let reply;
     try {
      reply = await machineRpc(workspaceId, machineId, 'machine/ping', {requestId: crypto.randomUUID()}, grant, opSignal, undefined, 25_000);
     } catch (error) {
      // No answer in time is its own outcome ("Ping timed out"), not an unknown write.
      const timedOut = value => value?.name === 'TimeoutError' || value?.code === 'timeout';
      if (timedOut(error) || (opSignal.aborted && timedOut(opSignal.reason))) throw Error('machine_ping_timeout');
      throw error;
     }
     check();
     if (reply?.error) throw Error(reply.error.message || reply.error.code || 'machine_ping_failed');
     const record = obj(reply?.result);
     const ok = record.pong === true || record.message === 'pong' || (record.success === true && record.message === 'pong');
     if (!ok) throw Error('machine_ping_failed');
     return {machines: [], presenceState: presence.state, latencyMs: Math.max(0, Math.round(Date.now() - startedAt))};
    }

    const writing = input.action === 'rename' || input.action === 'remove';
    const meta = await openSettings(`${workspaceId}:meta`, grant, opSignal, {cached: !writing});
    check();
    // A fresh settings replica can wait behind a different writer on the same Meta peer.
    const appendOptions = { signal: opSignal, beforeAppend: check };

    if (input.action === 'rename') {
     const machineId = str(input.machineId);
     const trimmed = str(input.name).trim();
     const expectedName = str(input.expectedName);
     if (!machineId || !trimmed || trimmed.length > 200 || trimmed.includes('\0')) throw Error('machine_invalid');
     const existing = readMachineRecord(meta.flock, machineId);
     if (!existing) throw Error('machine_not_found');
     if (str(existing.fields.ownerUserId) !== userId) throw Error('machine_read_only');
     const currentName = str(existing.fields.name) || machineId;
     if (expectedName && currentName !== expectedName) throw Error('machine_conflict');
     await stageFlockAppend(meta.flock, meta.client, staged => {
      staged.set(['m', existing.roomId, 'name'], trimmed);
     }, appendOptions);
     check();
    } else if (input.action === 'remove') {
     const machineId = str(input.machineId);
     if (!machineId) throw Error('machine_invalid');
     const existing = readMachineRecord(meta.flock, machineId);
     if (existing) {
      if (presence.state === 'live' && presence.onlineMachineIds.includes(machineId)) throw Error('machine_online');
      const isOwner = str(existing.fields.ownerUserId) === userId;
      if (!isOwner && input.allowAdmin !== true) throw Error('machine_read_only');
      await stageFlockAppend(meta.flock, meta.client, staged => {
       staged.set(['e', existing.roomId], false);
      }, appendOptions);
      check();
     }
    }

    const machineFlocks = new Map();
    if (input.action === 'list') {
     const preliminary = projectMachines(meta.flock, machineFlocks, presence);
     await Promise.all(
      preliminary.map(async machine => {
       try {
        const mf = await openSettings(`${workspaceId}:mf:${machine.id}`, grant, opSignal, {cached: true});
        machineFlocks.set(machine.id, mf.flock);
       } catch {
        // Unreadable or missing machine stream leaves connected resources empty without failing the list.
       }
      }),
     );
     check();
    }
    return {
     machines: projectMachines(meta.flock, machineFlocks, presence),
     presenceState: presence.state,
    };
   } catch (error) {
    const code = String(error?.message ?? '');
    return {error: known.has(code) ? code : input.action === 'list' ? 'machine_load_failed' : 'machine_write_unknown'};
   }
  },
 };
}
