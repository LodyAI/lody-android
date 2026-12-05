// Android adapter over the conversation More menu's session actions (iOS `SessionWrite` plus the
// Copy menu's reads): rename, owner, delete, the workspace path and the Markdown transcript.
export function sessionCommands(runtime, identity) {
 const scope = () => {
  const current = identity();
  if (!current) throw Error('not_connected');
  return current;
 };
 return {
  // A write, never retried.
  renameSession: (sessionId, title) => {
   const current = scope();
   if (typeof title !== 'string' || !title.trim() || title.trim().length > 200) throw Error('invalid_action');
   return runtime.renameSession({workspaceId: current.workspaceId, sessionId, title: title.trim()});
  },
  // A write, never retried.
  setSessionOwner: (sessionId, userId) => {
   const current = scope();
   if (typeof userId !== 'string' || !userId) throw Error('invalid_action');
   return runtime.setSessionOwner({workspaceId: current.workspaceId, sessionId, userId});
  },
  // A write, never retried; [sessionIds] covers the conversation and its direct Tabs.
  deleteSession: (sessionId, sessionIds) => {
   const current = scope();
   if (!Array.isArray(sessionIds) || !sessionIds.length || !sessionIds.every(id => typeof id === 'string' && id)) throw Error('invalid_action');
   return runtime.deleteSession({workspaceId: current.workspaceId, sessionId, sessionIds});
  },
  // A read: the conversation's working directory on its computer (Copy path).
  sessionWorkspacePath: sessionId => {
   const current = scope();
   if (typeof sessionId !== 'string' || !sessionId) throw Error('invalid_action');
   return runtime.sessionWorkspacePath({workspaceId: current.workspaceId, sessionId});
  },
  // A read: the transcript as Markdown (Copy as Markdown / Copy context through a message). [participants] maps userId to display name.
  conversationMarkdown: (sessionId, participants, incompleteNotice, throughMessageId) => {
   const current = scope();
   if (typeof sessionId !== 'string' || !sessionId || !participants || typeof participants !== 'object' || Array.isArray(participants)) throw Error('invalid_action');
   if (throughMessageId !== undefined && throughMessageId !== null && (typeof throughMessageId !== 'string' || !throughMessageId)) throw Error('invalid_action');
   const params = {workspaceId: current.workspaceId, sessionId, participants, incompleteNotice: typeof incompleteNotice === 'string' ? incompleteNotice : ''};
   if (typeof throughMessageId === 'string') params.throughMessageId = throughMessageId;
   return runtime.conversationMarkdown(params);
  },
 };
}
