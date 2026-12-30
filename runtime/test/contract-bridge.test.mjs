import test from 'node:test';
import assert from 'node:assert/strict';
import {contractBridge} from '../src/contract-bridge.mjs';
import {projectSettingsCommands} from '../src/project-settings-commands.mjs';
import {build} from 'esbuild';

test('Conversation Sync reads history providers for the signed-in workspace and selected project', async () => {
 const scope = {workspaceId:'workspace', userId:'owner'};
 const target = {action:'getHistory', machineId:'machine', localProjectId:'project'};
 const provider = {
  providerKey:'builtin:codex', provider:{cliType:'builtin', agentType:'codex'},
  label:'Codex', canSync:true, sessions:[],
 };
 let historyRequest;
 const bridge = contractBridge({receive(text) {
  const request = JSON.parse(text);
  if (request.method === 'projectSettings') historyRequest = request.payload;
  const payload = request.method === 'projectSettings' ? {outcome:'history', providers:[provider]} : {};
  globalThis.androidRuntimeMessage({type:'envelope', envelope:{...request, kind:'result', payload}});
 }}, () => {});
 try {
  const commands = projectSettingsCommands(bridge, () => scope);
  const result = await commands.projectSettings({...target, workspaceId:'other', userId:'other'});
  assert.deepEqual(result, {outcome:'history', providers:[provider]});
  assert.deepEqual(historyRequest, {...target, ...scope});
 } finally {
  delete globalThis.androidRuntimeMessage;
 }
});

test('historical diff results cross the native bridge without substituting later workspace edits', async () => {
 const bundle = await build({
  stdin: {
   contents: "export {turnDiff, fileDiff} from './files';",
   resolveDir: new URL('../vendor/cloud-runtime/src/runtime/', import.meta.url).pathname,
   loader: 'ts',
  },
  bundle: true, format: 'cjs', platform: 'browser', write: false,
  plugins: [{name: 'machine-transport', setup(builder) {
   builder.onResolve({filter: /^\.\/machine-rpc$/}, () => ({path: 'machine-rpc-fixture', external: true}));
   builder.onResolve({filter: /^\.\/local-projects$/}, () => ({path: 'unused-project-control', external: true, sideEffects: false}));
  }}],
 });
 const snapshot = text => ({kind: 'text', text: {encoding: 'plain', text, rawBytes: text.length}});
 let available = false;
 const module = {exports: {}};
 new Function('require', 'module', 'exports', bundle.outputFiles[0].text)(() => ({
  async sealedRpc(workspace, machine, method, owner, params) {
   assert.equal(workspace, 'workspace');
   assert.equal(machine, 'machine');
   assert.equal(owner, 'owner');
   assert.equal(params.sessionId, 'child');
   assert.equal(params.path, 'a.ts');
   if (method === 'code-collab/open-turn-diff') {
    assert.equal(params.turnId, 'e2');
    if (!available) return {status: 'unavailable', path: 'a.ts', reason: 'turn_unavailable', message: 'Historical contents are unavailable'};
    return {status: 'ok', path: 'a.ts', oldSnapshot: snapshot('value = 0\n'), newSnapshot: snapshot('value = 1\n')};
   }
   assert.equal(method, 'code-collab/open-current-diff');
   return {status: 'ok', path: 'a.ts', oldSnapshot: snapshot('value = 0\n'), newSnapshot: snapshot('value = 2\n')};
  },
 }), module, module.exports);
 const files = module.exports;
 const context = {workspaceId: 'workspace', machineId: 'machine', ownerSessionId: 'owner', getGrant: async () => ({}), signal: new AbortController().signal};
 const runtime = {async receive(text) {
  const request = JSON.parse(text);
  if (request.kind !== 'request') return;
  try {
   const payload = request.method === 'turnDiff' ? await files.turnDiff(context, request.payload) : {};
   globalThis.androidRuntimeMessage({type: 'envelope', envelope: JSON.stringify({...request, kind: 'result', payload})});
  } catch (error) {
   globalThis.androidRuntimeMessage({type: 'envelope', envelope: JSON.stringify({...request, kind: 'error', error: {code: error.message}})});
  }
 }};
 const bridge = contractBridge(runtime, () => {});
 try {
  await bridge.start('workspace', 'user', true);
  const args = {sessionId: 'child', entryId: 'e2', path: 'a.ts'};
  assert.deepEqual(await bridge.turnDiff(args), {
   status: 'unavailable', base: 'turn', path: 'a.ts', reason: 'turn_unavailable', message: 'Historical contents are unavailable',
  });
  available = true;
  const historical = await bridge.turnDiff(args);
  assert.equal(historical.base, 'turn');
  assert.deepEqual(historical.old, {kind: 'text', text: 'value = 0\n'});
  assert.deepEqual(historical.new, {kind: 'text', text: 'value = 1\n'});
  const current = await files.fileDiff(context, {sessionId: 'child', path: 'a.ts'});
  assert.equal(current.base, 'current');
  assert.deepEqual(current.new, {kind: 'text', text: 'value = 2\n'});
 } finally {delete globalThis.androidRuntimeMessage;}
});

