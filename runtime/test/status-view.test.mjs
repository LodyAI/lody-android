import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {buildStatusViewLayout,planStatusViewCommand} from '../vendor/cloud-runtime/src/protocol/lody-shared/status-view/index.ts';
import {StatusViewLayout,StatusViewCommand} from '../vendor/cloud-runtime/src/contract/status-view.ts';

// The shared Lody golden vectors, run against the layout and planner this Android runtime bundles.
const vectors=async name=>JSON.parse(await readFile(new URL(`../vendor/cloud-runtime/src/protocol/lody-shared/status-view/vectors/${name}.json`,import.meta.url),'utf8'));
const cycling=bytes=>{let next=0;return ()=>bytes[next++%bytes.length];};

test('the bundled layout reproduces every shared golden layout vector',async()=>{
 const {cases}=await vectors('layout');
 assert.ok(cases.length>0);
 for(const entry of cases){
  const layout=buildStatusViewLayout(entry.input);
  assert.deepEqual(layout,entry.expected,entry.name);
  // Native decodes exactly the contract shape the shared layout produces.
  assert.deepEqual(StatusViewLayout.parse(layout),layout,entry.name);
 }
});

test('the bundled planner reproduces every shared golden command vector',async()=>{
 const {cases}=await vectors('commands');
 assert.ok(cases.length>0);
 for(const entry of cases){
  const writes=planStatusViewCommand(entry.state,entry.command,{nowMs:entry.env.nowMs,randomByte:cycling(entry.env.randomBytes)});
  assert.deepEqual(writes,entry.expected,entry.name);
  // The commands native may send are exactly the contract's; runtime-only ones never cross.
  const accepted=StatusViewCommand.safeParse(entry.command).success;
  if(['touchOnSend','newSessionOrder'].includes(entry.command.type))assert.equal(accepted,false,entry.name);
  else if(!accepted)assert.deepEqual(writes,[],entry.name);
 }
});

test('the Kotlin golden catalog is the snapshot runtime fixture, byte for byte in content',async()=>{
 const fixtures=JSON.parse(await readFile(new URL('../contract/fixtures.json',import.meta.url),'utf8'));
 const vendored=JSON.parse(await readFile(new URL('../vendor/cloud-runtime/contract/fixtures/catalog-status-view.json',import.meta.url),'utf8'));
 assert.deepEqual(JSON.parse(fixtures.catalogStatusView.catalog),vendored);
});

test('the Kotlin Later countdown table is what the shared formatter returns',async()=>{
 const {formatSnoozeCountdown}=await import('../vendor/cloud-runtime/src/protocol/lody-shared/status-view/index.ts');
 const minute=60_000, hour=60*minute, day=24*hour, base=1_000_000_000;
 // Mirrored, case for case, by StatusViewTest.laterCountdownsMatchTheSharedFormatter.
 const table=[[0,null],[30_000,'<1m'],[minute,'1m'],[minute+1,'2m'],[59*minute,'59m'],[59.5*minute,'1h'],[hour,'1h'],[hour+1,'2h'],[3*hour,'3h'],[23.5*hour,'1d'],[2.4*day,'2d'],[2.6*day,'3d']];
 for(const [left,expected] of table)assert.equal(formatSnoozeCountdown(base+Math.trunc(left),base),expected,String(left));
});

// The runtime's projection: parents, unread, idle and the parent write, as desktop resolves them.
const {Flock}=await import('@loro-dev/flock-wasm/base64');
const {projectRows}=await import('../vendor/cloud-runtime/src/protocol/catalog.ts');
const {catalogStatusView,statusViewState,planSetParent,applyParentWrite}=await import('../vendor/cloud-runtime/src/runtime/status-view.ts');
const {CatalogStatusView}=await import('../vendor/cloud-runtime/src/contract/status-view.ts');
const NOW=Date.UTC(2026,10,21,12), DAY=86_400_000;
const session=(id,fields={})=>({id,machineId:'m1',title:id,status:'idle',archived:false,pinned:false,userId:'u1',projectId:'m1:unassigned',createdAt:new Date(NOW-60_000).toISOString(),lastMessageAt:NOW-60_000,lastReadAt:NOW-60_000,...fields});
const sources=(sessions,extra={})=>({catalog:{sessions,machineOwners:{m1:'u1'}},machineCatalogs:new Map([['m1',{projects:[]}]]),userId:'u1',readOnly:false,sections:[],sectionsLoaded:true,nowMs:NOW,...extra});
const opened=(state)=>Object.fromEntries([...state.sessions,...state.related].map(s=>[s.id,s.openedById]));

test('catalog keeps parentConversationId and unreadMessageAt tri-states',()=>{
 const flock=new Flock('relations');
 for(const id of ['a','b','c']){flock.set(['e',`session-${id}`],true);flock.set(['m',`session-${id}`],{machineId:'m1',title:id});}
 flock.set(['m','session-a','parentConversationId'],'b');
 flock.set(['m','session-a','unreadMessageAt'],null);
 flock.set(['m','session-b','parentConversationId'],null);
 flock.set(['m','session-b','unreadMessageAt'],5);
 const byId=Object.fromEntries(projectRows(flock.scan(),'meta').sessions.map(s=>[s.id,s]));
 assert.equal(byId.a.parentConversationId,'b');
 assert.equal(byId.a.unreadMessageAt,null);
 assert.equal(byId.b.parentConversationId,null);
 assert.equal(byId.b.unreadMessageAt,5);
 assert.equal(byId.c.parentConversationId,undefined);
 assert.equal(byId.c.unreadMessageAt,undefined);
});

