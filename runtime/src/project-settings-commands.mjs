// Project settings with the native identity; a request cannot select another account/workspace.
const actions = new Set([
 'getWorktree',
 'setWorktree',
 'getDefaultMcp',
 'setDefaultMcp',
 'getHistory',
 'syncHistory',
 'importHistory',
 'resolveHistoryConflict',
 'deleteLocalProject',
 'renameLocalProject',
]);

export function projectSettingsCommands(runtime, identity) {
 return {
  async projectSettings(input, signal) {
   signal?.throwIfAborted();
   const scope = identity();
   if (!scope?.workspaceId || !scope?.userId) return { error: 'not_connected' };
   if (!input || !actions.has(input.action)) return { error: 'project_settings_invalid' };
   try {
    return await runtime.projectSettings({
     ...input,
     workspaceId: scope.workspaceId,
     userId: scope.userId,
    });
   } catch (error) {
    const code = String(error?.message ?? '');
    return { error: code || 'project_settings_failed' };
   }
  },
 };
}