test('contract bridge translates requests, events and native grant replies',async()=>{
 const sent=[], events=[];
 const runtime={receive(text){const e=JSON.parse(text);sent.push(e);if(e.kind==='request')globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:{}})});}};
 const bridge=contractBridge(runtime,e=>events.push(e));
 assert.equal(await bridge.ping(),true);
 await bridge.start('workspace','user',true);
 assert.deepEqual(sent.find(e=>e.method==='start').payload,{workspaceId:'workspace',userId:'user',active:true});
 await bridge.loadOlderSession({sessionId:'s'});
 assert.deepEqual(sent.find(e=>e.method==='loadOlderSession').payload,{sessionId:'s'});
 const version={ownedRequest:'frozen',ownedRevision:'qr1:'+'a'.repeat(64),steerTarget:'A'};
 const send={...version,sessionId:'s',machineId:'m',userId:'u',text:'guide',id:'i',guide:true,billingEntitlement:null};
 await bridge.sendTurn(send);
 assert.deepEqual(sent.at(-1).payload,send);
 await bridge.retryPendingInput({sessionId:'s',inputId:'i'});
 assert.deepEqual(sent.find(e=>e.method==='retryPendingInput').payload,{sessionId:'s',inputId:'i'});
 const inspect={sessionId:'s',inputId:'i',...version,readOnly:true,background:true};
 await bridge.retryPendingInput(inspect);
 assert.deepEqual(sent.at(-1).payload,inspect);
 await bridge.forgetPendingInput({sessionId:'s',inputId:'i'});
 assert.deepEqual(sent.find(e=>e.method==='forgetPendingInput').payload,{sessionId:'s',inputId:'i'});
 await bridge.workspaceChanges({sessionId:'s'});
 assert.deepEqual(sent.find(e=>e.method==='workspaceChanges').payload,{sessionId:'s'});
 await bridge.fileDiff({sessionId:'s',path:'a.ts'});
 assert.deepEqual(sent.find(e=>e.method==='fileDiff').payload,{sessionId:'s',path:'a.ts'});
 const event={v:1,gen:1,kind:'event',method:'session',payload:{sessionId:'s',session:'{}',synced:true}};
 globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify(event)});
 assert.equal(events.at(-1).sessionId,'s');
 globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...event,gen:0})});
 assert.equal(events.length,1);
 const request={v:1,gen:1,kind:'request',id:'grant-1',method:'grant',payload:{}};
 globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify(request)});
 assert.equal(events.at(-1).type,'grant');
 bridge.grant({token:'test-only',gatewayBaseUrl:'https://example.test',expiresIn:60});
 assert.equal(sent.at(-1).id,'grant-1');assert.equal(sent.at(-1).kind,'result');
 delete globalThis.androidRuntimeMessage;
});

