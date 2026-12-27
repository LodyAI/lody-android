import test from 'node:test';
import assert from 'node:assert/strict';
import {build} from 'esbuild';
async function module(relative) {
 const compiled=await build({entryPoints:[new URL(relative,import.meta.url).pathname],bundle:true,platform:'node',format:'esm',write:false});
 return import('data:text/javascript;base64,'+Buffer.from(compiled.outputFiles[0].text).toString('base64'));
}
const memory=await module('../vendor/cloud-runtime/src/protocol/memory.ts');
const shortcut=await module('../vendor/cloud-runtime/src/protocol/prompt-shortcuts/model.ts');
const share=await module('../vendor/cloud-runtime/src/runtime/sharing/session-share-package.ts');
test('oversized constrained remote collections fail before allocating per-item errors',()=>{
 const result=memory.memoryInventory.safeParse({type:'machine/memory',status:'ready',memories:Array(10001).fill(null)});
 assert.equal(result.success,false);
 assert.ok(result.error.issues.length<=2,'oversize input must fail before visiting every element');
});
test('shared schemas retain accepted identities and reject extra or malformed fields',()=>{
 const identity={machineId:'m',providerId:'p',memoryId:'id',name:'Memory'};
 assert.deepEqual(memory.memoryAssociation.parse(identity),identity);
 assert.equal(memory.memoryAssociation.safeParse({...identity,secret:'forbidden'}).success,false);
 assert.equal(shortcut.PromptShortcutTargetSchema.safeParse({kind:'agent_role',agentRoleId:'role'}).success,true);
 assert.equal(shortcut.PromptShortcutTargetSchema.safeParse({kind:'issue',repository:'owner/repo',number:-1}).success,false);
 const validShortcut={v:1,id:'s1',workspaceId:'w1',ownerUserId:'u1',name:'Review',slug:'review',scope:{},revision:'r1',createdAt:1,updatedAt:1,prompt:'Review changes',mentions:[]};
 assert.deepEqual(shortcut.PromptShortcutSchema.parse(validShortcut),validShortcut);
 assert.deepEqual(shortcut.PromptShortcutSchema.parse({...validShortcut,visibility:'private'}),validShortcut);
 assert.equal(shortcut.PromptShortcutSchema.safeParse({...validShortcut,unknown:'forbidden'}).success,false);
 const object={id:'object',mediaType:'text/plain',sizeBytes:0,sha256:'a'.repeat(64)};
 assert.deepEqual(share.ShareObjectSchema.parse(object),object);
 assert.equal(share.ShareObjectSchema.safeParse({...object,sizeBytes:-1}).success,false);
});

