import test from 'node:test';
import assert from 'node:assert/strict';
import {createCommands,sessionTurnPayload} from '../src/create-commands.mjs';
const input={sessionId:'11111111-1111-4111-8111-111111111111',turnId:'22222222-2222-4222-8222-222222222222',machineId:'m',agentConfigId:'a',text:'hello'};
function fixture(state='created',session) {
 const calls=[];const runtime={creationOptions:()=>({agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],capabilities:[]}),createSession:async a=>{calls.push(['create',a]);return {state,...(session?{session}:{})}},ensureSession:async()=>calls.push(['ensure'])};
 const c=createCommands(runtime,async a=>{calls.push(['send',a]);return {state:'accepted',id:a.id}},()=>({workspaceId:'w',userId:'u'}));return {c,calls};
}
test('invalid selection is rejected before any writes',async()=>{const {c,calls}=fixture();assert.equal((await c.createSession({...input,agentConfigId:'wrong'})).state,'rejected');assert.equal(calls.length,0);});
test('createSession writes the session only and leaves its first turn to the outbox',async()=>{
 const {c,calls}=fixture();
 assert.equal((await c.createSession(input)).state,'created');
 assert.deepEqual(calls.map(x=>x[0]),['create']);
 assert.equal(calls[0][1].sessionId,input.sessionId);
 assert.equal(calls[0][1].title,'hello');
});
test('createSession carries the runtime session snapshot for Home',async()=>{
 const session={id:input.sessionId,machineId:'m',projectId:'m:local:p',title:'hello',status:'idle',archived:false,pinned:false,createdAt:'now'};
 const {c}=fixture('created',session);
 assert.deepEqual((await c.createSession(input)).session,session);
});
test('an uncertain createSession is never sent and a reader retry may repeat it',async()=>{
 const {c,calls}=fixture('unknown');
 assert.equal((await c.createSession(input)).state,'unknown');
 assert.equal((await c.createSession(input)).state,'unknown');
 assert.deepEqual(calls.map(x=>x[0]),['create','create']);
});
test('a refused createSession writes nothing',async()=>{
 const {c,calls}=fixture();
 assert.equal((await c.createSession({...input,agentConfigId:'wrong'})).state,'rejected');
 await assert.rejects(c.createSession({...input,turnId:'not-a-uuid'}),/invalid_creation/);
 assert.equal(calls.length,0);
});
test('a local project creation passes the worktree choice to the runtime contract',async()=>{
 for(const worktree of [false,true]) {
  const {c,calls}=fixture();
  assert.equal((await c.createSession({...input,projectId:'m:local:p',worktree})).state,'created');
  assert.equal(calls[0][1].useWorktree,worktree);
 }
});
test('an attachment-only creation carries its localized draft title',async()=>{
 const {c,calls}=fixture();
 const image={type:'image',imageId:'i1',mimeType:'image/png',fileName:'photo.png',sizeBytes:3};
 assert.equal((await c.createSession({...input,text:'',attachments:[image],title:'New chat'})).state,'created');
 assert.equal(calls[0][1].title,'New chat');
});
test('the shown prompt titles a chat instead of its mention tokens',async()=>{
 const {c,calls}=fixture();
 assert.equal((await c.createSession({...input,text:'@role:9886d487-f575-47f9-b4e4-a6ab01fd838c fix the bug',displayText:'🧪 Reviewer fix the bug'})).state,'created');
 assert.equal(calls[0][1].title,'🧪 Reviewer fix the bug');
});
test('a chat title is its first line, truncated at 24 characters',async()=>{
 const first=fixture();
 assert.equal((await first.c.createSession({...input,text:'First line\nsecond line'})).state,'created');
 assert.equal(first.calls[0][1].title,'First line');
 const long=fixture();
 assert.equal((await long.c.createSession({...input,text:'x'.repeat(30)})).state,'created');
 assert.equal(long.calls[0][1].title,'x'.repeat(24)+'…');
});
test('a malformed draft title is rejected before any write',async()=>{
 const {c,calls}=fixture();
 const image={type:'image',imageId:'i1',mimeType:'image/png',sizeBytes:3};
 await assert.rejects(c.createSession({...input,text:'',attachments:[image],title:'x'.repeat(201)}),/invalid_creation/);
 await assert.rejects(c.createSession({...input,text:'',attachments:[image],title:'   '}),/invalid_creation/);
 assert.equal(calls.length,0);
});
test('an attachment-only first turn without a draft title is rejected before any write',async()=>{
 const {c,calls}=fixture();
 const image={type:'image',imageId:'i1',mimeType:'image/png',sizeBytes:3};
 await assert.rejects(c.createSession({...input,text:'',attachments:[image]}),/invalid_creation/);
 assert.equal(calls.length,0);
});
test('cancellation before creation writes nothing',async()=>{const {c,calls}=fixture();const ctl=new AbortController();ctl.abort();await assert.rejects(c.createSession(input,ctl.signal));assert.equal(calls.length,0);});
test('only advertised models can be sent',async()=>{const {c,calls}=fixture();assert.equal((await c.createSession({...input,modelId:'invented'})).state,'rejected');assert.equal(calls.length,0);});
test('the local project reference carries an explicit worktree choice',async()=>{
 const {build}=await import('esbuild'); const {Flock}=await import('@loro-dev/flock-wasm/base64');
 const bundle=await build({stdin:{contents:"export { createSession } from './create-session.ts'",resolveDir:new URL('../vendor/cloud-runtime/src/runtime/',import.meta.url).pathname,loader:'ts'},bundle:true,format:'esm',platform:'browser',write:false,
  plugins:[{name:'stream-fixture',setup(b){b.onResolve({filter:/^@loro-dev\/streams-client$/},()=>({path:'mock',namespace:'fixture'}));b.onLoad({filter:/.*/,namespace:'fixture'},()=>({contents:`export * from ${JSON.stringify(import.meta.resolve('@loro-dev/streams-client').replace(/^file:\/\//,''))}; export class StreamsClient { async create(){return {ok:true,result:{}}} }`,resolveDir:'/'}));}}]});
 const {createSession}=await import(`data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`);
 const flock=new Flock('android-create-fixture');const replica={flock,client:{append:async()=>({ok:true,result:{}})}};
 const branch='lody:branch:local:bootstrap';
 for(const worktree of [false,true]) {
  const sessionId=crypto.randomUUID();
  const result=await createSession({workspaceId:'w',sessionId,machineId:'m',agentConfigId:'a',userId:'u',title:'hello',projectId:'m:local:p',useWorktree:worktree,branch},{agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],project:{id:'m:local:p'}},replica,async()=>({token:'synthetic',gatewayBaseUrl:'https://example.invalid'}));
  assert.equal(result.state,'created');
  const project=flock.get(['m',`session-${sessionId}`]).project;
  assert.equal(project.useWorktree===true,worktree);
  // Web sends the chosen local selector as project.branch; a shared checkout keeps its own.
  assert.equal(project.branch,worktree?branch:undefined);
 }
});
test('models from another provider of the same type cannot be used',async()=>{
 const runtime={creationOptions:()=>({agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],capabilities:[{machineId:'m',agentConfigId:'other',cliType:'builtin',agentType:'codex',models:[{id:'other-model'}]}]})};
 const c=createCommands(runtime,()=>{},()=>({workspaceId:'w',userId:'u'}));assert.equal((await c.createSession({...input,modelId:'other-model'})).state,'rejected');
});
test('the local branch page comes from the injected machine channel',async()=>{
 const calls=[],grants=[];
 const reply={result:{success:true,result:{git:true,branches:['lody:branch:local:main'],pinnedBranches:['lody:branch:local:main'],currentBranch:'lody:branch:local:main',defaultBranch:'lody:branch:local:main',truncated:false,totalCount:1}}};
 const rpc=async (...args)=>{calls.push(args);grants.push(await args[4]());return reply;};
 const c=createCommands({requestGrant:async()=>'grant'},async()=>{},()=>({workspaceId:'w',userId:'u'}),rpc);
 const signal=AbortSignal.timeout(1000);
 const page=await c.localProjectBranches('m','p',undefined,signal);
 assert.equal(page.git,true);assert.deepEqual(page.names,['lody:branch:local:main']);assert.equal(page.defaultBranch,'lody:branch:local:main');
 assert.deepEqual(grants,['grant']);
 assert.equal(typeof calls[0][4],'function');
 assert.ok(calls[0][5] instanceof AbortSignal);
 assert.deepEqual(calls[0].slice(0,4),['w','m','local-project/list-branches',{localProjectId:'p',requestedByUserId:'u',limit:50}]);
 await c.localProjectBranches('m','p','cursor-2',signal);
 assert.deepEqual(calls[1][3],{localProjectId:'p',requestedByUserId:'u',limit:50,cursor:'cursor-2'});
 const missing=createCommands({},async()=>{},()=>({workspaceId:'w',userId:'u'}));
 await assert.rejects(missing.localProjectBranches('m','p'),/branches_unavailable/);
});
test('runtime projection preserves capabilities for providers of one agent type',async()=>{
 const {readFile}=await import('node:fs/promises'),{transform}=await import('esbuild'),vm=await import('node:vm');
 const source=(await readFile(new URL('../vendor/cloud-runtime/src/runtime/create-session.ts',import.meta.url),'utf8'));
 const code=(await transform(source.slice(source.indexOf('function metadataAgents('),source.indexOf('const attempted =')).replaceAll('export function','function'),{loader:'ts'})).code;
 const context={crypto,projectRows:()=>({projects:[]}),isThoughtLevel:()=>false,validConfigValue:()=>false,isSensitiveConfigOptionKey:()=>false};vm.runInNewContext(code+';globalThis.options=creationOptions',context);
 const rows=['a','b'].map(id=>({key:['acpCapability',id],value:{cliType:'builtin',agentType:'codex',models:[{modelId:id,name:id}],fetchedAt:1}}));
 const result=context.options(undefined,{scan:()=>[]},new Map([['m',{scan:()=>rows,get:()=>undefined}]]));assert.equal(result.capabilities.length,2);assert.equal(result.capabilities[0].agentConfigId,'a');assert.equal(result.capabilities[1].models[0].id,'b');
});

