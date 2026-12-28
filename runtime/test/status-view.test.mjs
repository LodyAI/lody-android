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
const {catalogStatusView,sessionPermissions,statusViewState}=await import('../vendor/cloud-runtime/src/runtime/status-view.ts');
const {applyParentConversation,parentConversationCandidates}=await import('../vendor/cloud-runtime/src/runtime/session-parent.ts');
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

test('setting a parent follows desktop validateSetParentConversation',async()=>{
 const src=sources([
  session('a'),session('b',{openedBySessionId:'a'}),session('c',{parentConversationId:'b'}),
  session('tab',{parentSessionId:'a'}),session('old',{archived:true}),
  session('theirs',{machineId:'m2'}),
 ]);
 const written=[];
 const meta={flock:new Flock('meta'),client:{async append({part}){written.push(JSON.parse(new TextDecoder().decode(part.body.subarray(4))));return {ok:true};}}};
 const code=async(id,parent,from=src)=>{try{await applyParentConversation(from,meta,id,parent);return 'ok';}catch(error){return error.message;}};
 assert.equal(await code('b',null),'ok');
 // flock-wasm 0.6.1 (loro-dev/flock#174) keeps explicit "d": null on importJson instead of turning it into a tombstone.
 assert.equal(meta.flock.get(['m','session-b','parentConversationId']),null);
 // A Tab target resolves to its conversation.
 assert.equal(await code('c','tab'),'ok');
 assert.equal(meta.flock.get(['m','session-c','parentConversationId']),'a');
 assert.equal(await code('a','a'),'self_parent');
 assert.equal(await code('a','c'),'cycle');
 assert.equal(await code('tab','b'),'child_tab_unsupported');
 assert.equal(await code('old','a'),'session_archived');
 assert.equal(await code('a','old'),'parent_archived');
 assert.equal(await code('a','nope'),'parent_not_found');
 assert.equal(await code('nope','a'),'session_not_found');
 assert.equal(await code('theirs','a'),'forbidden');
 assert.equal(await code('a','theirs'),'forbidden');
 assert.equal(await code('b',null,{...src,readOnly:true}),'forbidden');
 // The detach went out as an explicit null value (no deletion), as desktop's upsertDocMeta.
 const entry=written[0].entries[JSON.stringify(['m','session-b','parentConversationId'])];
 assert.ok(entry&&'d' in entry&&entry.d===null,JSON.stringify(entry));
 // Candidates leave out the row itself, its sub-conversations, Tabs and archived ones; the picker uses the same rule.
 assert.deepEqual(parentConversationCandidates('a',src.catalog.sessions).map(s=>s.id),['theirs']);
});

test('plaintext workspace cloud machine local-project sessions are manageable without explicit project share',()=>{
 const cloudSession=session('cloud-local',{machineId:'cloud-1',projectId:'cloud-1:local:app',userId:'u2'});
 const meta={machineOwners:{'cloud-1':'svc_ws_ws-1'}};
 const catalogs=new Map([['cloud-1',{projects:[{id:'cloud-1:local:app',sharedWithTeam:false}]}]]);
 assert.equal(sessionPermissions(cloudSession,meta,catalogs,'u1',{workspaceId:'ws-1',workspaceMode:'plaintext'}).canManage,true);
 // E2EE workspaces must fail closed for svc_ws_* cloud machines.
 assert.equal(sessionPermissions(cloudSession,meta,catalogs,'u1',{workspaceId:'ws-1',workspaceMode:'e2ee'}).canManage,false);
 // A cloud machine belonging to another workspace must not grant access.
 assert.equal(sessionPermissions(cloudSession,meta,catalogs,'u1',{workspaceId:'ws-other',workspaceMode:'plaintext'}).canManage,false);
 // A teammate's unshared personal machine local project remains non-manageable.
 assert.equal(sessionPermissions(cloudSession,{machineOwners:{'cloud-1':'u2'}},catalogs,'u1',{workspaceId:'ws-1',workspaceMode:'plaintext'}).canManage,false);
 // Verify StatusViewSources forwards workspaceId/workspaceMode into statusViewState.
 const state=statusViewState(sources([cloudSession],{
  catalog:{sessions:[cloudSession],machineOwners:{'cloud-1':'svc_ws_ws-1'}},
  machineCatalogs:catalogs,
  workspaceId:'ws-1',
  workspaceMode:'plaintext',
 }),'team');
 assert.equal(state.sessions.find(s=>s.id==='cloud-local')?.canManage,true);
});