const usage = await module('../vendor/cloud-runtime/src/protocol/session-usage.ts');
const agentUsage = await module('../vendor/cloud-runtime/src/protocol/agent-usage.ts');
const projection = await module('../vendor/cloud-runtime/src/runtime/project.ts');
const catalog = await module('../vendor/cloud-runtime/src/protocol/catalog.ts');
test('session summary takes context from session meta and compaction from history, never sums turn tokens', async () => {
 const {LoroDoc} = await import('loro-crdt/base64');
 const doc = new LoroDoc();
 doc.getMap('session').set('contextWindowUsage',{used:1,size:2});
 doc.getList('history').push({id:'a',role:'assistant',finished:false,tokenUsage:{input:9999},items:[{type:'tool_call',toolCallId:'compact',activityKind:'context_compaction',status:'in_progress'}]});
 let snapshot=JSON.parse(JSON.stringify(projection.projectSession(doc,'live')));
 assert.equal(snapshot.usage.context,null,'the session document is not the context source');
 assert.equal(snapshot.usage.isContextCompacting,true);
 doc.getList('history').push({id:'b',role:'assistant',finished:true,items:[{type:'tool_call',toolCallId:'done',activityKind:'context_compaction',status:'completed'}]});
 assert.equal(projection.projectSession(doc,'live').usage.isContextCompacting,false);
 const [row]=catalog.projectRows([{key:['e','session-s'],value:true},{key:['m','session-s'],value:{id:'s',machineId:'m',contextWindowUsage:{used:120,size:100}}}],'meta').sessions;
 assert.deepEqual(row.contextWindowUsage,{used:120,size:100});
 assert.deepEqual(usage.sessionQuotaProjection(row,undefined).context,{used:120,size:100});
 assert.deepEqual(usage.sessionQuotaProjection({contextWindowUsage:{used:-5,size:100}},undefined).context,{used:0,size:100});
 assert.equal(usage.sessionQuotaProjection({contextWindowUsage:{used:5,size:0}},undefined).context,null);
 assert.equal(usage.sessionQuotaProjection({},undefined).context,null);
});
test('provider quotas preserve config identity, capabilities, model tiers and expired reset values', () => {
 const config={id:'official',machineId:'m',cliType:'builtin',agentType:'codex',env:{LANG:'en'}};
 const quota=(percent,id='codex')=>({limitId:id,scope:{providerId:'codex'},windows:[{usedPercent:percent,windowDurationSeconds:18000,resetsAtEpochSeconds:1}]});
 const rows=[
  {key:['agentConfig','official'],value:config},
  {key:['acpCapability','official'],value:{rateLimits:{version:1}}},
  {key:['rateLimit','official','codex','codex'],value:quota(0)},
  {key:['rateLimit','other','codex','codex'],value:quota(99)},
  {key:['rateLimit','official','codex','codex_bengalfox'],value:quota(12,'codex_bengalfox')},
 ];
 const session={agentType:'codex',agentConfigId:'official'};
 let projected=agentUsage.projectAgentUsage(rows,'m');
 let selected=usage.sessionQuotaProjection(session,projected,'gpt-standard');
 assert.equal(selected.quotaEligible,true);
 assert.equal(selected.quota.windows[0].usedPercent,0);
 assert.equal(selected.quota.windows[0].resetsAt,1);
 assert.equal(usage.sessionQuotaProjection(session,projected,'gpt-spark').quota.id,'codex_bengalfox');
 assert.equal(usage.selectSessionQuota(projected.quotas.filter(q=>q.id!=='codex'),'codex','official','standard'),null);
 assert.equal(usage.selectSessionQuota(projected.quotas,'codex',null,'standard'),null);
 assert.equal(usage.sessionQuotaProjection(session,agentUsage.projectAgentUsage(rows.filter(r=>r.key[0]!=='acpCapability'),'m'),'standard').quota,null);
 for(const override of [{env:{OPENAI_API_KEY:'synthetic'}},{codexAuth:{mode:'api-key'}},{magpieGatewayUrl:'https://example.invalid'},{brandId:'custom'}]) {
  const restricted=agentUsage.projectAgentUsage([{key:['agentConfig','official'],value:{...config,...override}},...rows.slice(1)],'m');
  assert.equal(usage.sessionQuotaProjection(session,restricted,'standard').quota,null);
  assert.ok(!JSON.stringify(restricted).includes('synthetic'));
 }
 const legacy=agentUsage.legacyAgentQuotas({'provider::official::codex::codex':quota(65)});
 const merged=agentUsage.mergeAgentQuotas(legacy,projected.quotas);
 assert.equal(merged.filter(q=>q.id==='codex').length,2);
 assert.equal(usage.selectSessionQuota(merged,'codex','official','standard').windows[0].usedPercent,0);
});

test('Android bundled session projection carries operation progress, replies and suppressed batch receipts', async () => {
 const {LoroDoc} = await import('loro-crdt/base64');
 const doc = new LoroDoc();
 const target={sessionId:'child',userTurnId:'request'};
 const success={type:'operation_completion',deliveryId:'delivery',operationId:'op',operationKind:'session_create',progressMessageId:'progress',completion:{type:'result',value:{items:[{status:'succeeded',target,assistantTurnId:'answer'}]}}};
 const entries=[
  {id:'progress',role:'system',items:[{type:'operation_progress',operationId:'op',operationKind:'session_create',items:[{target,label:'Research',status:'running'}]}]},
  {id:'success',role:'system',items:[success]},
  {id:'reply',role:'system',items:[{...success,deliveryId:'reply',operationKind:'session_chat',completion:{type:'result',value:{items:[{status:'succeeded',target,assistantTurnId:'answer',output:{text:'Answer ready'}}]}}}]},
  {id:'batch',role:'system',items:[{type:'operation_completion_batch',batchId:'batch',memberCount:2,deliveryStatus:'unknown',members:[success,{...success,deliveryId:'failure',completion:{type:'error',error:{code:'offline',message:'Machine offline',retryable:true}}}]}]},
 ];
 for(const entry of entries) doc.getList('history').push(entry);
 const snapshot=JSON.parse(JSON.stringify(projection.projectSession(doc,'live')));
 const item=id=>snapshot.entries.find(entry=>entry.id===id).items[0];
 assert.equal(snapshot.entries.find(entry=>entry.id==='progress').role,'system');
 assert.equal(item('progress').type,'operation_progress');
 assert.deepEqual(item('progress').operation.cards,[{id:'0',kind:'created',sessionId:'child',label:'Research',status:'running'}]);
 assert.deepEqual(item('success').operation,{cards:[],notices:[]});
 assert.equal(item('reply').operation.cards[0].kind,'reply');
 assert.equal(item('reply').operation.cards[0].reply,'Answer ready');
 assert.deepEqual(item('batch').operation.notices,[{kind:'batchUnknown',count:2},{kind:'failed',detail:'Machine offline'}]);
 assert.deepEqual(item('batch').operation.cards,[]);
});