import {providerCommands} from '../src/provider-commands.mjs';
test('provider adapter uses verified scope and retains auth-required refresh results',async()=>{
 const adapter=providerCommands({async agentProviders(input){assert.equal(input.workspaceId,'workspace');assert.equal(input.userId,'user');return {machines:[],providers:[],setups:[],catalog:[],authRequired:true};}},()=>({workspaceId:'workspace',userId:'user'}));
 assert.equal((await adapter.agentProviders({action:'refresh',workspaceId:'foreign',userId:'other',base:{id:'provider'}})).authRequired,true);
 const offline=providerCommands({agentProviders(){throw Error('must not run')}},()=>null);
 assert.deepEqual(await offline.agentProviders({action:'list'}),{error:'not_connected'});
});
test('provider failure hides private diagnostics and does not retry an uncertain write',async()=>{
 let applied=false;
 const adapter=providerCommands({async agentProviders(){assert.equal(applied,false);applied=true;throw Error('private backend diagnostic');}},()=>({workspaceId:'workspace',userId:'user'}));
 assert.deepEqual(await adapter.agentProviders({action:'delete',base:{id:'provider'}}),{error:'provider_write_unknown'});
 assert.equal(applied,true);
});
test('provider detail and interactive auth use native scope and redact failures', async()=>{
 const adapter=providerCommands({
  async agentProviderDetail(input){ assert.equal(input.workspaceId,'workspace');assert.equal(input.userId,'user');return {env:[{key:'EXAMPLE_TOKEN',hasValue:true}],revision:'opaque'}; },
  async agentProviderAuth(input){ assert.equal(input.workspaceId,'workspace');assert.equal(input.userId,'user');assert.equal(input.values.key,'synthetic');throw Error('credential diagnostic'); }
 },()=>({workspaceId:'workspace',userId:'user'}));
 assert.deepEqual((await adapter.agentProviderDetail({machineId:'machine',id:'provider',workspaceId:'other'})).env,[{key:'EXAMPLE_TOKEN',hasValue:true}]);
 assert.deepEqual(await adapter.agentProviderAuth({action:'submit',values:{key:'synthetic'},userId:'other'}),{error:'provider_write_unknown'});
});
import {roleCommands} from '../src/role-commands.mjs';
test('role settings use the verified scope, keep known refusals and report other write failures as unknown',async()=>{
 let writes=0;
 const adapter=roleCommands({async agentRoles(input){
  assert.equal(input.workspaceId,'workspace');assert.equal(input.userId,'user');
  if(input.action==='list')return {roles:[],agents:[]};
  writes++;
  throw Error(input.action==='delete'?'role_read_only':'private backend diagnostic');
 }},()=>({workspaceId:'workspace',userId:'user'}));
 assert.deepEqual(await adapter.agentRoleSettings({action:'list',workspaceId:'foreign',userId:'other'}),{roles:[],agents:[]});
 assert.deepEqual(await adapter.agentRoleSettings({action:'delete',base:{id:'r'}}),{error:'role_read_only'});
 assert.deepEqual(await adapter.agentRoleSettings({action:'save',id:'r',base:null,fields:{}}),{error:'role_write_unknown'});
 assert.equal(writes,2);
 assert.deepEqual(await adapter.agentRoleSettings({action:'drop'}),{error:'role_invalid'});
 const offline=roleCommands({agentRoles(){throw Error('must not run')}},()=>null);
 assert.deepEqual(await offline.agentRoleSettings({action:'list'}),{error:'not_connected'});
});
import {shortcutCommands} from '../src/shortcut-commands.mjs';
test('shortcut settings use the verified scope and report an uncertain save as unknown',async()=>{
 const adapter=shortcutCommands({async promptShortcuts(input){
  assert.equal(input.workspaceId,'workspace');assert.equal(input.userId,'user');
  if(input.action==='list')return {action:'list',entries:[]};
  throw Error(input.action==='read'?'shortcut_changed':'private backend diagnostic');
 }},()=>({workspaceId:'workspace',userId:'user'}));
 assert.deepEqual(await adapter.shortcutSettings({action:'list',workspaceId:'foreign'}),{action:'list',entries:[]});
 assert.deepEqual(await adapter.shortcutSettings({action:'read',entry:{}}),{error:'shortcut_changed'});
 assert.deepEqual(await adapter.shortcutSettings({action:'save',value:{}}),{error:'shortcut_write_unknown'});
 assert.deepEqual(await adapter.shortcutSettings({action:'delete'}),{error:'invalid_shortcut'});
 assert.deepEqual(await shortcutCommands({},()=>null).shortcutSettings({action:'list'}),{error:'not_connected'});
});
test('browse files forwards listDir and readFile to the shared runtime unchanged',async()=>{
 const sent=[];
 const runtime={receive(text){const e=JSON.parse(text);sent.push(e);if(e.kind==='request')globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:e.method==='listDir'?{entries:[],truncated:false}:{status:'error',path:'a.md',code:'file_not_found'}})});}};
 const bridge=contractBridge(runtime,()=>{});
 await bridge.start('workspace','user',true);
 assert.deepEqual(await bridge.listDir({workspaceId:'workspace',sessionId:'s',relativePath:'docs',userId:'user'}),{entries:[],truncated:false});
 assert.deepEqual(sent.at(-1).payload,{workspaceId:'workspace',sessionId:'s',relativePath:'docs',userId:'user'});
 assert.equal((await bridge.readFile({sessionId:'s',path:'a.md'})).code,'file_not_found');
 assert.deepEqual([sent.at(-1).method,sent.at(-1).payload],['readFile',{sessionId:'s',path:'a.md'}]);
 delete globalThis.androidRuntimeMessage;
});
test('previewToken and automationToken share requests go to native once, only for this workspace, and pass status refusals through',async()=>{
 const sent=[], events=[];
 const runtime={receive(text){const e=JSON.parse(text);sent.push(e);if(e.kind==='request')globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:{}})});}};
 const bridge=contractBridge(runtime,e=>events.push(e));
 await bridge.start('workspace','user',true);
 const intent=workspaceId=>({workspaceId,machineId:'m',sessionId:'s',runtimeNonce:'n',requestId:'r',operation:{action:'revoke'}});
 const ask=(id,workspaceId,operation='previewToken')=>globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({v:1,gen:1,kind:'request',id,method:'shareRequest',payload:{workspaceId:'workspace',operation,args:{intent:intent(workspaceId)}}})});
 ask('t1','workspace');
 assert.deepEqual(events.at(-1),{type:'machineToken',requestId:'t1',operation:'previewToken',intent:JSON.stringify(intent('workspace'))});
 assert.equal(bridge.machineToken('t1',{value:'request-token'}),true);
 assert.deepEqual([sent.at(-1).id,sent.at(-1).kind,sent.at(-1).payload],['t1','result',{value:'request-token'}]);
 assert.equal(bridge.machineToken('t1',{value:'again'}),false);
 ask('t2','workspace');
 bridge.machineToken('t2',{value:{status:403,extra:'dropped'}});
 assert.deepEqual(sent.at(-1).payload,{value:{status:403}});
 ask('t3','workspace');
 bridge.machineToken('t3',null);
 assert.deepEqual([sent.at(-1).kind,sent.at(-1).error.code],['error','machine_token_unavailable']);
 ask('a1','workspace','automationToken');
 assert.deepEqual(events.at(-1),{type:'machineToken',requestId:'a1',operation:'automationToken',intent:JSON.stringify(intent('workspace'))});
 bridge.machineToken('a1',{value:{status:403,extra:'dropped'}});
 assert.deepEqual(sent.at(-1).payload,{value:{status:403}});
 for(const operation of ['rpcContext','rpcIdentity']){
  ask(operation,'workspace',operation);
  assert.deepEqual(events.at(-1),{type:'machineToken',requestId:operation,operation,intent:JSON.stringify(intent('workspace'))});
  assert.equal(bridge.machineToken(operation,{value:'{"verified":true}'}),true);
  assert.deepEqual(sent.at(-1).payload,{value:'{"verified":true}'});
  ask(operation+'-denied','workspace',operation);
  assert.equal(bridge.machineToken(operation+'-denied',{value:{status:403,body:'private'}}),true);
  assert.deepEqual(sent.at(-1).payload,{value:{status:403}});
 }
 const before=events.length;
 ask('t4','other');
 ask('t5','workspace','saveSecret');
 assert.equal(events.length,before);
 assert.deepEqual(sent.slice(-2).map(e=>[e.id,e.kind]),[['t4','error'],['t5','error']]);
 const historyIntent={workspaceId:'workspace',machineId:'m',sessionId:'s'};
 const historyRequest={v:1,gen:1,kind:'request',id:'h1',method:'shareRequest',payload:{
  workspaceId:'workspace',operation:'historyToken',args:{intent:historyIntent}
 }};
 const historyEvents=events.length;
 globalThis.androidRuntimeMessage({type:'envelope',envelope:historyRequest});
 assert.equal(events.length,historyEvents);
 assert.equal(sent.at(-1).error.code,'unsupported_method');
 delete globalThis.androidRuntimeMessage;
});
test('session command forwards optional historyStart and historyAnchorId to openSession',async()=>{
 const sent=[];
 const runtime={receive(text){const e=JSON.parse(text);sent.push(e);if(e.kind==='request')globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:{}})});}};
 const bridge=contractBridge(runtime,()=>{});
 await bridge.session('s1');
 assert.deepEqual(sent.at(-1).payload,{sessionId:'s1'});
 await bridge.session('s2',12);
 assert.deepEqual(sent.at(-1).payload,{sessionId:'s2',historyStart:12});
 await bridge.session('s3',undefined,'turn-42');
 assert.deepEqual(sent.at(-1).payload,{sessionId:'s3',historyAnchorId:'turn-42'});
 delete globalThis.androidRuntimeMessage;
});
test('preview controls forward to the shared runtime with their long deadlines',async()=>{
 const sent=[];
 const runtime={receive(text){const e=JSON.parse(text);sent.push(e);if(e.kind==='request')globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:e.method==='sessionPreview'?{url:'https://a-b.trycloudflare.com/?__lody_preview_token=t'}:{success:true,devices:[]}})});}};
 const bridge=contractBridge(runtime,()=>{});
 await bridge.start('workspace','user',true);
 assert.equal((await bridge.sessionPreview({sessionId:'s',userId:'user',action:'create'})).url,'https://a-b.trycloudflare.com/?__lody_preview_token=t');
 assert.deepEqual(await bridge.androidEmulatorControl({workspaceId:'workspace',sessionId:'s',userId:'user',command:{action:'list'}}),{success:true,devices:[]});
 assert.deepEqual([sent.at(-1).method,sent.at(-1).payload.command],['androidEmulatorControl',{action:'list'}]);
 await bridge.iosSimulatorControl({workspaceId:'workspace',sessionId:'s',userId:'user',command:{action:'status'}});
 assert.equal(sent.at(-1).method,'iosSimulatorControl');
 delete globalThis.androidRuntimeMessage;
});

