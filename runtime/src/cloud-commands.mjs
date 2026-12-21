export function cloudCommands(runtime, access, stopSessions) {
 let connected=false, selected;
 return {
  connect(workspaceId,gatewayBaseUrl,userId,workspaceReadOnly,shardHostSuffix) {
   if(connected)throw Error('already_connected');
   if(userId!==undefined && (typeof userId!=='string' || !userId.trim() || userId.length>128))throw Error('invalid_identity');
   // The dispatcher appends an AbortSignal after the declared arguments; only a string is a shard suffix.
   const suffix=typeof shardHostSuffix==='string' && shardHostSuffix.trim() ? shardHostSuffix : undefined;
   access.configure({workspaceId,gatewayBaseUrl,...(suffix ? {shardHostSuffix:suffix} : {})});
   connected=true;
   // The verified native identity enables presence for creation; offline probes omit it.
   // A read-only member (viewer) is offered no Status view, pin or section writes by the runtime.
   const start=()=>runtime.start(workspaceId,userId,Boolean(userId),workspaceReadOnly===true);
   return start();
  },
  watchSession(id,historyStart,historyAnchorId,_signal) {
   if(!connected)throw Error('not_connected');
   if(typeof id!=='string' || !/^[a-zA-Z0-9_-]{1,128}$/.test(id))throw Error('invalid_session');
   selected=id;
   // The dispatcher appends its AbortSignal to every command, so omitted optional arguments may
   // arrive as AbortSignal or null; only accept a non-negative integer start and non-empty string anchor.
   const start=Number.isInteger(historyStart)&&historyStart>=0?historyStart:undefined;
   const anchor=typeof historyAnchorId==='string'&&historyAnchorId.trim()&&historyAnchorId.length<=256?historyAnchorId:undefined;
   return runtime.session(id,start,anchor);
  },
  closeSession(id) {
   if(selected===id){
    selected=undefined;
    if(typeof runtime.closeSession==='function') return runtime.closeSession();
    stopSessions?.();
   }
   return true;
  },
  grant(value) {
   if(value!==null && (!value || typeof value.token!=='string' || typeof value.gatewayBaseUrl!=='string' || !Number.isFinite(value.expiresIn) || value.expiresIn<=0))throw Error('invalid_grant');
   access.grant?.(value);
   runtime.grant(value);return true;
  },
 };
}
