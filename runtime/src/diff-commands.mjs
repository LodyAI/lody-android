// The dispatcher calls an adapter as `(...nativeArgs, signal)`, so an omitted optional argument
// leaves the AbortSignal in its position. Accept only the machine's comparison scopes and plain
// paging options objects, never an AbortSignal or arbitrary string from a misplaced argument.
const DIFF_SCOPES = new Set(['branch', 'uncommitted']);
const MAX_PAGE_LIMIT = 128;

const isPlainOptionsObject = (value) =>
  value !== null &&
  typeof value === 'object' &&
  !Array.isArray(value) &&
  typeof value.aborted !== 'boolean';

export const withDiffScope = (params, scope) =>
  DIFF_SCOPES.has(scope) ? { ...params, scope } : params;

export const withPageOptions = (params, options, { allowLimit = true } = {}) => {
  if (!isPlainOptionsObject(options)) return params;
  const next = { ...params };
  if (typeof options.cursor === 'string' && options.cursor.trim().length > 0) {
    next.cursor = options.cursor.trim();
  }
  if (allowLimit && typeof options.limit === 'number' && Number.isInteger(options.limit) && options.limit >= 1) {
    next.limit = Math.min(options.limit, MAX_PAGE_LIMIT);
  }
  return next;
};

export const withDiffScopeAndPage = (params, scopeOrOptions, maybeOptions, options) => {
  if (DIFF_SCOPES.has(scopeOrOptions)) {
    return withPageOptions({ ...params, scope: scopeOrOptions }, maybeOptions, options);
  }
  return withPageOptions(params, scopeOrOptions, options);
};