test('vendored preview runtime accepts tokenless and tokenized quick tunnel URLs and rejects empty tokens',async()=>{
 const {build}=await import('esbuild');
 const compiled=await build({
  entryPoints:[new URL('../vendor/cloud-runtime/src/runtime/preview.ts',import.meta.url).pathname],
  bundle:true,platform:'browser',format:'esm',write:false,external:['loro-crdt/base64'],
 });
 const preview=await import('data:text/javascript;base64,'+Buffer.from(compiled.outputFiles[0].text).toString('base64'));
 assert.equal(preview.viewerUrl('https://calm-river-demo.trycloudflare.com/','/docs?x=1'),'https://calm-river-demo.trycloudflare.com/docs?x=1');
 assert.equal(preview.viewerUrl('https://calm-river-demo.trycloudflare.com/?__lody_preview_token=abc','/docs?x=1'),'https://calm-river-demo.trycloudflare.com/docs?x=1&__lody_preview_token=abc');
 assert.equal(preview.viewerUrl('https://calm-river-demo.trycloudflare.com/?__lody_preview_token='),undefined);
 assert.equal(preview.viewerUrl('https://calm-river-demo.trycloudflare.com/','//evil.example/'),undefined);
 assert.equal(preview.viewerUrl('https://evil.example/?__lody_preview_token=abc'),undefined);
 const expiresAt=1_800_000_060_000;
 const rpc=async(method)=>method==='machine/preview-control'
  ?{result:{success:true,runtimeNonce:'nonce-1'}}
  :{result:{success:true,expiresAt,connection:{status:'active',publicUrl:'https://calm-river-demo.trycloudflare.com/'}}};
 const base={workspaceId:'w',machineId:'m',sessionId:'s',userId:'u',target:{protocol:'http',host:'localhost',port:5173,path:'/app'},rpc,mintToken:async()=>'signed'};
 assert.deepEqual(await preview.createPreview(base),{url:'https://calm-river-demo.trycloudflare.com/app',expiresAt,active:true});
 assert.deepEqual(await preview.statusPreview(base),{url:'https://calm-river-demo.trycloudflare.com/app',expiresAt,active:true});
});

