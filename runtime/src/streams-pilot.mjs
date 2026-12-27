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
  let lastType = connection?.type;
  const schedule = () => {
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
  const onOnline = () => {
    if (connection?.type !== undefined) lastType = connection.type;
    schedule();
  };
  const onConnectionChange = () => {
    const nextType = connection?.type;
    if (nextType !== undefined) {
      if (nextType === lastType) return;
      lastType = nextType;
      if (nextType === 'none') {
        clearTimeout(timer);
        timer = undefined;
        return;
      }
    }
    schedule();
  };
  target?.addEventListener?.('online', onOnline);
  connection?.addEventListener?.('change', onConnectionChange);
  return () => {
    stopped = true;
    clearTimeout(timer);
    timer = undefined;
    target?.removeEventListener?.('online', onOnline);
    connection?.removeEventListener?.('change', onConnectionChange);
  };
}