test('Android bundled Loro projection reads windowed turns and full-history metadata without full history.toJSON()', async () => {
 const {LoroDoc,LoroList,LoroMap,LoroText} = await import('loro-crdt/base64');
 const doc = new LoroDoc();
 const history = doc.getList('history');
 for (let i = 0; i < 20; i += 1) {
  const user = history.pushContainer(new LoroMap());
  user.set('id', `u-${i}`);
  user.set('role', 'user');
  user.set('status', 'handled');
  user.set('finished', true);
  const input = user.setContainer('inputConfig', new LoroMap());
  if (i === 0) input.set('agentRoleId', 'role-android');
  input.set('modelId', i === 19 ? 'gpt-5' : 'gpt-4');
  const assistant = history.pushContainer(new LoroMap());
  assistant.set('id', `a-${i}`);
  assistant.set('role', 'assistant');
  assistant.set('userTurnId', `u-${i}`);
  assistant.set('finished', i < 19);
  const items = assistant.setContainer('items', new LoroList());
  const prose = items.pushContainer(new LoroMap());
  prose.set('type', 'text');
  prose.setContainer('text', new LoroText()).insert(0, `reply ${i}`);
 }
 doc.commit();
 const origDocToJSON = doc.toJSON;
 const origHistoryToJSON = history.toJSON;
 doc.toJSON = () => { throw new Error('unexpected doc.toJSON()'); };
 history.toJSON = () => { throw new Error('unexpected history.toJSON()'); };
 try {
  const first = projection.projectSession(doc, 'live', undefined, undefined, undefined, undefined, undefined, 34);
  assert.equal(first.entries.length, 6);
  assert.equal(first.billableTurnCount, 20);
  assert.equal(first.composer?.agentRoleId, 'role-android');
  assert.equal(first.composer?.modelId, 'gpt-5');
  const lastText = history.get(39).get('items').get(0).get('text');
  lastText.insert(lastText.length, ' +delta');
  doc.commit();
  const second = projection.projectSession(doc, 'live', undefined, undefined, undefined, undefined, undefined, 34);
  assert.strictEqual(second.entries[0], first.entries[0]);
  assert.equal(second.entries[5].items[0].text, 'reply 19 +delta');
 } finally {
  doc.toJSON = origDocToJSON;
  history.toJSON = origHistoryToJSON;
  doc.free();
 }
});

test('Android tool cards refresh on output-only edits while keeping large results out of the transcript', async () => {
 const {LoroDoc,LoroList,LoroMap} = await import('loro-crdt/base64');
 const doc = new LoroDoc();
 try {
  const reply = doc.getList('history').pushContainer(new LoroMap());
  reply.set('id', 'reply');
  reply.set('role', 'assistant');
  const tool = reply.setContainer('items',new LoroList()).pushContainer(new LoroMap());
  tool.set('type','tool_call');
  tool.set('toolCallId','read');
  const output = tool.setContainer('rawOutput', new LoroMap());
  output.set('result', 'x'.repeat(1024 * 1024));
  doc.commit();
  const first = projection.projectSession(doc,'live');
  const card = first.entries[0].items[0];
  assert.ok(card.hasDetail);
  assert.ok(JSON.stringify(first).length < 4096);
  output.set('result', 'revised');
  doc.commit();
  const next = projection.projectSession(doc,'live').entries[0].items[0];
  assert.equal(next.itemId,card.itemId);
  assert.ok(next.rev > card.rev);
 } finally { doc.free(); }
});