test('session writes satisfy the shared runtime contract, which rejects a missing billing entitlement',async()=>{
 const {build}=await import('esbuild');
 const compiled=await build({entryPoints:[new URL('../vendor/cloud-runtime/src/contract/methods.ts',import.meta.url).pathname],bundle:true,platform:'node',format:'esm',write:false});
 const {runtimeCalls}=await import('data:text/javascript;base64,'+Buffer.from(compiled.outputFiles[0].text).toString('base64'));
 // Answer as the shared channel does: params that fail the method's schema are `invalid_params`.
 const creations=[];
 const runtime={receive(text){const e=JSON.parse(text);if(e.kind!=='request')return;
  const spec=runtimeCalls[e.method], parsed=spec?.params.safeParse(e.payload), valid=!spec || parsed.success;
  if(e.method==='createSession' && parsed?.success) creations.push(parsed.data);
  globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify(valid?{...e,kind:'result',payload:{state:'created'}}:{...e,kind:'error',payload:undefined,error:{code:'invalid_params',retryable:false}})});}};
 const bridge=contractBridge(runtime,()=>{});
 await bridge.start('workspace','user',true);
 // The new-chat adapter's payload for a plain chat (absent fields do not cross the JSON envelope).
 assert.equal((await bridge.createSession({workspaceId:'workspace',userId:'user',preferRoost:false,sessionId:'11111111-1111-4111-8111-111111111111',machineId:'m',agentConfigId:'a',projectId:undefined,branch:undefined,useWorktree:false,title:'hi'})).state,'created');
 // A local project's worktree choice must survive the contract into the runtime handler, which
 // writes `project.useWorktree`; the schema may not strip it.
 assert.equal((await bridge.createSession({workspaceId:'workspace',userId:'user',preferRoost:false,sessionId:'11111111-1111-4111-8111-111111111112',machineId:'m',agentConfigId:'a',projectId:'m:local:p',useWorktree:true,title:'hi'})).state,'created');
 assert.deepEqual(creations.map(c=>c.useWorktree),[false,true]);
 // The message action adapter's payloads for an edit and a fork.
 for(const action of ['read','send'])
  assert.equal((await bridge.editSession({action,sessionId:'s',expectedUserTurnId:'t',...(action==='send'?{id:'u',text:'edited',retainedIds:[]}:{}),workspaceId:'workspace',userId:'user'})).state,'created');
 assert.equal((await bridge.forkSession({action:'send',sourceSessionId:'s',sourceTurnId:'t',targetSessionId:'11111111-1111-4111-8111-111111111112',workspaceId:'workspace',userId:'user'})).state,'created');
 for(const state of ['pending','accepted','queued','settled','not_saved','terminal'])
  assert.equal(runtimeCalls.retryPendingInput.result.safeParse({id:'i',state}).success,true,state);
 assert.equal(runtimeCalls.sendTurn.result.safeParse({id:'i',state:'accepted',rpcAccepted:false}).success,true);
 delete globalThis.androidRuntimeMessage;
});

