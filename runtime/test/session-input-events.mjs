// Produce test-only bridge envelopes with the exact vendored runtime reducer.
// Gradle keeps these outside APK assets. No account, socket or clock is used.
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { dirname } from 'node:path';
import { LoroDoc } from 'loro-crdt';
import { prepareInput } from '../vendor/cloud-runtime/src/runtime/queue-operations.ts';
import { inputEvidence, hostQueue } from '../vendor/cloud-runtime/src/protocol/lody-shared/session-input-delivery.ts';

const vectors = JSON.parse(await readFile(new URL('../vendor/cloud-runtime/src/protocol/lody-shared/session-input-vectors.json', import.meta.url)));
const { history, queued, historyFingerprint, receipt: base } = vectors;
const { operationId, inputId, revisionId } = base;
const doc = new LoroDoc();
doc.getList('inputQueue').push(queued);
const results = vectors.events.map(e => {
  doc.getMap('inputQueueHeads').set(inputId, e.missingHead ? 'next' : operationId);
  doc.getMap('inputQueueClaims').set(revisionId, e.missingClaim ? 'other' : operationId);
  const receipts = doc.getMap('inputQueueReceipts');
  if (e.missingReceipt) receipts.delete(operationId);
  else receipts.set(operationId, {
    ...base,
    ...(e.destinationId && { destinationId: e.destinationId }),
    ...(e.state && { state: e.state }),
    ...(e.outcome && { outcome: e.outcome }),
    ...(e.delivery && { delivery: { historyFingerprint, ...e.delivery } }),
  });
  doc.commit();
  const inputRevision = e.changedRevision ? queued.revisionId : revisionId;
  const proof = inputEvidence(doc, history.id, inputRevision);
  const entries = [
    { ...history, inputRevision, ...proof, finished: true },
    { id:'assistant-reply', userTurnId:history.id, role:'assistant', finished:true, items:[{itemId:'response',type:'text',text:'reply'}] },
  ];
  const queuedMessages = hostQueue(doc).map(row=>({
    id:row.userTurnId,cid:row.$cid,revision:row.$queueRevision,userId:row.userId,
    task:row.task,displayText:row.task,editText:row.task,
  }));
  return { name:e.name, want:e.want, inputRevision, queueRevision:queued.revisionId,
    event:{ type:'session',sessionId:queued.sessionId,session:JSON.stringify({v:1,status:'live',entries,queuedMessages}) } };
});
doc.free();
await mkdir(dirname(process.argv[2]), {recursive:true});
const { command, operationId: _, ...scope } = vectors.request;
const preparations = ['loro', 'roost'].flatMap(historyBackend => {
  const route = { ...scope, historyBackend };
  const common = { scope, historyBackend, inputId, text: command.body.acpSessionConfig.prompt };
  return [
    {
      ...common, target: command.expectedTurnId,
      expected: historyBackend === 'loro' ? revisionId : vectors.roostRevision,
      reply: { id: inputId, state: 'prepared', ...prepareInput(route, { ...command, historyBackend }) },
    },
    {
      ...common,
      reply: { id: inputId, state: 'prepared', ...prepareInput(route, { action:'enqueue', inputId, body:command.body }) },
    },
  ];
});
await writeFile(process.argv[2], JSON.stringify({ events: results, preparations }));