test('legacy capability keys preserve all builtin agent types',async()=>{
 const {readFile}=await import('node:fs/promises'),{transform}=await import('esbuild'),vm=await import('node:vm');
 const source=(await readFile(new URL('../vendor/cloud-runtime/src/runtime/create-session.ts',import.meta.url),'utf8'));
 const code=(await transform(source.slice(source.indexOf('function metadataAgents('),source.indexOf('const attempted =')).replaceAll('export function','function'),{loader:'ts'})).code;
 const context={crypto,projectRows:()=>({projects:[]}),isThoughtLevel:()=>false,validConfigValue:()=>false,isSensitiveConfigOptionKey:()=>false};vm.runInNewContext(code+';globalThis.options=creationOptions',context);
 const rows=['grok','codex'].map(id=>({key:['acpCapability','builtin',id],value:{cliType:'builtin',agentType:id,models:[{modelId:id,name:id}],fetchedAt:1}}));
 const result=context.options(undefined,{scan:()=>[]},new Map([['m',{scan:()=>rows,get:()=>undefined}]]));assert.equal(result.capabilities.length,2);assert.equal(result.capabilities[0].agentConfigId,undefined);assert.equal(result.capabilities[0].agentType,'grok');assert.equal(result.capabilities[1].models[0].id,'codex');
});

