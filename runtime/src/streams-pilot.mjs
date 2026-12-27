// Capture only the two transports needed for anonymous probes and already-authorized sockets.
// network.mjs replaces both globals with the workspace guard after module initialization.
export const rawFetch = globalThis.fetch.bind(globalThis);
export const RawSocket = globalThis.WebSocket;

export const PATH_WATCH_DEBOUNCE_MS = 500;

export function watchPath(
  routes,
  {
    target = globalThis,
    connection = globalThis.navigator?.connection,
    debounceMs = PATH_WATCH_DEBOUNCE_MS,
  } = {},
) {
  let timer;
  let stopped = false;
  const changed = () => {
    if (stopped || !routes) return;
    clearTimeout(timer);
    timer = setTimeout(() => {
      timer = undefined;
      if (stopped) return;
      try {
        routes.online?.();
      } catch {
        // Ignore late timer callbacks after teardown or before configuration.
      }
    }, debounceMs);
  };
  target?.addEventListener?.('online', changed);
  connection?.addEventListener?.('change', changed);
  return () => {
    stopped = true;
    clearTimeout(timer);
    timer = undefined;
    target?.removeEventListener?.('online', changed);
    connection?.removeEventListener?.('change', changed);
  };
}
