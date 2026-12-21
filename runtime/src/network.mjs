// First: read-access and the vendored runtime use AbortSignal.any (Chrome 116+), URL.canParse
// (Chrome 120+) and AbortSignal.timeout (Chrome 103+); the bundles target Chrome 100.
import '../vendor/cloud-runtime/src/runtime/platform-fallbacks.ts';
import './abort-signal-timeout.mjs';
import {expandMentions} from '../vendor/cloud-runtime/src/runtime/mention-expansion.ts';
import {expandShortcuts} from '../vendor/cloud-runtime/src/runtime/prompt-shortcuts.ts';
import {sessionMcpSelection} from '../vendor/cloud-runtime/src/runtime/mcp.ts';
import {sessionMcpSelectionWithCatalogFallback} from './mcp-selection.mjs';
import {referenceSpans} from '../vendor/cloud-runtime/src/protocol/message-references.ts';
import {contractBridge} from './contract-bridge.mjs';
import {machineRpc} from '../vendor/cloud-runtime/src/runtime/machine-rpc.ts';
import '../vendor/cloud-runtime/src/runtime/index.ts';
import {createDispatcher,HOST_PROTOCOL,CORE_CAPABILITIES} from './dispatch.mjs';
import {createReadAccess} from './read-access.mjs';
import {createCommands,billingEntitlement} from './create-commands.mjs';
import {itemDetail,respondPermission,sendTurn,sessionDoc,sessionHistory,stopSessions} from '../vendor/cloud-runtime/src/runtime/session.ts';
import {appendMessageQuotes,quoteSessionEnvelopes} from './message-quotes.mjs';
import {cloudCommands} from './cloud-commands.mjs';
import {providerCommands} from './provider-commands.mjs';
import {roleCommands} from './role-commands.mjs';
import {shortcutCommands} from './shortcut-commands.mjs';
import {scheduleCommands} from './schedule-commands.mjs';
import {proposalCommands} from './proposal-commands.mjs';
import {todayCommands} from './today-commands.mjs';
import {machineCommands} from './machine-commands.mjs';
import {projectSettingsCommands} from './project-settings-commands.mjs';
import {gitHostCommands} from './git-host-commands.mjs';
import {openSettings} from '../vendor/cloud-runtime/src/runtime/settings.ts';
import {stageFlockAppend} from '../vendor/cloud-runtime/src/runtime/flock-stage.ts';
import {sessionCommands} from './session-commands.mjs';
import {withDiffScopeAndPage, withPageOptions} from './diff-commands.mjs';
import {boundReadFileReply} from './transport.mjs';
const emit=message=>globalThis.webkit.messageHandlers.dataRuntime.postMessage(message);
// The Status view clock reads the worker's /api/time (build-time backend config, as on iOS).
const streamsWebSocket=typeof LODY_MOBILE_STREAMS_WS!=='undefined' && LODY_MOBILE_STREAMS_WS===true;
const NativeWebSocket=streamsWebSocket ? globalThis.WebSocket : undefined;
import { StreamsRoutes, managedGatewayFor } from '../vendor/cloud-runtime/src/runtime/streams-routes.ts';
import { watchPath } from './streams-pilot.mjs';
const routes=typeof LODY_ANDROID_STREAMS_ROUTES!=='undefined' && LODY_ANDROID_STREAMS_ROUTES ? new StreamsRoutes() : undefined;
if(routes) watchPath(routes);
const access=createReadAccess(globalThis.fetch.bind(globalThis),emit,{timeUrl:`${LODY_MOBILE_WORKER_URL}/api/time`,NativeWebSocket,routes,managedGatewayFor});
globalThis.fetch=access.fetch;
// Bundled Streams uses fetch (and the gated socket when the build switch is on). Other outbound APIs have no permission in this host.
globalThis.XMLHttpRequest=undefined;globalThis.WebSocket=access.WebSocket;globalThis.EventSource=undefined;
// The watched session's user turns carry their quote blocks (spans the shared projection drops).
const quoted=quoteSessionEnvelopes(sessionHistory,sessionDoc);
let latestPresence = {state: 'unknown', onlineMachineIds: []};
const runtime=contractBridge(globalThis.dataRuntime,message=>{
 if(message?.type==='machinePresence'){
  const parsed=typeof message.presence==='string'?JSON.parse(message.presence):message;
  latestPresence={state:parsed?.state==='live'?'live':'unknown',onlineMachineIds:Array.isArray(parsed?.onlineMachineIds)?parsed.onlineMachineIds:[]};
 }
 emit(quoted(message));
});
const core={ping:()=>runtime.ping(),probeSchema:()=>runtime.probeSchema(),setActive:active=>{access.setActive(active);return runtime.setActive(active);}};
const cloud=cloudCommands(runtime,access,stopSessions);
// Native answers a scoped preview proof request.
cloud.requestCatalog=()=>runtime.requestCatalog();
cloud.machineTokenReply=(requestId,reply)=>runtime.machineToken(requestId,reply);
let identity;
// The dispatcher appends its AbortSignal after the declared arguments; the grant's shard suffix
// (5th) must reach connect too, or the runtime cannot join its rooms through the shard origins.
const connect=cloud.connect;cloud.connect=(workspaceId,gateway,userId,readOnly,shardHostSuffix)=>{latestPresence={state:'unknown',onlineMachineIds:[]};const result=connect(workspaceId,gateway,userId,readOnly,shardHostSuffix);identity={workspaceId,userId};return result;};
// A tool step's detail (command, output, diff) reads the watched session's local replica only.
const detail={
 setTabClosed:(sessionId,closed)=>{if(!identity)throw Error("not_connected");return runtime.setTabClosed({workspaceId:identity.workspaceId,sessionId,closed});},
 setCollaborationStopped:(sessionId,stopped)=>{if(!identity)throw Error("not_connected");if(typeof stopped!=='boolean')throw Error('invalid_action');return runtime.setCollaborationStopped({workspaceId:identity.workspaceId,sessionId,stopped});},
 unlinkPullRequest:(sessionId,url)=>{if(!identity)throw Error("not_connected");return runtime.unlinkPullRequest({workspaceId:identity.workspaceId,sessionId,url});},
 // Archive or unarchive a conversation (iOS `SessionWrite.archive`); a write, never retried.
 archiveSession:(sessionId,archived)=>{if(!identity)throw Error("not_connected");if(typeof archived!=='boolean')throw Error('invalid_action');return runtime.archiveSession({workspaceId:identity.workspaceId,sessionId,archived});},
 // The conversation More menu's session actions (iOS `SessionWrite`): rename, owner, delete,
 // the workspace path and the Markdown transcript; all writes except the last two reads.
 ...sessionCommands(runtime,()=>identity),
 // Regenerate a candidate title draft from recent conversation history without writing SessionMeta.
 generateSessionTitle:async(sessionId,signal)=>{
  const scope=identity;
  if(!scope)throw Error("not_connected");
  if(typeof sessionId!=='string'||!sessionId)throw Error('invalid_action');
  const requestId=crypto.randomUUID();
  const onAbort=()=>{runtime.generateSessionTitle({workspaceId:scope.workspaceId,sessionId,requestId,action:'cancel'}).catch(()=>{});};
  if(signal?.aborted)return {state:'failed',code:'cancelled'};
  signal?.addEventListener('abort',onAbort,{once:true});
  try{return await runtime.generateSessionTitle({workspaceId:scope.workspaceId,sessionId,requestId,action:'generate'});}
  finally{signal?.removeEventListener('abort',onAbort);}
 },
 // One Status view / pin-section command, planned against the runtime's replica by the shared planner; a write, never retried.
 // `scope` names the list the gesture happened in (`move.beforeId` resolves against it); `{writes}` 0 is refused or no-op.
 statusViewCommand:(command,scope)=>{if(!identity)throw Error('not_connected');if(!command||typeof command!=='object'||typeof command.type!=='string'||(scope!=null&&scope!=='mine'&&scope!=='team'))throw Error('invalid_action');return runtime.statusViewCommand({workspaceId:identity.workspaceId,command,...(scope?{scope}:{})});},
 // The Later presets resolved on the runtime's synced clock.
 snoozePresets:()=>{if(!identity)throw Error('not_connected');return runtime.snoozePresets({});},
 setParentConversation:(sessionId,parentConversationId)=>{if(!identity)throw Error('not_connected');if(typeof sessionId!=='string'||!sessionId||(parentConversationId!==null&&(typeof parentConversationId!=='string'||!parentConversationId)))throw Error('invalid_action');return runtime.setParentConversation({workspaceId:identity.workspaceId,sessionId,parentConversationId});},
 // Read receipt and/or seen-failure acknowledgement for an opened conversation; monotonic in the runtime.
 markSessionRead:(sessionId,lastReadAt,seenFailedUserMsgId)=>{if(!identity)throw Error('not_connected');const hasRead=typeof lastReadAt==='number'&&Number.isFinite(lastReadAt);const seenFailed=typeof seenFailedUserMsgId==='string'&&seenFailedUserMsgId.length>0?seenFailedUserMsgId:undefined;if(typeof sessionId!=='string'||!sessionId||(!hasRead&&!seenFailed))throw Error('invalid_action');return runtime.markSessionRead({workspaceId:identity.workspaceId,sessionId,...(hasRead?{lastReadAt}:{}),...(seenFailed?{seenFailedUserMsgId:seenFailed}:{})});},
 markSessionUnread:(sessionId)=>{if(!identity)throw Error('not_connected');if(typeof sessionId!=='string'||!sessionId)throw Error('invalid_action');return runtime.markSessionUnread({workspaceId:identity.workspaceId,sessionId});},
 messageAction: (kind, input) => {
  if (!identity || !input || !['edit','fork'].includes(kind) || !['read','send'].includes(input.action)) throw Error('invalid_action');
  const args={...input,workspaceId:identity.workspaceId,userId:identity.userId,billingEntitlement:billingEntitlement(input.billingEntitlement)};
  return kind==='edit' ? runtime.editSession(args) : runtime.forkSession(args);
 },
 createTab:async(parentSessionId,sessionId,title,preferRoost,entitlement)=>{const scope=identity;if(!scope)throw Error('not_connected');const result=await runtime.createTab({workspaceId:scope.workspaceId,parentSessionId,sessionId,title,preferRoost:preferRoost===true,billingEntitlement:billingEntitlement(entitlement)});return {state:result.state,...(result.state==='rejected'&&typeof result.reason==='string'?{reason:result.reason}:{})};},
 loadOlderSession:sessionId=>runtime.loadOlderSession({sessionId}),
 ensureSession:sessionId=>{if(!identity)throw Error('not_connected');if(typeof sessionId!=='string'||!sessionId)throw Error('invalid_session');return runtime.ensureSession({sessionId});},
 releaseReserve:sessionId=>{if(!identity)throw Error('not_connected');if(typeof sessionId!=='string'||!sessionId)throw Error('invalid_session');return runtime.releaseReserve({sessionId});},
 retryPendingInput:async(sessionId,inputId)=>{
  try{await runtime.ensureSession({sessionId});return await runtime.retryPendingInput({sessionId,inputId});}
  finally{try{void Promise.resolve(runtime.releaseReserve?.({sessionId})).catch(()=>{});}catch{}}
 },
 forgetPendingInput:(sessionId,inputId)=>runtime.forgetPendingInput({sessionId,inputId}),
 itemDetail:(sessionId,entryId,itemId)=>itemDetail({sessionId,entryId,itemId}),turnDiff:(sessionId,entryId,path,options,_signal)=>runtime.turnDiff(withPageOptions({sessionId,entryId,path},options,{allowLimit:false})),
 // Working tree changes: every changed file, and one file's current text against its base. Reads only.
 // `scope` is the machine's `uncommitted` comparison; omitting it keeps the default branch range.
 workspaceChanges:(sessionId,scopeOrOptions,maybeOptions,_signal)=>runtime.workspaceChanges(withDiffScopeAndPage({sessionId},scopeOrOptions,maybeOptions)),
 fileDiff:(sessionId,path,scopeOrOptions,maybeOptions,_signal)=>runtime.fileDiff(withDiffScopeAndPage({sessionId,path},scopeOrOptions,maybeOptions,{allowLimit:false})),
 // Browse files: a folder of the session's local project (relative to its root) and a file's contents (relative to the session's directory). Reads only.
 listDir:(sessionId,relativePath,options,_signal)=>{const scope=identity;if(!scope)throw Error('not_connected');return runtime.listDir(withPageOptions({workspaceId:scope.workspaceId,sessionId,relativePath,userId:scope.userId},options));},
 readFile:async(sessionId,path)=>boundReadFileReply(await runtime.readFile({sessionId,path}),path),
 readFileChunk:async(sessionId,path,offset,revision)=>runtime.readFileChunk({sessionId,path,offset,...(typeof revision==='string'&&revision.length>0?{revision}:{})}),
 conversationShareMessages:sessionId=>{const scope=identity;if(!scope)throw Error('not_connected');return runtime.conversationShareMessages({workspaceId:scope.workspaceId,sessionId});},
 // Previews of a session, always for the verified identity: the managed web preview (`create` /
 // `revoke`) and the iOS Simulator / Android Emulator lifecycle (list / start / status / stop).
 sessionPreview:(sessionId,action,restart,stopProcess)=>{const scope=identity;if(!scope)throw Error('not_connected');if(!['create','status','revoke'].includes(action))throw Error('invalid_action');return runtime.sessionPreview({sessionId,userId:scope.userId,action,...(restart===true?{restart:true}:{}),...(stopProcess===true?{stopProcess:true}:{})});},
 sessionAutomation:(sessionId,command)=>{const scope=identity;if(!scope)throw Error('not_connected');if(typeof sessionId!=='string'||!sessionId||!command||typeof command!=='object')throw Error('invalid_action');return runtime.sessionAutomation({workspaceId:scope.workspaceId,sessionId,userId:scope.userId,command});},
 iosSimulatorControl:(sessionId,command)=>{const scope=identity;if(!scope)throw Error('not_connected');return runtime.iosSimulatorControl({workspaceId:scope.workspaceId,sessionId,userId:scope.userId,command});},
 androidEmulatorControl:(sessionId,command)=>{const scope=identity;if(!scope)throw Error('not_connected');return runtime.androidEmulatorControl({workspaceId:scope.workspaceId,sessionId,userId:scope.userId,command});},
 // Stops the watched session's running turn or steers a queued item; a write, never retried.
 controlTurn:async(sessionId,machineId,turnId,action,messageId,interrupt)=>{
  const nextAction=action==='steer'?'steer':'stop';
  const result=await runtime.controlTurn({action:nextAction,sessionId,machineId,turnId,...(messageId?{messageId}:{}),...(interrupt===true?{interrupt:true}:{})});
  return {state:result?.state??'unknown',...(result?.reason?{reason:result.reason}:{})};
 },
 // Queue mutations (remove, reorder, lock, unlock, save, send) on the watched session.
 manageMessageQueue:async(input)=>{
  const scope=identity;
  if(!scope||!input||typeof input!=='object'||typeof input.action!=='string')throw Error('invalid_action');
  const args={...input};
  if(args.action==='save'||args.action==='send')args.userId=scope.userId;
  if(args.action==='save'){
   if(args.modeId==null)delete args.modeId;
   for(const key of ['modelId','reasoningEffort','agentRoleId']){
    if(Object.prototype.hasOwnProperty.call(args,key)&&(!args[key]||typeof args[key]!=='object'))args[key]={value:args[key]??null};
   }
  }
  return runtime.manageMessageQueue(args);
 },
 // Answers a permission request in the watched session; a write, never retried. An ask-user-question
 // also carries its answers, keyed per question (`questionAnswerKey`); native sends null otherwise.
 // `{state}` is accepted / stale / conflict; failures travel in-band as `{error: code}`.
 respondPermission:async(sessionId,entryId,itemId,requestId,optionId,answers)=>{
  try{const result=await respondPermission({sessionId,entryId,itemId,requestId,optionId,...(answers&&typeof answers==='object'&&!Array.isArray(answers)?{answers}:{})});return {state:result.state};}
  catch(error){const code=String(error?.message??'');return {error:['session_not_ready','workspace_changed','invalid_option','invalid_answers','upload_failed'].includes(code)?code:'permission_write_failed'};}
 }};
