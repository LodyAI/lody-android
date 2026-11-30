// Android adapter over the shared runtime's Today daily outline notes contract.
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;
const nonEmpty = (value, max = 256) => typeof value === 'string' && value.length > 0 && value.length <= max;

export function todayCommands(runtime, identity) {
 const scope = () => {
  const current = identity();
  if (!current?.workspaceId || !current?.userId) throw Error('not_connected');
  return current;
 };
 const requireUser = userId => {
  if (!nonEmpty(userId, 256)) throw Error('invalid_action');
  return userId;
 };
 const requireDate = date => {
  if (typeof date !== 'string' || !DATE_RE.test(date)) throw Error('invalid_action');
  return date;
 };
 return {
  todayListDates: userId => {
   const current = scope();
   return runtime.todayListDates({workspaceId: current.workspaceId, userId: requireUser(userId)});
  },
  todayOpenPage: (userId, date, cachedSnapshotBase64) => {
   const current = scope();
   return runtime.todayOpenPage({
    workspaceId: current.workspaceId,
    userId: requireUser(userId),
    date: requireDate(date),
    ...(typeof cachedSnapshotBase64 === 'string' && cachedSnapshotBase64.length > 0 ? {cachedSnapshotBase64} : {}),
   });
  },
  todayClosePage: (userId, date) => {
   const current = scope();
   return runtime.todayClosePage({workspaceId: current.workspaceId, userId: requireUser(userId), date: requireDate(date)});
  },
  todayCloseAll: () => {
   scope();
   return runtime.todayCloseAll({});
  },
  todayGetSubtree: (userId, date, rootId) => {
   const current = scope();
   if (!nonEmpty(rootId, 256)) throw Error('invalid_action');
   return runtime.todayGetSubtree({workspaceId: current.workspaceId, userId: requireUser(userId), date: requireDate(date), rootId});
  },
  todayCommand: (userId, date, command) => {
   const current = scope();
   if (!command || typeof command !== 'object' || typeof command.type !== 'string') throw Error('invalid_action');
   return runtime.todayCommand({workspaceId: current.workspaceId, userId: requireUser(userId), date: requireDate(date), command});
  },
  todayExtract: (userId, date, ids, includeAncestors) => {
   const current = scope();
   if (!Array.isArray(ids) || !ids.every(id => nonEmpty(id, 256))) throw Error('invalid_action');
   return runtime.todayExtract({
    workspaceId: current.workspaceId,
    userId: requireUser(userId),
    date: requireDate(date),
    ids,
    ...(includeAncestors === true ? {includeAncestors: true} : {}),
   });
  },
  todayAppendSession: (userId, date, sessionId, cachedSnapshotBase64) => {
   const current = scope();
   if (!nonEmpty(sessionId, 256)) throw Error('invalid_action');
   return runtime.todayAppendSession({
    workspaceId: current.workspaceId,
    userId: requireUser(userId),
    date: requireDate(date),
    sessionId,
    ...(typeof cachedSnapshotBase64 === 'string' && cachedSnapshotBase64.length > 0 ? {cachedSnapshotBase64} : {}),
   });
  },
 };
}