test('thought-level choices validate and send without a per-model catalog',async()=>{
 let sent;
 const capability={machineId:'m',agentConfigId:'a',models:[],reasoningEfforts:{},configOptions:[{id:'thinking',type:'select',category:'thought_level',options:[{id:'high'}]}],reasoningEffortConfigId:'thinking'};
 const runtime={creationOptions:()=>({agents:[{id:'a',machineId:'m'}],capabilities:[capability]}),createSession:async()=>({state:'created'}),ensureSession:async()=>{}};
 const commands=createCommands(runtime,async value=>{sent=value;return {state:'accepted',id:value.id}},()=>({userId:'u',workspaceId:'w'}));
 assert.equal((await commands.createSession({...input,effort:'invented'})).state,'rejected');
 assert.equal((await commands.createSession({...input,effort:'high'})).state,'created');
 const turn={sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex'};
 assert.equal((await commands.sendText({...turn,effort:'high',reasoningEffortConfigId:'thinking'})).state,'accepted');
 assert.equal(sent.reasoningEffort,'high');assert.equal(sent.reasoningEffortConfigId,'thinking');
});
test('a conversation turn carries only the explicit run-config choice',async()=>{
 const {c,calls}=fixture();const turn={sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex'};
 assert.equal((await c.sendText({...turn,modelId:'gpt',effort:'high',reasoningEffortConfigId:'reasoning_effort',modeId:null})).state,'accepted');
 const sent=calls.find(x=>x[0]==='send')[1];
 assert.equal(sent.modelId,'gpt');assert.equal(sent.reasoningEffort,'high');assert.equal(sent.reasoningEffortConfigId,'reasoning_effort');assert.equal('modeId' in sent,false);
 await c.sendText({...turn,modelId:null,effort:null});const cleared=calls.filter(x=>x[0]==='send').at(-1)[1];assert.equal(cleared.modelId,null);assert.equal(cleared.reasoningEffort,null);
 const image={type:'image',imageId:'i1',mimeType:'image/png',sizeBytes:3};
 await c.sendText({...turn,text:'',attachments:[image]});assert.deepEqual(calls.filter(x=>x[0]==='send').at(-1)[1].attachmentBlocks,[image]);
 await assert.rejects(c.sendText({...turn,text:' '}),/invalid_send/);
 await assert.rejects(c.sendText({...turn,attachments:[{type:'video'}]}),/invalid_send/);
 await c.sendText(turn);assert.equal('modelId' in calls.filter(x=>x[0]==='send').at(-1)[1],false);
 await assert.rejects(c.sendText({...turn,modelId:7}),/invalid_send/);
});
test('a created session first turn forwards its project MCP key',async()=>{
 const sent=[];const runtime={creationOptions:()=>({agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],capabilities:[]}),createSession:async()=>({state:'created'}),ensureSession:async()=>{}};
 const c=createCommands(runtime,async a=>{sent.push(a);return {state:'accepted',id:a.id}},()=>({workspaceId:'w',userId:'u'}));
 const turn={sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex'};
 assert.equal((await c.sendText({...turn,projectMcpKey:'github:org/repo'})).state,'accepted');
 assert.equal(sent.at(-1).projectMcpKey,'github:org/repo');
 await assert.rejects(c.sendText({...turn,projectMcpKey:7}),/invalid_send/);
});
test('a new chat can start as an Agent Role bound to the chosen agent, with provenance and the first turn Role',async()=>{
 const calls=[];
 const reviewer={id:'reviewer',revision:4,targets:[{machineId:'m',agentConfigId:'a',state:'configured'}]};
 const runtime={creationOptions:()=>({agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],capabilities:[]}),agentRoles:async args=>{calls.push(['roles',args]);return {roles:[reviewer,{id:'elsewhere',revision:1,targets:[{machineId:'m',agentConfigId:'other',state:'configured'}]}]}},createSession:async a=>{calls.push(['create',a]);return {state:'created'}},ensureSession:async()=>calls.push(['ensure'])};
 const c=createCommands(runtime,async a=>{calls.push(['send',a]);return {state:'accepted',id:a.id}},()=>({workspaceId:'w',userId:'u'}));
 assert.deepEqual((await c.agentRoles()).roles.map(r=>r.id),['reviewer','elsewhere']);
 assert.equal((await c.createSession({...input,agentRoleId:'reviewer',configOptionValues:{plan_mode:true}})).state,'created');
 const create=calls.find(x=>x[0]==='create')[1];
 assert.equal(create.agentRoleId,'reviewer');assert.equal(create.agentRoleRevision,4);
 // The first turn is an ordinary sendText, carrying the Role and its pins.
 await c.sendText({sessionId:input.sessionId,turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex',agentRoleId:'reviewer',agentConfigId:'a',configOptionValues:{plan_mode:true}});
 const send=calls.find(x=>x[0]==='send')[1];
 assert.equal(send.agentRoleId,'reviewer');assert.equal(send.agentConfigId,'a');assert.deepEqual(send.configOptionValues,{plan_mode:true});
 const other={...input,sessionId:'33333333-3333-4333-8333-333333333333',agentRoleId:'elsewhere'};
 assert.equal((await c.createSession(other)).state,'rejected','a Role bound to another agent is refused before any write');
 assert.equal(calls.filter(x=>x[0]==='create').length,1);
 await assert.rejects(c.createSession({...other,agentRoleId:undefined,configOptionValues:{x:{}}}),/invalid_creation/);
});
// Web's session composer: any turn may run as a Role bound to the conversation's own agent
// config, an explicit None (null) ends it, and omitting it inherits the latest turn's.
test('a conversation turn carries its Role, an explicit None, or nothing to inherit',async()=>{
 const {c,calls}=fixture();const turn={sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex'};
 const last=()=>calls.filter(x=>x[0]==='send').at(-1)[1];
 await c.sendText({...turn,agentRoleId:'reviewer',agentConfigId:'a'});
 assert.equal(last().agentRoleId,'reviewer');assert.equal(last().agentConfigId,'a');
 await c.sendText({...turn,agentRoleId:null});
 assert.equal('agentRoleId' in last(),true);assert.equal(last().agentRoleId,null);
 await c.sendText(turn);assert.equal('agentRoleId' in last(),false);
 const before=calls.length;
 await assert.rejects(c.sendText({...turn,agentRoleId:'reviewer'}),/invalid_send/,'a Role needs the session agent config');
 await assert.rejects(c.sendText({...turn,agentRoleId:''}),/invalid_send/);
 assert.equal(calls.length,before,'refusals write nothing');
});
test('a conversation turn carries the agent switches it changed (Plan, Fast)',async()=>{
 const {c,calls}=fixture();const turn={sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex'};
 await c.sendText({...turn,configOptionValues:{plan_mode:true,collaboration_mode:'plan'}});
 assert.deepEqual(calls.filter(x=>x[0]==='send').at(-1)[1].configOptionValues,{plan_mode:true,collaboration_mode:'plan'});
 await assert.rejects(c.sendText({...turn,configOptionValues:{api_token:'x'}}),/invalid_send/);
 await assert.rejects(c.sendText({...turn,configOptionValues:{fast:7}}),/invalid_send/);
 await assert.rejects(c.sendText({...turn,configOptionValues:['x']}),/invalid_send/);
});

test('invalid attachments reject creation before writes',async()=>{const {c,calls}=fixture();await assert.rejects(c.createSession({...input,attachments:[{type:'video'}]}),/invalid_creation/);assert.equal(calls.length,0);});

test('creation the runtime refused unread is rejected; an unanswered write stays unknown and is never replayed',async()=>{
 for(const [code,state] of [['invalid_params','rejected'],['unsupported_method','rejected'],['runtime_timeout','unknown'],['invalid_result','unknown']]) {
  const calls=[];
  const runtime={creationOptions:()=>({agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],capabilities:[]}),createSession:async()=>{calls.push('create');throw Error(code)},ensureSession:async()=>calls.push('ensure')};
  const c=createCommands(runtime,async a=>{calls.push('send');return {state:'accepted',id:a.id}},()=>({workspaceId:'w',userId:'u'}));
  assert.equal((await c.createSession(input)).state,state,code);
  assert.deepEqual(calls,['create'],code);
 }
});
test('a failed read of the creation options is rejected before any write',async()=>{
 const calls=[];
 const runtime={creationOptions:async()=>{throw Error('runtime_timeout')},createSession:async()=>calls.push('create')};
 const c=createCommands(runtime,async()=>calls.push('send'),()=>({workspaceId:'w',userId:'u'}));
 assert.equal((await c.createSession(input)).state,'rejected');assert.deepEqual(calls,[]);
 const disconnected=createCommands(runtime,async()=>calls.push('send'),()=>undefined);
 assert.deepEqual(await disconnected.createSession(input),{state:'rejected',sessionId:input.sessionId,reason:'metadata_not_ready'});assert.deepEqual(calls,[]);
 const unsynced=createCommands({creationOptions:async()=>{throw Error('metadata_not_ready')},createSession:async()=>calls.push('create')},async()=>calls.push('send'),()=>({workspaceId:'w',userId:'u'}));
 assert.deepEqual(await unsynced.createSession(input),{state:'rejected',sessionId:input.sessionId,reason:'metadata_not_ready'});assert.deepEqual(calls,[]);
 const machinePending=createCommands({creationOptions:()=>({agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],capabilities:[]}),createSession:async()=>({state:'rejected',reason:'machine_not_ready'})},async()=>calls.push('send'),()=>({workspaceId:'w',userId:'u'}));
 assert.deepEqual(await machinePending.createSession(input),{state:'rejected',sessionId:input.sessionId,reason:'machine_not_ready'});
});
test('schedule targets ask for offline computers; new chats and the trailing signal never do',async()=>{
 const seen=[];const runtime={creationOptions:a=>{seen.push(a);return {agents:[],capabilities:[]}}};
 const c=createCommands(runtime,async()=>({}),()=>({workspaceId:'w',userId:'u'}));
 const signal=new AbortController().signal;
 await c.creationOptions(null,null,true,signal);await c.creationOptions(null,null,signal);await c.creationOptions(null,null,false,signal);
 assert.deepEqual(seen,[{workspaceId:'w',includeOffline:true},{workspaceId:'w'},{workspaceId:'w'}]);
});
test('mcpCatalog reads workspace servers and composer sends preserve explicit mcpServerIds including empty',async()=>{
 const calls=[];
 const runtime={
  creationOptions:()=>({agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],capabilities:[]}),
  mcpCatalog:async a=>{calls.push(['mcpCatalog',a]);return {servers:[{id:'s1',name:'Docs',transport:'http',enabledByDefault:true}],projectDefaults:{'github:org/repo':[]},synced:true};},
  createSession:async a=>{calls.push(['create',a]);return {state:'created'};},
  ensureSession:async()=>{},
 };
 const c=createCommands(runtime,async a=>{calls.push(['send',a]);return {state:'accepted',id:a.id};},()=>({workspaceId:'w',userId:'u'}));
 const catalog=await c.mcpCatalog();
 assert.deepEqual(calls[0],['mcpCatalog',{workspaceId:'w'}]);
 assert.equal(catalog.servers.length,1);
 assert.deepEqual(catalog.projectDefaults['github:org/repo'],[]);
 assert.equal((await c.createSession({...input,mcpServerIds:[]})).state,'created');
 await c.sendText({sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex',mcpServerIds:['s1']});
 assert.deepEqual(calls.filter(x=>x[0]==='send').at(-1)[1].mcpServerIds,['s1']);
 await c.sendText({sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex',mcpServerIds:[]});
 assert.deepEqual(calls.filter(x=>x[0]==='send').at(-1)[1].mcpServerIds,[]);
 await c.sendText({sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex'});
 assert.equal('mcpServerIds' in calls.filter(x=>x[0]==='send').at(-1)[1],false);
 await assert.rejects(c.sendText({sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex',mcpServerIds:[1]}),/invalid_send/);
 await assert.rejects(c.createSession({...input,sessionId:'44444444-4444-4444-8444-444444444444',mcpServerIds:['']}),/invalid_creation/);
});

test('sendText releases session reserves on completion and failure without over-releasing skipped writes',async()=>{
 const turn={sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex'};
 const make=({createState='created',ensureFail=false,sendFail=false}={})=>{
  const log=[];
  const runtime={
   creationOptions:()=>({agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],capabilities:[]}),
   createSession:async()=>{log.push('create');return {state:createState};},
   ensureSession:async({sessionId})=>{log.push(`ensure:${sessionId}`);if(ensureFail)throw Error('session_not_ready');},
   releaseReserve:async({sessionId})=>{log.push(`release:${sessionId}`);return true;},
  };
  const commands=createCommands(runtime,async a=>{log.push('send');if(sendFail)throw Error('lost');return {state:'accepted',id:a.id};},()=>({workspaceId:'w',userId:'u'}));
  return {commands,log};
 };
 {
  const {commands,log}=make();
  assert.equal((await commands.sendText(turn)).state,'accepted');
  assert.deepEqual(log,['ensure:s1','send','release:s1']);
 }
 {
  const {commands,log}=make({sendFail:true});
  assert.equal((await commands.sendText(turn)).state,'unknown');
  assert.deepEqual(log,['ensure:s1','send','release:s1']);
 }
 {
  const {commands,log}=make({ensureFail:true});
  assert.deepEqual(await commands.sendText(turn),{state:'not_sent',reason:'session_not_ready'});
  assert.deepEqual(log,['ensure:s1','release:s1']);
 }
 {
  const {commands,log}=make();
  await assert.rejects(commands.sendText({...turn,text:' '}),/invalid_send/);
  assert.deepEqual(log,[]);
 }
});
test('the registered turn handler gets one frozen request, clearable fields and unexpanded quotes',async()=>{
 const runtime={ensureSession:async()=>{}};
 const revision='qr1:'+'c'.repeat(64);
 const turn={...input,cliType:'builtin',agentType:'codex',guide:true,steerTarget:'A',
  modelId:null,effort:null,agentRoleId:null,quotes:[{id:'q',snapshot:'@role:quoted',comment:'read'}]};
 const receipt={state:'prepared',id:turn.turnId,ownedRevision:revision,ownedRequest:'frozen'};
 const sent=[];
 const commands=createCommands(runtime,async raw=>{
  const request=sessionTurnPayload(raw);
  sent.push(request);
  return request.ownedRequest?{state:'uploaded',id:request.id,awaitingGuide:true}:receipt;
 },()=>({workspaceId:'w',userId:'u'}));
 const prepared=await commands.sendText(turn);
 assert.deepEqual(prepared,receipt);
 assert.equal(sent[0].text,'hello');
 assert.equal(sent[0].steerTarget,'A');
 assert.deepEqual(sent[0].quotes,[{id:'q',text:'@role:quoted',comment:'read'}]);
 for(const key of ['modelId','reasoningEffort','agentRoleId'])assert.deepEqual(sent[0][key],{value:null});
 const done=await commands.sendText({...turn,ownedRequest:prepared.ownedRequest,ownedRevision:prepared.ownedRevision});
 assert.equal(done.state,'uploaded');
 assert.equal(done.awaitingGuide,true);
 assert.equal(sent[1].ownedRequest,'frozen');
 assert.equal(sent[1].ownedRevision,revision);
 assert.equal(sent[1].steerTarget,'A');
 for(const incomplete of [{ownedRequest:'frozen'},{ownedRevision:revision}])
  await assert.rejects(commands.sendText({...turn,...incomplete}),/invalid_send/);
 for(const invalid of [{...receipt,id:'someone-else'},{...receipt,ownedRevision:'bad'},{state:'accepted'},{state:'queued',id:'wrong'}]) {
  const bad=createCommands(runtime,async()=>invalid,()=>({workspaceId:'w',userId:'u'}));
  assert.deepEqual(await bad.sendText(turn),{state:'unknown'});
 }
});

test('sendText forwards rpcAccepted when reported by sendTurn',async()=>{
 const runtime={creationOptions:()=>({agents:[{id:'a',machineId:'m',cliType:'builtin',agentType:'codex'}],capabilities:[]}),createSession:async()=>({state:'created'}),ensureSession:async()=>{}};
 const offlineCommands=createCommands(runtime,async a=>({state:'accepted',id:a.id,rpcAccepted:false}),()=>({workspaceId:'w',userId:'u'}));
 const turn={sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'m',cliType:'builtin',agentType:'codex'};
 assert.deepEqual(await offlineCommands.sendText(turn),{state:'accepted',id:input.turnId,reason:undefined,rpcAccepted:false});
 const onlineCommands=createCommands(runtime,async a=>({state:'accepted',id:a.id}),()=>({workspaceId:'w',userId:'u'}));
 assert.equal('rpcAccepted' in (await onlineCommands.sendText(turn)),false);
});
test('sessionMentions excludes self, archived sessions, and tabs under archived parents while sorting active sessions by recency',async()=>{
 const {build}=await import('esbuild');
 const bundle=await build({stdin:{contents:"export { sessionMentions } from './mentions.ts'",resolveDir:new URL('../vendor/cloud-runtime/src/runtime/',import.meta.url).pathname,loader:'ts'},bundle:true,format:'esm',platform:'browser',write:false});
 const {sessionMentions}=await import(`data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`);
 const fixture=(id,archived,createdAt,extra={})=>({id,title:id,archived,createdAt,projectId:'p',machineId:'m',status:'idle',pinned:false,...extra});
 const result=sessionMentions([
  fixture('self',false,'2026-09-11'),
  fixture('archived-recent',true,'2026-09-14',{lastMessageAt:Date.parse('2026-09-15')}),
  fixture('archived-parent-tab',false,'2026-09-14',{parentSessionId:'archived-recent'}),
  fixture('active-older',false,'2026-09-10'),
  fixture('active-newer',false,'2026-09-09',{lastMessageAt:Date.parse('2026-09-12')}),
  fixture('active-tab',false,'2026-09-11',{parentSessionId:'active-older'}),
 ],[{id:'p',name:'Project'}],'self');
 assert.deepEqual(result.items.map(item=>item.path),['active-newer','active-tab','active-older']);
});
test('localProjects produces payloads accepted by LocalProjectsParams, ignores trailing AbortSignal, and requires connected scope',async()=>{
 const {build}=await import('esbuild');
 const bundle=await build({stdin:{contents:"export { LocalProjectsParams } from './projects.ts'",resolveDir:new URL('../vendor/cloud-runtime/src/contract/',import.meta.url).pathname,loader:'ts'},bundle:true,format:'esm',platform:'browser',write:false});
 const {LocalProjectsParams}=await import(`data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`);
 const calls=[];
 const runtime={localProjects:async(args)=>{assert.equal(LocalProjectsParams.safeParse(args).success,true,JSON.stringify(args));calls.push(args);return {outcome:'ok'};}};
 const c=createCommands(runtime,async()=>{},()=>({workspaceId:'w',userId:'u'}));
 const signal=new AbortController().signal;
 await c.localProjects('roots','browser-1','m1',signal);
 await c.localProjects('createDirectory','browser-1','m1','/Users/dev',null,'new-app',signal);
 await assert.rejects(c.localProjects('delete','browser-1','m1'),/invalid_request/);
 const disconnected=createCommands(runtime,async()=>{},()=>null);
 await assert.rejects(disconnected.localProjects('machines','browser-1'),/not_connected/);
 assert.deepEqual(calls,[
  {workspaceId:'w',userId:'u',browserId:'browser-1',action:'roots',machineId:'m1'},
  {workspaceId:'w',userId:'u',browserId:'browser-1',action:'createDirectory',machineId:'m1',path:'/Users/dev',name:'new-app'},
 ]);
});

test('a switch rejects another machine and binds the Role to the new provider',async()=>{
 const {c,calls}=fixture();
 const turn={...input,cliType:'builtin',agentType:'codex',switchAgentConfigId:'a'};
 assert.equal((await c.sendText({...turn,machineId:'another'})).state,'not_sent');
 assert.equal((await c.sendText(turn)).state,'accepted');
 assert.equal(calls.at(-1)[1].switchAgentConfigId,'a');
 assert.equal((await c.sendText({...turn,agentRoleId:'reviewer',agentConfigId:'old'})).state,'accepted');
 assert.equal(calls.at(-1)[1].agentConfigId,'a');
});
test('createSession and switchAgentConfigId pass includeOffline so sleeping cloud agents work',async()=>{
 const seen=[],created=[];
 const runtime={
  creationOptions:args=>{
   seen.push(args);
   if(!args.includeOffline)return {availability:'offline',agents:[],capabilities:[]};
   return {availability:'online',agents:[{id:'cloud-agent',machineId:'cloud-1',cliType:'builtin',agentType:'codex'}],capabilities:[]};
  },
  createSession:async a=>{created.push(a);return {state:'created'};},
  ensureSession:async()=>{},
 };
 const c=createCommands(runtime,async a=>{created.push(a);return {state:'accepted',id:a.id};},()=>({workspaceId:'w',userId:'u'}));
 const cloudInput={...input,machineId:'cloud-1',agentConfigId:'cloud-agent'};
 assert.equal((await c.createSession(cloudInput)).state,'created');
 assert.equal(seen[0].includeOffline,true);
 assert.equal((await c.sendText({sessionId:'s1',turnId:input.turnId,text:'hi',machineId:'cloud-1',cliType:'builtin',agentType:'codex',switchAgentConfigId:'cloud-agent'})).state,'accepted');
 assert.equal(seen[1].includeOffline,true);
 assert.equal(created.length,2);
});
test('projectRows excludes deleted and non-standalone local projects',async()=>{
 const {build}=await import('esbuild');
 const bundle=await build({stdin:{contents:"export { projectRows } from './catalog.ts'",resolveDir:new URL('../vendor/cloud-runtime/src/protocol/',import.meta.url).pathname,loader:'ts'},bundle:true,format:'esm',platform:'node',write:false});
 const {projectRows}=await import(`data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`);
 const machineCatalog=projectRows([
  {key:['localProject','keep'],value:{name:'Keep',rootPath:'/Users/a/keep'}},
  {key:['localProject','deleted'],value:{name:'Deleted',rootPath:'/Users/a/deleted'}},
  {key:['cmd','deleteLocalProject','deleted'],value:{requestedAt:10}},
  {key:['localProject','hidden'],value:{name:'Hidden',rootPath:'/Users/a/hidden',standaloneVisible:false}},
 ],'m4');
 assert.deepEqual(machineCatalog.projects.map(p=>p.id),['m4:local:keep']);
 const legacyMeta=projectRows([
  {key:['e','machine-m4'],value:true},
  {key:['m','machine-m4'],value:{name:'m4',localProjects:{keep:{name:'Keep',rootPath:'/Users/a/keep'},hidden:{name:'Hidden',rootPath:'/Users/a/hidden',standaloneVisible:false}}}},
 ],'meta');
 assert.deepEqual(legacyMeta.projects.map(p=>p.id),['m4:local:keep']);
});
test('vendored billing allows Free sessions at 30 and >30 turns while preserving 200-session and checkout_pending gates',async()=>{
 const {build}=await import('esbuild');
 const bundle=await build({entryPoints:[new URL('../vendor/cloud-runtime/src/runtime/billing.ts',import.meta.url).pathname],bundle:true,format:'esm',platform:'node',write:false});
 const billing=await import(`data:text/javascript;base64,${Buffer.from(bundle.outputFiles[0].text).toString('base64')}`);
 const free={effectivePlanTier:'free',checkoutPending:false};
 assert.equal(billing.quotaReason('turn',free,29),undefined);
 assert.equal(billing.quotaReason('turn',free,30),undefined);
 assert.equal(billing.quotaReason('turn',free,31),undefined);
 assert.equal(billing.quotaReason('turn',free,50),undefined);
 assert.equal(billing.quotaReason('turn',{effectivePlanTier:'free',checkoutPending:true},0),'workspace_payment_required');
 assert.equal(billing.quotaReason('session',free,199),undefined);
 assert.equal(billing.quotaReason('session',free,200),'free_session_limit_reached');
});