test('status view commands, presets, read receipts and the read-only start satisfy the shared contract',async()=>{
 const {build}=await import('esbuild');
 const compiled=await build({entryPoints:[new URL('../vendor/cloud-runtime/src/contract/methods.ts',import.meta.url).pathname],bundle:true,platform:'node',format:'esm',write:false});
 const {runtimeCalls}=await import('data:text/javascript;base64,'+Buffer.from(compiled.outputFiles[0].text).toString('base64'));
 const sent=[];
 // Answer as the shared channel does: params failing a method's schema are `invalid_params`.
 const results={statusViewCommand:{writes:2},setParentConversation:{writes:1},snoozePresets:{nowMs:1,presets:[{id:'oneHour',until:3600001,countdown:'1h'}]},controlTurn:{state:'accepted'}};
 const runtime={receive(text){const e=JSON.parse(text);if(e.kind!=='request')return;sent.push(e);
  const spec=runtimeCalls[e.method];
  const reply=e.method==='hello'?{...e,kind:'result',payload:{}}
   :spec && spec.params.safeParse(e.payload).success?{...e,kind:'result',payload:results[e.method]??{}}
   :{...e,kind:'error',payload:undefined,error:{code:spec?'invalid_params':'unsupported_method',retryable:false}};
  globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify(reply)});}};
 const bridge=contractBridge(runtime,()=>{});
 // A viewer's runtime is told so at start; the runtime then offers no status, pin or section action.
 await bridge.start('workspace','user',true,true);
 assert.equal(sent.find(e=>e.method==='start').payload.workspaceReadOnly,true);
 await bridge.start('workspace','user',true);
 assert.equal('workspaceReadOnly' in sent.filter(e=>e.method==='start').at(-1).payload,false);
 assert.deepEqual(await bridge.markSessionRead({workspaceId:'workspace',sessionId:'s',lastReadAt:5}),{});
 await assert.rejects(bridge.markSessionRead({workspaceId:'workspace',sessionId:'s'}),/invalid_params/);
 // The planner command travels whole with the list it came from; the runtime plans and writes it.
 const command={type:'move',sessionId:'s',to:{area:'pinned',sectionId:null},beforeId:'t'};
 assert.deepEqual(await bridge.statusViewCommand({workspaceId:'workspace',command,scope:'mine'}),{writes:2});
 assert.deepEqual(sent.at(-1).payload,{workspaceId:'workspace',command,scope:'mine'});
 for(const native of [{type:'snooze',sessionId:'s',until:9,includeOpened:true},{type:'settle',sessionId:'s',includeOpened:false},{type:'moveToFocus',sessionId:'s',includeOpened:false},
  {type:'setPinned',sessionId:'s',pinned:true},{type:'move',sessionId:'s',to:{area:'focus'},beforeId:null},{type:'createSection',sectionId:'x',name:'Ops'},
  {type:'renameSection',sectionId:'x',name:'Ops 2'},{type:'deleteSection',sectionId:'x'},{type:'moveSection',sectionId:'x',beforeId:null}])
  assert.deepEqual(await bridge.statusViewCommand({workspaceId:'workspace',command:native}),{writes:2},native.type);
 // Runtime-only planner commands are refused at the boundary.
 await assert.rejects(bridge.statusViewCommand({workspaceId:'workspace',command:{type:'touchOnSend',sessionId:'s'}}),/invalid_params/);
 // Set / Change parent and Detach as standalone write parentConversationId through their own method.
 assert.deepEqual(await bridge.setParentConversation({workspaceId:'workspace',sessionId:'s',parentConversationId:'p'}),{writes:1});
 assert.deepEqual(await bridge.setParentConversation({workspaceId:'workspace',sessionId:'s',parentConversationId:null}),{writes:1});
 assert.deepEqual(sent.at(-1).payload,{workspaceId:'workspace',sessionId:'s',parentConversationId:null});
 await assert.rejects(bridge.setParentConversation({workspaceId:'workspace',sessionId:'s'}),/invalid_params/);
 assert.equal((await bridge.snoozePresets({})).presets[0].until,3600001);
 assert.deepEqual(await bridge.conversationShareMessages({workspaceId:'workspace',sessionId:'s'}),{});
 await assert.rejects(bridge.conversationShareMessages({workspaceId:'workspace',sessionId:''}),/invalid_params/);
 assert.deepEqual(await bridge.mcpCatalog({workspaceId:'workspace'}),{});
 await assert.rejects(bridge.mcpCatalog({workspaceId:''}),/invalid_params/);
 assert.equal(runtimeCalls.sendTurn.params.safeParse({workspaceId:'workspace',sessionId:'s',id:'t',userId:'u',machineId:'m',cliType:'builtin',agentType:'codex',text:'hi',mcpServerIds:['m1'],billingEntitlement:null}).success,true);
 assert.equal(runtimeCalls.sendTurn.params.safeParse({workspaceId:'workspace',sessionId:'s',id:'t',userId:'u',machineId:'m',cliType:'builtin',agentType:'codex',text:'hi',mcpServerIds:[],billingEntitlement:null}).success,true);
 // Message queue management actions satisfy the shared contract and refuse invalid shapes.
 for(const action of [
  {action:'remove',sessionId:'s',itemId:'cid:1@p:Map'},
  {action:'reorder',sessionId:'s',orderedIds:['cid:2@p:Map','cid:1@p:Map']},
  {action:'lock',sessionId:'s',itemId:'cid:1@p:Map'},
  {action:'unlock',sessionId:'s',itemId:'cid:1@p:Map'},
  {action:'save',sessionId:'s',itemId:'cid:1@p:Map',userId:'u',text:'updated',retainedIds:['kept:0'],attachmentBlocks:[],configChanged:true,modelId:{value:'m1'},reasoningEffort:{value:'high'},modeId:'plan',agentRoleId:{value:null},configOptionValues:{plan:true}},
  {action:'send',sessionId:'s',machineId:'m',itemId:'cid:1@p:Map',userId:'u'},
 ]){
  assert.deepEqual(await bridge.manageMessageQueue(action),{},action.action);
 }
 await assert.rejects(bridge.manageMessageQueue({action:'remove',sessionId:'s',itemId:''}),/invalid_params/);
 assert.deepEqual(await bridge.controlTurn({sessionId:'s',machineId:'m',turnId:'t1',action:'stop'}),{state:'accepted'});
 assert.deepEqual(sent.at(-1).payload,{sessionId:'s',machineId:'m',turnId:'t1',action:'stop'});
 assert.deepEqual(await bridge.controlTurn({sessionId:'s',machineId:'m',turnId:'t1',action:'steer',messageId:'q1',interrupt:true}),{state:'accepted'});
 assert.deepEqual(sent.at(-1).payload,{sessionId:'s',machineId:'m',turnId:'t1',action:'steer',messageId:'q1',interrupt:true});
 assert.deepEqual(await bridge.controlTurn({sessionId:'s',machineId:'m',turnId:'t1',action:'steer',messageId:'q1',interrupt:false}),{state:'accepted'});
 assert.deepEqual(sent.at(-1).payload,{sessionId:'s',machineId:'m',turnId:'t1',action:'steer',messageId:'q1',interrupt:false});
 await assert.rejects(bridge.controlTurn({sessionId:'s',machineId:'m',turnId:'',action:'stop'}),/invalid_params/);
 delete globalThis.androidRuntimeMessage;
});

test('conversation session actions cross the bridge with their payloads',async()=>{
 const sent=[];
 const runtime={receive(text){const e=JSON.parse(text);sent.push(e);if(e.kind==='request')globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:{method:e.method}})});}};
 const bridge=contractBridge(runtime,()=>{});
 const cases=[
  ['renameSession',{workspaceId:'workspace',sessionId:'s',title:'New title'}],
  ['setSessionOwner',{workspaceId:'workspace',sessionId:'s',userId:'u'}],
  ['deleteSession',{workspaceId:'workspace',sessionId:'s',sessionIds:['s','child']}],
  ['sessionWorkspacePath',{workspaceId:'workspace',sessionId:'s'}],
  ['conversationMarkdown',{workspaceId:'workspace',sessionId:'s',participants:{u:'U'},incompleteNotice:'…'}],
 ];
 try {
  for(const [method,args] of cases){
   assert.deepEqual(await bridge[method](args),{method});
   assert.deepEqual(sent.filter(e=>e.method===method).at(-1).payload,args);
  }
 } finally {delete globalThis.androidRuntimeMessage;}
});