// A quoted turn expands mentions in its main text only, then appends the quote blocks and comments
// (Web order), so a quote's snapshot is never rewritten. `/shortcut:<slug>` tokens (a shortcut
// chosen before its body was read) expand first, as the shared `sendTurn` handler does.
const sendWithReferences = ({quotes,quoteMain,projectMcpKey,...args}, signal) => sendTurn(args, async text => {
 const items = [];
 const source = quotes?.length ? quoteMain : text;
 if (!source && quotes?.length) return appendMessageQuotes('', [], quotes);
 const shortcuts={workspaceId:identity.workspaceId,userId:args.userId};
 const expanded = await expandShortcuts(
  source,
  async () => (await runtime.promptShortcuts({...shortcuts,action:'list'})).entries,
  async entry => (await runtime.promptShortcuts({...shortcuts,action:'read',entry})).shortcut,
  part => expandMentions(part, async category => {
   const catalog = await runtime.mentionCatalog({workspaceId:identity.workspaceId,sessionId:args.sessionId,machineId:args.machineId,userId:args.userId,cliType:args.cliType,agentType:args.agentType,category});
   items.push(...catalog.items);
   return catalog;
  }),
 );
 const spans = referenceSpans(expanded,items);
 return quotes?.length ? appendMessageQuotes(expanded,spans,quotes) : {text:expanded,spans};
},
// A conversation's first turn takes the workspace's default MCP servers; later turns keep their
// persisted selection, [] included (the shared `sendTurn` handler, iOS #156). As on iOS, a
// transient settings read falls back to the runtime's synced workspace replica instead of failing
// the first turn; the shared `mcpCatalog` command performs exactly that replica-backed read.
persisted => {
 const workspaceId=identity.workspaceId;
 const mcpTimeout=AbortSignal.timeout(15000);
 const mcpGrant=Object.assign(async () => {
  const value=await runtime.requestGrant();
  if(identity?.workspaceId!==workspaceId)throw Error('workspace_changed');
  return value;
 }, {invalidate: failedToken => runtime.invalidateGrant?.(failedToken)});
 return sessionMcpSelectionWithCatalogFallback(
  () => sessionMcpSelection(workspaceId, mcpGrant, persisted, signal ? AbortSignal.any([signal, mcpTimeout]) : mcpTimeout, undefined, projectMcpKey),
  () => runtime.mcpCatalog({workspaceId}),
  persisted,
  projectMcpKey,
 );
}, signal);
globalThis.androidDispatch=createDispatcher(core,emit,{...cloud,...createCommands(runtime,sendWithReferences,()=>identity,machineRpc),...scheduleCommands(runtime,()=>identity),...proposalCommands(runtime,()=>identity),...providerCommands(runtime,()=>identity),...roleCommands(runtime,()=>identity),...shortcutCommands(runtime,()=>identity),...todayCommands(runtime,()=>identity),...machineCommands(runtime,()=>identity,machineRpc,()=>latestPresence,{openSettings,stageFlockAppend}),...projectSettingsCommands(runtime,()=>identity),...gitHostCommands(runtime,()=>identity),...detail});
emit({type:'hostReady',protocol:HOST_PROTOCOL,capabilities:[...CORE_CAPABILITIES,'catalogDeltas','requestCatalog','connect','grant','watchSession','closeSession','ensureSession','releaseReserve','loadOlderSession','forgetPendingInput','retryPendingInput','creationOptions','createSession','sendText','turnQuota','itemDetail','createTab','turnDiff','workspaceChanges','fileDiff','listDir','readFile','readFileChunk','conversationShareMessages','controlTurn','manageMessageQueue','respondPermission','agentRoles','mcpCatalog','mentionCatalog','localProjects','projectSettings','shortcutBody','projectGroups','localProjectBranches','messageAction','setTabClosed','setCollaborationStopped','setParentConversation','unlinkPullRequest','archiveSession','renameSession','generateSessionTitle','setSessionOwner','deleteSession','sessionWorkspacePath','conversationMarkdown','statusViewCommand','snoozePresets','markSessionRead','markSessionUnread','schedules','scheduleDetail','scheduleCommand','sessionLiveStatus','decideProposal','inspectProposal','agentProviders','agentProviderDetail','agentProviderProbe','agentProviderAuth','agentProviderOperation','agentRoleSettings','shortcutSettings','machineSettings','gitHosts','sessionPreview','sessionAutomation','iosSimulatorControl','androidEmulatorControl','machineTokenReply','todayListDates','todayOpenPage','todayClosePage','todayCloseAll','todayGetSubtree','todayCommand','todayExtract','todayAppendSession']});