test('Android bundled session projection emits reply cards for session_chat and session_chat_many operation_progress', async () => {
 const {LoroDoc} = await import('loro-crdt/base64');
 const doc = new LoroDoc();
 const target={sessionId:'peer',userTurnId:'req-1'};
 const entries=[
  {id:'chat-progress',role:'system',items:[{type:'operation_progress',operationId:'op-chat',operationKind:'session_chat',items:[{target,label:'Reviewer',status:'running'}]}]},
  {id:'chat-many-progress',role:'system',items:[{type:'operation_progress',operationId:'op-chat-many',operationKind:'session_chat_many',items:[
   {target:{sessionId:'p1',userTurnId:'t1'},label:'One',status:'created'},
   {target:{sessionId:'p2',userTurnId:'t2'},label:'Two',status:'running'},
   {target:{sessionId:'p3',userTurnId:'t3'},label:'Three',status:'succeeded'},
   {target:{sessionId:'p4',userTurnId:'t4'},label:'Four',status:'failed'},
   {target:{sessionId:'p5',userTurnId:'t5'},label:'Five',status:'cancelled'},
  ]}]},
  {id:'create-many-progress',role:'system',items:[{type:'operation_progress',operationId:'op-create-many',operationKind:'session_create_many',items:[{target:{sessionId:'c1',userTurnId:'ct1'},label:'Child',status:'created'}]}]},
  {id:'chat-many-completion',role:'system',items:[{type:'operation_completion',deliveryId:'chat-many-done',operationId:'op-chat-many',operationKind:'session_chat_many',progressMessageId:'chat-many-progress',completion:{type:'result',value:{items:[{status:'succeeded',target:{sessionId:'p3',userTurnId:'t3'},label:'Three',assistantTurnId:'a3',output:{text:'Done'}}]}}}]},
  {id:'unknown-kind-progress',role:'system',items:[{type:'operation_progress',operationId:'op-future',operationKind:'session_future',items:[{target:{sessionId:'pf',userTurnId:'tf'},label:'Future',status:'running'}]}]},
  {id:'missing-target-progress',role:'system',items:[{type:'operation_progress',operationId:'op-malformed',operationKind:'session_chat',items:[{label:'No target',status:'running'},{target:{sessionId:'p-ok',userTurnId:'t-ok'},label:'Valid',status:'running'}]}]},
 ];
 for(const entry of entries) doc.getList('history').push(entry);
 const snapshot=JSON.parse(JSON.stringify(projection.projectSession(doc,'live')));
 const item=id=>snapshot.entries.find(entry=>entry.id===id).items[0];
 assert.deepEqual(item('chat-progress').operation,{cards:[{id:'0',kind:'reply',sessionId:'peer',label:'Reviewer',status:'running'}],notices:[]});
 assert.deepEqual(item('chat-many-progress').operation,{
  cards:[
   {id:'0',kind:'reply',sessionId:'p1',label:'One',status:'created'},
   {id:'1',kind:'reply',sessionId:'p2',label:'Two',status:'running'},
   {id:'2',kind:'reply',sessionId:'p3',label:'Three',status:'succeeded'},
   {id:'3',kind:'reply',sessionId:'p4',label:'Four',status:'failed'},
   {id:'4',kind:'reply',sessionId:'p5',label:'Five',status:'cancelled'},
  ],
  notices:[],
 });
 assert.deepEqual(item('create-many-progress').operation,{cards:[{id:'0',kind:'created',sessionId:'c1',label:'Child',status:'created'}],notices:[]});
 assert.equal(item('chat-many-completion').operation.cards.length,1);
 assert.equal(item('chat-many-completion').operation.cards[0].kind,'reply');
 assert.equal(item('chat-many-completion').operation.cards[0].reply,'Done');
 assert.deepEqual(item('unknown-kind-progress').operation,{cards:[],notices:[]});
 assert.deepEqual(item('missing-target-progress').operation,{cards:[{id:'1',kind:'reply',sessionId:'p-ok',label:'Valid',status:'running'}],notices:[]});
});