test('requestGrant reuses a fresh workspace grant and refetches after invalidate or workspace switch',async()=>{
 const events=[];
 const runtime={receive(text){const e=JSON.parse(text);if(e.kind!=='request')return;
  globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:{}})});}};
 const bridge=contractBridge(runtime,event=>events.push(event));
 await bridge.start('w1','u1',true);
 bridge.grant({token:'tok-1',gatewayBaseUrl:'https://streams.example.org',expiresIn:300});
 // Fresh grant resolves locally without asking native for another token.
 assert.deepEqual(await bridge.requestGrant(),{token:'tok-1',gatewayBaseUrl:'https://streams.example.org',expiresIn:300});
 assert.equal(events.filter(e=>e.type==='grant').length,0);
 // Invalidating the active token forces a fresh native request.
 bridge.invalidateGrant('tok-1');
 const nextGrant=bridge.requestGrant();
 assert.equal(events.filter(e=>e.type==='grant').length,1);
 bridge.grant({token:'tok-2',gatewayBaseUrl:'https://streams.example.org',expiresIn:300});
 assert.deepEqual(await nextGrant,{token:'tok-2',gatewayBaseUrl:'https://streams.example.org',expiresIn:300});
 // Switching workspaces clears the cached grant.
 await bridge.start('w2','u1',true);
 const switchedGrant=bridge.requestGrant();
 assert.equal(events.filter(e=>e.type==='grant').length,2);
 bridge.grant({token:'tok-3',gatewayBaseUrl:'https://streams.example.org',expiresIn:300});
 assert.deepEqual(await switchedGrant,{token:'tok-3',gatewayBaseUrl:'https://streams.example.org',expiresIn:300});
 delete globalThis.androidRuntimeMessage;
});

test('pre-connect grant satisfies the first runtime grant request once and clears on workspace switch',async()=>{
 const sent=[], events=[];
 const runtime={receive(text){
  const e=JSON.parse(text); sent.push(e);
  if(e.kind==='request' && e.method==='start') {
   // Simulate vendor/cloud-runtime `start` synchronously requesting a grant before returning.
   globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({v:1,gen:1,kind:'request',id:'g-start',method:'grant',payload:{}})});
   globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:{}})});
  } else if(e.kind==='request') {
   globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:{}})});
  }
 }};
 const bridge=contractBridge(runtime,event=>events.push(event));
 try {
  bridge.grant({token:'initial-tok',gatewayBaseUrl:'https://streams.example.org',expiresIn:300});
  await bridge.start('w1','u1',true);
  assert.equal(events.filter(e=>e.type==='grant').length,0,'initial grant must answer start without a second native fetch');
  const firstReply=sent.find(e=>e.id==='g-start' && e.kind==='result');
  assert.equal(firstReply?.payload?.token,'initial-tok');
  // A subsequent runtime grant request (e.g. after 401/expiry) must ask native for a fresh grant.
  globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({v:1,gen:1,kind:'request',id:'g-second',method:'grant',payload:{}})});
  assert.equal(events.filter(e=>e.type==='grant').length,1);
  bridge.grant({token:'fresh-tok',gatewayBaseUrl:'https://streams.example.org',expiresIn:300});
  assert.equal(sent.find(e=>e.id==='g-second' && e.kind==='result')?.payload?.token,'fresh-tok');
  // Switching workspaces discards any unconsumed prefetched grant from the old workspace.
  bridge.grant({token:'stale-w1',gatewayBaseUrl:'https://streams.example.org',expiresIn:300});
  const beforeSwitch=events.filter(e=>e.type==='grant').length;
  await bridge.start('w2','u1',true);
  assert.equal(events.filter(e=>e.type==='grant').length,beforeSwitch+1);
 } finally {delete globalThis.androidRuntimeMessage;}
});

import {createDispatcher} from '../src/dispatch.mjs';
test('contract errors preserve their bounded code across dispatch to native',async()=>{
 const replies=[];
 const runtime={receive(text){const e=JSON.parse(text);if(e.kind!=='request')return;
  if(e.method==='readFile')globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'error',error:{code:'metadata_not_ready',retryable:false}})});
  else globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify({...e,kind:'result',payload:{}})});
 }};
 const bridge=contractBridge(runtime,()=>{});
 try {
  const dispatch=createDispatcher({},reply=>replies.push(reply),{readFile:(sessionId,path)=>bridge.readFile({sessionId,path})});
  await dispatch({id:'r1',method:'readFile',args:['s1','README.md']});
  assert.deepEqual(replies,[{type:'reply',id:'r1',error:'runtime_command_failed:metadata_not_ready'}]);
 } finally {delete globalThis.androidRuntimeMessage;}
});

