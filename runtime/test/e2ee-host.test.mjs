import test from 'node:test';
import assert from 'node:assert/strict';
import {contractBridge} from '../src/contract-bridge.mjs';

// A runtime stub that answers `hello`, then forwards the host requests a test injects.
function harness() {
 const received = [], emitted = [];
 const runtime = {async receive(text) {
  const envelope = JSON.parse(text);
  received.push(envelope);
  if (envelope.kind === 'request' && envelope.method === 'hello') {
   queueMicrotask(() => globalThis.androidRuntimeMessage({type: 'envelope', envelope: JSON.stringify({...envelope, kind: 'result', payload: {}})}));
  }
 }};
 const bridge = contractBridge(runtime, message => emitted.push(message));
 const hostRequest = (id, method, payload) => globalThis.androidRuntimeMessage({type: 'envelope', envelope: JSON.stringify({v: 1, gen: 1, kind: 'request', id, method, payload})});
 return {bridge, received, emitted, hostRequest};
}
const answered = (received, id) => received.find(e => e.id === id && (e.kind === 'result' || e.kind === 'error'));

test('an E2EE host call goes to native and its multi-part reply is delivered only when whole', async () => {
 const {bridge, received, emitted, hostRequest} = harness();
 hostRequest('h1', 'e2eeCloud', {transport: 'snapshot', workspaceId: 'w'});
 assert.equal(emitted.length, 1);
 assert.equal(emitted[0].type, 'e2eeHost');
 assert.equal(emitted[0].requestId, 'h1');
 assert.equal(emitted[0].method, 'e2eeCloud');
 assert.deepEqual(JSON.parse(emitted[0].params), {transport: 'snapshot', workspaceId: 'w'});
 const body = JSON.stringify({ok: true, bodyBase64: 'AAAA'});
 assert.equal(bridge.e2eeHostReply('h1', 0, 2, body.slice(0, 10)), true);
 assert.equal(answered(received, 'h1'), undefined);
 assert.equal(bridge.e2eeHostReply('h1', 1, 2, body.slice(10)), true);
 const reply = answered(received, 'h1');
 assert.equal(reply.kind, 'result');
 assert.deepEqual(reply.payload, {ok: true, bodyBase64: 'AAAA'});
});

test('a reply that skips a part, or arrives for an unknown request, fails closed', () => {
 const {bridge, received, hostRequest} = harness();
 assert.equal(bridge.e2eeHostReply('missing', 0, 1, '{}'), false);
 hostRequest('h2', 'e2eeCustody', {operation: 'readSlot'});
 assert.equal(bridge.e2eeHostReply('h2', 1, 2, '{}'), false);
 const reply = answered(received, 'h2');
 assert.equal(reply.kind, 'error');
 assert.equal(reply.error.code, 'e2ee_host_unavailable');
 assert.equal(reply.error.retryable, true);
});

test('native failure and unparseable replies reach the runtime as a retryable error, never a value', () => {
 const {bridge, received, hostRequest} = harness();
 hostRequest('h3', 'e2eePasskey', {operation: 'available'});
 assert.equal(bridge.e2eeHostFail('h3'), true);
 assert.equal(answered(received, 'h3').error.code, 'e2ee_host_unavailable');
 hostRequest('h4', 'e2eeCustody', {operation: 'readSlot'});
 assert.equal(bridge.e2eeHostReply('h4', 0, 1, '{not json'), false);
 assert.equal(answered(received, 'h4').kind, 'error');
 assert.equal(bridge.e2eeHostFail('h4'), false);
});

test('the number of open E2EE host calls is bounded', () => {
 const {received, emitted, hostRequest} = harness();
 for (let index = 0; index < 17; index += 1) hostRequest(`b${index}`, 'e2eeCustody', {operation: 'readSlot'});
 assert.equal(emitted.filter(m => m.type === 'e2eeHost').length, 16);
 assert.equal(answered(received, 'b16').error.code, 'e2ee_host_busy');
});

test('unknown runtime requests are still refused', () => {
 const {received, emitted, hostRequest} = harness();
 hostRequest('u1', 'repoStorage', {});
 assert.equal(emitted.length, 0);
 assert.equal(answered(received, 'u1').error.code, 'unsupported_method');
});
