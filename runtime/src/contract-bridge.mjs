// Translate Android's native command surface to the shared runtime envelope contract.
export function contractBridge(runtime, emit) {
 const pending=new Map(), grants=new Map(), tokens=new Map(), localGrants=new Set(), reserves=new Map(); let serial=0, workspace='', user='', cachedGrant=null, prefetchedGrant=null;
 const tokenOperations=new Set(['previewToken']);
 // E2EE host calls (custody, cloud, passkey, save file, attachments) are answered by native code; the
 // runtime never holds a credential or a long-lived key. One request, one bounded reply, no replay.
 const e2eeHostMethods=new Set(['e2eeCustody','e2eeCloud','e2eePasskey','e2eeSaveFile','e2eeAttachmentBlob']);
 const hostRequests=new Map(), hostReplyParts=new Map();
 const MAX_HOST_REQUESTS=16, MAX_HOST_REPLY_CHARS=12*1024*1024, MAX_HOST_REPLY_PART=65536;
 const receive=envelope=>runtime.receive(JSON.stringify(envelope));
 function contractError(code){
  const normalized=typeof code==='string'&&code?code:'runtime_error';
  return Object.assign(Error(normalized),{code:normalized});
 }
 function call(method,payload={}) {
  const id=`android-${++serial}`;
  return new Promise((resolve,reject)=>{
   const timer=setTimeout(()=>{pending.delete(id);reject(contractError('runtime_timeout'));},method==='agentProviderOperation' ? 355000 : method==='agentProviderAuth' ? 65000 : method==='agentProviderProbe' ? 1225000 : method==='agentProviders' ? 140000 : method==='editSession' || method==='forkSession' || method==='promptShortcuts' || method==='decideProposal' ? 130000 : method==='manageMessageQueue' ? 95000 : method==='scheduleCommand' || method==='generateSessionTitle' ? 75000 : method==='retryPendingInput' ? 65000 : method==='e2eeRefresh' ? 65000 : method==='sessionPreview' ? 335000 : method==='iosSimulatorControl' || method==='androidEmulatorControl' ? 105000 : 45000);
   pending.set(id,{resolve,reject,timer,method});
   receive({v:1,gen:1,kind:'request',id,method,payload});
  });
 }
 function message(message) {
  if(message.type!=='envelope')return false;
  const e=typeof message.envelope==='string'?JSON.parse(message.envelope):message.envelope;
  if(e.gen!==1)return true;
  if(e.kind==='result'||e.kind==='error') {
   const p=pending.get(e.id);if(!p||p.method!==e.method)return true;
   clearTimeout(p.timer);pending.delete(e.id);
   if(e.kind==='error')p.reject(contractError(e.error?.code));else p.resolve(e.payload);
  } else if(e.kind==='event')emit({type:e.method,...e.payload,...(e.method==='machinePresence'?{presence:JSON.stringify(e.payload)}:{})});
  else if(e.kind==='request') {
   if(e.method==='grant'){
    if(prefetchedGrant && prefetchedGrant.expiresAt-Date.now()>30000) {
     const value=prefetchedGrant.value; prefetchedGrant=null;
     receive({...e,kind:'result',payload:value});
    } else {
     prefetchedGrant=null;
     grants.set(e.id,e);emit({type:'grant'});
    }
   }
   else if(e.method==='shareRequest' && tokenOperations.has(e.payload?.operation) && workspace && e.payload.workspaceId===workspace && e.payload.args?.intent?.workspaceId===workspace && tokens.size<4) {
    // Native returns only the short-lived proof for the verified account and workspace.
    tokens.set(e.id,{e,timer:setTimeout(()=>machineToken(e.id,null),60000)});
    emit({type:'machineToken',requestId:e.id,operation:e.payload.operation,intent:JSON.stringify(e.payload.args.intent)});
   }
   else if(e2eeHostMethods.has(e.method)) {
    if(hostRequests.size>=MAX_HOST_REQUESTS){receive({...e,kind:'error',payload:undefined,error:{code:'e2ee_host_busy',retryable:true}});return true;}
    const timer=setTimeout(()=>e2eeHostFail(e.id),610000);timer.unref?.();
    hostRequests.set(e.id,{e,timer});
    emit({type:'e2eeHost',requestId:e.id,method:e.method,params:JSON.stringify(e.payload??{})});
   }
   else receive({...e,kind:'error',payload:undefined,error:{code:'unsupported_method',retryable:false}});
  }
  return true;
 }
 function takeHostRequest(requestId){
  const item=hostRequests.get(requestId);if(!item)return undefined;
  hostRequests.delete(requestId);clearTimeout(item.timer);hostReplyParts.delete(requestId);
  return item.e;
 }
 // Native could not answer: the runtime sees one retryable error, never a partial value.
 function e2eeHostFail(requestId){
  const e=takeHostRequest(requestId);if(!e)return false;
  receive({...e,kind:'error',payload:undefined,error:{code:'e2ee_host_unavailable',retryable:true}});
  return true;
 }
 // The native reply arrives in ordered parts (a snapshot chunk exceeds one bridge command); the
 // value is parsed only when every part is present and is then validated by the shared contract.
 function e2eeHostReply(requestId,index,total,data){
  if(typeof requestId!=='string'||!Number.isInteger(index)||!Number.isInteger(total)||typeof data!=='string'||total<1||index<0||index>=total||data.length>MAX_HOST_REPLY_PART)return false;
  const item=hostRequests.get(requestId);if(!item)return false;
  let assembly=hostReplyParts.get(requestId);
  if(!assembly){
   if(index!==0){e2eeHostFail(requestId);return false;}
   assembly={total,next:0,size:0,parts:[]};hostReplyParts.set(requestId,assembly);
  }
  assembly.size+=data.length;
  if(assembly.total!==total||assembly.next!==index||assembly.size>MAX_HOST_REPLY_CHARS){e2eeHostFail(requestId);return false;}
  assembly.parts.push(data);assembly.next+=1;
  if(assembly.next<assembly.total)return true;
  let value;
  try{value=JSON.parse(assembly.parts.join(''));}catch{e2eeHostFail(requestId);return false;}
  const e=takeHostRequest(requestId);
  receive({...e,kind:'result',payload:value});
  return true;
 }
 // The native reply to one machine token request: {value} (the token, or {status} for an HTTP refusal), null on any failure.
 function machineToken(requestId,reply){
  const item=tokens.get(requestId);if(!item)return false;tokens.delete(requestId);clearTimeout(item.timer);
  const e=item.e, value=reply && typeof reply==='object' ? reply.value : undefined;
  const valid=(typeof value==='string' && value.length>0 && value.length<=8192) || (e.payload.operation==='previewToken' && value && typeof value==='object' && Number.isInteger(value.status));
  if(valid)receive({...e,kind:'result',payload:{value:typeof value==='string'?value:{status:value.status}}});
  else receive({...e,kind:'error',payload:undefined,error:{code:'machine_token_unavailable',retryable:false}});
  return true;
 }
 globalThis.androidRuntimeMessage=message;
 const ready=call('hello',{protocol:1,gen:1});
 const invoke=async(method,payload)=>{await ready;return call(method,payload);};
 return {
  ping:async()=>{await invoke('ping');return true;},
  setActive:async active=>{await invoke('setActive',{active});return true;},
  start:async(workspaceId,userId='',active=false,workspaceReadOnly=false)=>{
   const switched=(workspace && workspaceId!==workspace) || (user && userId!==user);
   if(switched){reserves.clear();cachedGrant=null;prefetchedGrant=null;}
   workspace=workspaceId;user=userId;
   if(cachedGrant && !cachedGrant.workspace)cachedGrant={...cachedGrant,workspace:workspaceId};
   await invoke('start',{workspaceId,userId,active,...(workspaceReadOnly?{workspaceReadOnly:true}:{})});
   return true;
  },
  probeSchema:()=>workspace?invoke('probeSchema',{workspaceId:workspace}):ready.then(()=>({creationOptionsTrial:{},machines:{}})),
  session:(id,historyStart,historyAnchorId)=>invoke('openSession',{sessionId:id,...(historyStart===undefined?{}:{historyStart}),...(historyAnchorId===undefined?{}:{historyAnchorId})}),
  closeSession:async()=>{await invoke('closeSession',{});return true;},
  loadOlderSession:args=>invoke('loadOlderSession',args),
  forgetPendingInput:args=>invoke('forgetPendingInput',args),
  retryPendingInput:args=>invoke('retryPendingInput',args),
  ensureSession:args=>{
   const id=args?.sessionId;
   if(typeof id==='string'&&id)reserves.set(id,(reserves.get(id)??0)+1);
   return invoke('ensureSession',args);
  },
  releaseReserve:async args=>{
   const id=args?.sessionId;
   if(typeof id==='string'&&id){
    const next=(reserves.get(id)??1)-1;
    if(next>0){reserves.set(id,next);return true;}
    reserves.delete(id);
   }
   await invoke('releaseReserve',args);
   return true;
  },
  creationOptions:args=>invoke('creationOptions',args),
  // The shared contract requires the entitlement on writes that check quota. Native reads it per
  // write; null (an unavailable read) is the runtime's fail-open policy, as on iOS.
  createSession:args=>invoke('createSession',{...args,billingEntitlement:args.billingEntitlement??null}),
  editSession:args=>invoke('editSession',{...args,billingEntitlement:args.billingEntitlement??null}),
  forkSession:args=>invoke('forkSession',args),
  manageMessageQueue:args=>invoke('manageMessageQueue',args),
  controlTurn:args=>invoke('controlTurn',args),
  // The free-plan turn quota alone (no write), asked before native uploads a turn's attachments.
  checkTurnQuota:args=>invoke('checkTurnQuota',{sessionId:args.sessionId,billingEntitlement:args.billingEntitlement??null}),
  setTabClosed:args=>invoke('setTabClosed',args),
  // The user's unlink record for one linked PR; the catalog hides it at once.
  unlinkPullRequest:args=>invoke('unlinkPullRequest',args),
  archiveSession:args=>invoke('archiveSession',args),
  // The conversation More menu's session actions (iOS `SessionWrite`): rename, owner, delete,
  // the workspace path and the Markdown transcript; all writes except the last two reads.
  renameSession:args=>invoke('renameSession',args),
  generateSessionTitle:args=>invoke('generateSessionTitle',args),
  setSessionOwner:args=>invoke('setSessionOwner',args),
  deleteSession:args=>invoke('deleteSession',args),
  sessionWorkspacePath:args=>invoke('sessionWorkspacePath',args),
  conversationMarkdown:args=>invoke('conversationMarkdown',args),
  // Status view: one planned command (Later, Settle, Move to Focus, pin, move, sections) and the Later presets.
  statusViewCommand:args=>invoke('statusViewCommand',args),
  snoozePresets:args=>invoke('snoozePresets',args),
  markSessionRead:args=>invoke('markSessionRead',args),
  markSessionUnread:args=>invoke('markSessionUnread',args),
  todayListDates:args=>invoke('todayListDates',args),
  todayOpenPage:args=>invoke('todayOpenPage',args),
  todayClosePage:args=>invoke('todayClosePage',args),
  todayCloseAll:args=>invoke('todayCloseAll',args),
  todayGetSubtree:args=>invoke('todayGetSubtree',args),
  todayCommand:args=>invoke('todayCommand',args),
  todayExtract:args=>invoke('todayExtract',args),
  todayAppendSession:args=>invoke('todayAppendSession',args),
  // A Tab is a session: the contract requires the entitlement (null fails open), as on createSession.
  createTab:args=>invoke('createTab',{...args,billingEntitlement:args.billingEntitlement??null}),
  // Agent Roles readable by this user, listed for the new-chat Role row.
  agentProviders:args=>invoke('agentProviders',args),
  agentProviderDetail:args=>invoke('agentProviderDetail',args),
  agentProviderProbe:args=>invoke('agentProviderProbe',args),
  agentProviderAuth:args=>invoke('agentProviderAuth',args),
  agentProviderOperation:args=>invoke('agentProviderOperation',args),
  agentRoles:args=>invoke('agentRoles',args),
  mcpCatalog:args=>invoke('mcpCatalog',args),
  // The composer's @ panel: one mention category for a session.
  mentionCatalog:args=>invoke('mentionCatalog',args),
  // Add a local folder as a project: list computers, browse a computer's folders, register one.
  localProjects:args=>invoke('localProjects',args),
  // Prompt shortcuts: the readable index and one body (for writing a chosen shortcut into the composer).
  promptShortcuts:args=>invoke('promptShortcuts',args),
  // Multi-repository projects for the new-chat picker.
  projectGroups:args=>invoke('projectGroups',args),
  // A changed file's text before and after one turn, read from the session's computer.
  turnDiff:args=>invoke('turnDiff',args),
  // The working tree's changed files, and one file's current text against its base.
  workspaceChanges:args=>invoke('workspaceChanges',args),
  fileDiff:args=>invoke('fileDiff',args),
  // The browse-files sheet: one folder of the session's local project, and one file's contents.
  listDir:args=>invoke('listDir',args),
  readFile:args=>invoke('readFile',args),
  conversationShareMessages:args=>invoke('conversationShareMessages',args),
  // Schedules: the list with time zones, one schedule's detail, owner writes (the runtime's 70 s budget), and bound-chat live status.
  schedules:args=>invoke('schedules',args),
  scheduleDetail:args=>invoke('scheduleDetail',args),
  scheduleCommand:args=>invoke('scheduleCommand',args),
  sessionLiveStatus:args=>invoke('sessionLiveStatus',args),
  // Managed web preview (create / revoke) and device previews (list / start / status / stop); results carry {error} in band.
  sessionPreview:args=>invoke('sessionPreview',args),
  iosSimulatorControl:args=>invoke('iosSimulatorControl',args),
  androidEmulatorControl:args=>invoke('androidEmulatorControl',args),
  // An Agent's Role or schedule proposal: save / create or dismiss it and record the outcome.
  decideProposal:args=>invoke('decideProposal',args),
  inspectProposal:args=>invoke('inspectProposal',args),
  machineToken,
  e2eeHostReply,
  e2eeHostFail,
  // Per-workspace E2EE state and a retry of a waiting or failed workspace.
  e2eeStatus:args=>invoke('e2eeStatus',args),
  e2eeRefresh:args=>invoke('e2eeRefresh',args),
  grant(value){
   if(value && typeof value==='object' && typeof value.token==='string' && typeof value.gatewayBaseUrl==='string') {
    const expiresIn=typeof value.expiresIn==='number' && Number.isFinite(value.expiresIn) ? value.expiresIn : 300;
    const expiresAt=Date.now()+expiresIn*1000;
    cachedGrant={workspace,value,expiresAt};
    prefetchedGrant=grants.size===0 ? {value,expiresAt} : null;
   } else {
    cachedGrant=null;
    prefetchedGrant=null;
   }
   for(const e of grants.values())receive(value?{...e,kind:'result',payload:value}:{...e,kind:'error',payload:undefined,error:{code:'grant_unavailable',retryable:true}});grants.clear();
   for(const waiter of localGrants)waiter(value);localGrants.clear();
   return true;
  },
  invalidateGrant(failedToken){
   if(!failedToken || cachedGrant?.value?.token===failedToken)cachedGrant=null;
   if(!failedToken || prefetchedGrant?.value?.token===failedToken)prefetchedGrant=null;
  },
  // A workspace Streams grant for an Android adapter read (the turn's MCP defaults), reusing the
  // latest valid grant delivered for this workspace before asking the native host for a fresh one.
  requestGrant(){
   if(cachedGrant && cachedGrant.workspace===workspace && cachedGrant.expiresAt-Date.now()>30000) {
    return Promise.resolve(cachedGrant.value);
   }
   return new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>{localGrants.delete(waiter);reject(Error('grant_unavailable'));},30000);
    const waiter=value=>{clearTimeout(timer);if(value)resolve(value);else reject(Error('grant_unavailable'));};
    localGrants.add(waiter);emit({type:'grant'});
   });
  },
 };
}
