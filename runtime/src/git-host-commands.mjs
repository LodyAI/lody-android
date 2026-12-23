// Settings › Git integrations › GitLab with the native identity: a request cannot select
// another account or workspace. The shared runtime seals every operation to the computer.
const actions = new Set([
 'machines',
 'list',
 'upsert',
 'test',
 'remove',
 'list-repos',
 'list-github-prs',
 'list-gitlab-mrs',
]);
// `failure` is a runtime code (offline, outdated); `error` is the computer's own message.

export function gitHostCommands(runtime, identity) {
 return {
  async gitHosts(input, signal) {
   signal?.throwIfAborted();
   const scope = identity();
   if (!scope?.workspaceId || !scope?.userId) return {failure: 'not_connected'};
   if (!input || !actions.has(input.action)) return {failure: 'git_hosts_invalid'};
   try {
    return await runtime.gitHosts({...input, workspaceId: scope.workspaceId, userId: scope.userId});
   } catch (error) {
    const code = String(error?.message ?? '');
    return {failure: code || 'git_hosts_failed'};
   }
  },
 };
}
