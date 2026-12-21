import test from 'node:test';
import assert from 'node:assert/strict';
import {machineCommands, projectMachines} from '../src/machine-commands.mjs';

function makeFlock(entries) {
 const store = new Map(entries.map(([k, v]) => [JSON.stringify(k), [k, v]]));
 return {
  get(key) {
   const found = store.get(JSON.stringify(key));
   return found ? found[1] : undefined;
  },
  set(key, value) {
   store.set(JSON.stringify(key), [key, value]);
  },
  scan() {
   return [...store.values()].map(([key, value]) => ({key, value}));
  },
 };
}

test('projectMachines projects active machines, cloud detection, online status, and connected resources', () => {
 const meta = makeFlock([
  [['e', 'machine-m1'], true],
  [['m', 'machine-m1'], {name: 'Studio Mac', os: 'darwin', cliVersion: '0.120.0', ownerUserId: 'u1'}],
  [['e', 'machine-m2'], true],
  [['m', 'machine-m2'], {name: 'Cloud Worker', os: 'linux', ownerUserId: 'svc_ws_ws1'}],
  [['e', 'machine-m3'], false],
  [['m', 'machine-m3'], {name: 'Removed Box', ownerUserId: 'u1'}],
 ]);
 const mf1 = makeFlock([
  [['localProject', 'p1'], {name: 'lody-android', rootPath: '/work/lody-android'}],
  [['agentConfig', 'a1'], {id: 'a1', name: 'Claude Code', cliType: 'claude', agentType: 'claude'}],
 ]);
 const items = projectMachines(meta, new Map([['m1', mf1]]), {state: 'live', onlineMachineIds: ['m1']});
 assert.equal(items.length, 2);
 assert.equal(items[0].id, 'm1');
 assert.equal(items[0].online, true);
 assert.equal(items[0].hostType, 'personal');
 assert.equal(items[0].projects.length, 1);
 assert.equal(items[0].agents.length, 1);
 assert.equal(items[1].id, 'm2');
 assert.equal(items[1].online, false);
 assert.equal(items[1].hostType, 'cloud');
});

test('machineSettings validates identity, rename ownership/conflict, offline remove, and ping RPC', async () => {
 const meta = makeFlock([
  [['e', 'machine-m1'], true],
  [['m', 'machine-m1'], {name: 'Studio Mac', os: 'darwin', ownerUserId: 'u1'}],
  [['e', 'machine-m2'], true],
  [['m', 'machine-m2'], {name: 'Teammate Box', os: 'linux', ownerUserId: 'u2'}],
 ]);
 const mf1 = makeFlock([
  [['localProject', 'p1'], {name: 'lody-android', rootPath: '/work/lody-android'}],
 ]);
 const deps = {
  openSettings: async room => ({
   flock: room.endsWith(':meta') ? meta : room.endsWith(':mf:m1') ? mf1 : makeFlock([]),
   client: {},
  }),
  stageFlockAppend: async (flock, _client, mutate) => {
   mutate(flock);
  },
 };
 const unauth = machineCommands({requestGrant: async () => 'g'}, () => undefined, async () => ({}), () => ({state: 'live', onlineMachineIds: []}), deps);
 assert.deepEqual(await unauth.machineSettings({action: 'list'}), {error: 'not_connected'});

 const rpcCalls = [];
 let online = ['m1'];
 const cmds = machineCommands(
  {requestGrant: async () => 'g'},
  () => ({workspaceId: 'ws1', userId: 'u1'}),
  async (workspaceId, machineId, method) => {
   rpcCalls.push([workspaceId, machineId, method]);
   return {result: {pong: true}};
  },
  () => ({state: 'live', onlineMachineIds: online}),
  deps,
 );

 // List
 const listed = await cmds.machineSettings({action: 'list'});
 assert.equal(listed.machines.length, 2);
 assert.equal(listed.machines[0].projects.length, 1);

 // Rename: non-owner blocked, conflict blocked, valid rename succeeds
 assert.deepEqual(await cmds.machineSettings({action: 'rename', machineId: 'm2', expectedName: 'Teammate Box', name: 'Hacked'}), {error: 'machine_read_only'});
 assert.deepEqual(await cmds.machineSettings({action: 'rename', machineId: 'm1', expectedName: 'Stale Name', name: 'New Name'}), {error: 'machine_conflict'});
 const renamed = await cmds.machineSettings({action: 'rename', machineId: 'm1', expectedName: 'Studio Mac', name: 'Studio Mac Pro'});
 assert.equal(renamed.machines.find(m => m.id === 'm1').name, 'Studio Mac Pro');

 // Remove: online blocked, non-owner without admin blocked, offline admin remove succeeds
 assert.deepEqual(await cmds.machineSettings({action: 'remove', machineId: 'm1'}), {error: 'machine_online'});
 assert.deepEqual(await cmds.machineSettings({action: 'remove', machineId: 'm2', allowAdmin: false}), {error: 'machine_read_only'});
 const removed = await cmds.machineSettings({action: 'remove', machineId: 'm2', allowAdmin: true});
 assert.equal(removed.machines.some(m => m.id === 'm2'), false);

 // Ping
 assert.deepEqual(await cmds.machineSettings({action: 'bogus'}), {error: 'machine_invalid'});
 assert.deepEqual(await cmds.machineSettings({action: 'ping', machineId: 'm-offline'}), {error: 'machine_unavailable'});
 const ping = await cmds.machineSettings({action: 'ping', machineId: 'm1'});
 assert.equal(ping.presenceState, 'live');
 assert.equal(typeof ping.latencyMs, 'number');
 assert.deepEqual(rpcCalls, [['ws1', 'm1', 'machine/ping']]);

 // A ping with no answer in time is a timeout, not an unknown write.
 const slow = machineCommands(
  {requestGrant: async () => 'g'},
  () => ({workspaceId: 'ws1', userId: 'u1'}),
  async () => {
   throw new DOMException('The operation timed out.', 'TimeoutError');
  },
  () => ({state: 'live', onlineMachineIds: ['m1']}),
  deps,
 );
 assert.deepEqual(await slow.machineSettings({action: 'ping', machineId: 'm1'}), {error: 'machine_ping_timeout'});
});