test('rows nest by the shared parent rule: parentConversationId, detach, root fallback, Tabs and archived ancestors',()=>{
 const state=statusViewState(sources([
  session('root'),session('other'),
  session('tab',{parentSessionId:'root'}),
  session('moved',{openedBySessionId:'root',parentConversationId:'other'}),
  session('detached',{openedBySessionId:'root',parentConversationId:null}),
  session('viaTab',{openedBySessionId:'tab'}),
  // The opener Tab is unknown here: the recorded root stands in.
  session('lostTab',{openedBySessionId:'gone-tab',openedByRootSessionId:'root'}),
  session('archivedMid',{openedBySessionId:'root',archived:true}),
  session('grandchild',{openedBySessionId:'archivedMid'}),
 ]),'team');
 const parents=opened(state);
 assert.equal(parents.moved,'other');
 assert.equal(parents.detached,null);
 assert.equal(parents.viaTab,'root');
 assert.equal(parents.lostTab,'root');
 assert.equal(parents.grandchild,'root','an archived ancestor is passed over');
 const view=catalogStatusView(sources([
  session('root'),session('other'),
  session('moved',{openedBySessionId:'root',parentConversationId:'other'}),
  session('detached',{openedBySessionId:'root',parentConversationId:null}),
 ]));
 assert.deepEqual(view.team.focus.find(r=>r.id==='other').children.map(r=>r.id),['moved']);
 assert.deepEqual(view.team.focus.find(r=>r.id==='root').children,[]);
 assert.deepEqual(view.parents,{moved:'other'});
 assert.deepEqual(CatalogStatusView.parse(view).parents,{moved:'other'});
});

test('seven quiet days mark a row idle and never settle it; unreadMessageAt null keeps it read',()=>{
 const view=catalogStatusView(sources([
  session('quiet',{lastMessageAt:NOW-8*DAY,lastReadAt:NOW-8*DAY}),
  session('agentOnly',{lastMessageAt:NOW-1000,lastReadAt:NOW-60_000,unreadMessageAt:null}),
  session('human',{lastMessageAt:NOW-1000,lastReadAt:NOW-60_000,unreadMessageAt:NOW-1000}),
  session('settled',{settledAt:NOW-1000}),
 ]));
 const row=id=>view.team.focus.find(r=>r.id===id);
 assert.equal(row('quiet').idle,true);
 assert.equal(row('agentOnly').unread,false);
 assert.equal(row('human').unread,true);
 assert.deepEqual(view.team.settled.map(r=>r.id),['settled']);
 assert.equal(view.team.settled[0].idle,false);
});

test('setting a parent follows desktop validateSetParentConversation',()=>{
 const src=sources([
  session('a'),session('b',{openedBySessionId:'a'}),session('c',{parentConversationId:'b'}),
  session('tab',{parentSessionId:'a'}),session('old',{archived:true}),
  session('theirs',{machineId:'m2'}),
 ]);
 const code=(id,parent)=>{try{planSetParent(src,id,parent);return 'ok';}catch(error){return error.message;}};
 assert.deepEqual(planSetParent(src,'b',null),{sessionId:'b',parentConversationId:null});
 // A Tab target resolves to its conversation.
 assert.deepEqual(planSetParent(src,'c','tab'),{sessionId:'c',parentConversationId:'a'});
 assert.equal(code('a','a'),'self_parent');
 assert.equal(code('a','c'),'cycle');
 assert.equal(code('tab','b'),'child_tab_unsupported');
 assert.equal(code('old','a'),'session_archived');
 assert.equal(code('a','old'),'parent_archived');
 assert.equal(code('a','nope'),'parent_not_found');
 assert.equal(code('nope','a'),'session_not_found');
 assert.equal(code('theirs','a'),'not_permitted');
 assert.equal(code('a','theirs'),'not_permitted');
 const readOnly={...src,readOnly:true};
 assert.throws(()=>planSetParent(readOnly,'b',null),/not_permitted/);
});

test('the parent write appends an explicit null once',async()=>{
 const appended=[];
 const flock=new Flock('meta');
 flock.set(['m','session-b','parentConversationId'],'a');
 const meta={flock,client:{async append({part}){appended.push(JSON.parse(new TextDecoder().decode(part.body.subarray(4))));return {ok:true};}}};
 assert.equal(await applyParentWrite({sessionId:'b',parentConversationId:null},meta),1);
 assert.equal(appended.length,1);
 // The wire entry carries the value null (a detach), not a deletion (no `d`), as desktop's upsertDocMeta.
 const entry=appended[0].entries[JSON.stringify(['m','session-b','parentConversationId'])];
 assert.ok(entry&&'d' in entry&&entry.d===null,JSON.stringify(entry));
 await applyParentWrite({sessionId:'b',parentConversationId:'c'},meta);
 assert.equal(flock.get(['m','session-b','parentConversationId']),'c');
});