test('contract bridge reference-counts session reserves across concurrent holds and clears them on scope switch',async()=>{
 const {build}=await import('esbuild');
 const compiled=await build({entryPoints:[new URL('../vendor/cloud-runtime/src/contract/methods.ts',import.meta.url).pathname],bundle:true,platform:'node',format:'esm',write:false});
 const {runtimeCalls}=await import('data:text/javascript;base64,'+Buffer.from(compiled.outputFiles[0].text).toString('base64'));
 const sent=[];
 const runtime={receive(text){const e=JSON.parse(text);if(e.kind!=='request')return;sent.push(e);
  const spec=runtimeCalls[e.method];
  const valid=e.method==='hello' || (spec && spec.params.safeParse(e.payload).success);
  globalThis.androidRuntimeMessage({type:'envelope',envelope:JSON.stringify(valid?{...e,kind:'result',payload:{}}:{...e,kind:'error',payload:undefined,error:{code:'invalid_params',retryable:false}})});}};
 const bridge=contractBridge(runtime,()=>{});
 try {
  await bridge.start('w1','u1',true);
  await bridge.ensureSession({sessionId:'s1'});
  await bridge.ensureSession({sessionId:'s1'});
  await bridge.ensureSession({sessionId:'s2'});
  const released=()=>sent.filter(e=>e.method==='releaseReserve').map(e=>e.payload.sessionId);
  await bridge.releaseReserve({sessionId:'s1'});
  assert.deepEqual(released(),[],'still held by the second concurrent caller');
  await bridge.releaseReserve({sessionId:'s2'});
  assert.deepEqual(released(),['s2']);
  await bridge.releaseReserve({sessionId:'s1'});
  assert.deepEqual(released(),['s2','s1']);
  assert.equal(await bridge.closeSession(),true);
  assert.equal(sent.at(-1).method,'closeSession');
  // Switching workspace resets any stale local refcount so a subsequent release forwards cleanly.
  await bridge.ensureSession({sessionId:'s3'});
  await bridge.ensureSession({sessionId:'s3'});
  await bridge.start('w2','u1',true);
  await bridge.releaseReserve({sessionId:'s3'});
  assert.deepEqual(released(),['s2','s1','s3']);
 } finally {delete globalThis.androidRuntimeMessage;}
});
test('an Agent change refused by the machine keeps its reason and hides every other diagnostic',async()=>{
 for (const code of ['machine_outdated','machine_unavailable','invalid_provider_env','invalid_provider_credential','invalid_provider_preset','invalid_provider_endpoint','provider_refresh_failed','provider_conflict','provider_title_managed','agent_config_channel_unavailable']) {
  const adapter=providerCommands({async agentProviders(){throw Error(code);}},()=>({workspaceId:'workspace',userId:'user'}));
  assert.deepEqual(await adapter.agentProviders({action:'save',id:'a',machineId:'m',base:null,fields:{}}),{error:code});
 }
 const adapter=providerCommands({async agentProviders(){throw Error('machine said: secret-token');}},()=>({workspaceId:'workspace',userId:'user'}));
 assert.deepEqual(await adapter.agentProviders({action:'save',id:'a',machineId:'m',base:null,fields:{}}),{error:'provider_write_unknown'});
});

test('GitLab settings requests carry the native identity and keep runtime codes apart from computer messages', async () => {
 const {gitHostCommands} = await import('../src/git-host-commands.mjs');
 const scope = {workspaceId:'workspace', userId:'owner'};
 const requests = [];
 const bridge = contractBridge({receive(text) {
  const request = JSON.parse(text);
  if (request.method === 'gitHosts') requests.push(request.payload);
  if (request.method === 'gitHosts' && request.payload.action === 'test') {
   globalThis.androidRuntimeMessage({type:'envelope', envelope:{...request, kind:'error', error:{code:'machine_unavailable', retryable:false}}});
   return;
  }
  const payload = request.method === 'gitHosts' ? {error:'Invalid Git host URL'} : {};
  globalThis.androidRuntimeMessage({type:'envelope', envelope:{...request, kind:'result', payload}});
 }}, () => {});
 try {
  const commands = gitHostCommands(bridge, () => scope);
  const input = {baseUrl:'https://git.example.com', authMode:'token', token:'glpat-x'};
  assert.deepEqual(
   await commands.gitHosts({action:'upsert', machineId:'m1', input, workspaceId:'other', userId:'other'}),
   {error:'Invalid Git host URL'},
  );
  assert.deepEqual(requests[0], {action:'upsert', machineId:'m1', input, ...scope});
  assert.deepEqual(await commands.gitHosts({action:'test', machineId:'m1', instanceId:'gitlab:x'}), {failure:'machine_unavailable'});
  await commands.gitHosts({action:'list-repos', machineId:'m1', perPage:30});
  await commands.gitHosts({action:'list-github-prs', machineId:'m1', repoFullName:'LodyAI/Lody', states:'open', limit:50});
  await commands.gitHosts({action:'list-gitlab-mrs', machineId:'m1', repoPath:'group/app', baseUrl:'https://gitlab.example.com', states:'open', limit:50});
  assert.equal(requests.at(-3).action, 'list-repos');
  assert.equal(requests.at(-2).action, 'list-github-prs');
  assert.equal(requests.at(-1).action, 'list-gitlab-mrs');
  assert.deepEqual(await commands.gitHosts({action:'drop'}), {failure:'git_hosts_invalid'});
  assert.deepEqual(await gitHostCommands(bridge, () => undefined).gitHosts({action:'machines'}), {failure:'not_connected'});
 } finally {
  delete globalThis.androidRuntimeMessage;
 }
});
