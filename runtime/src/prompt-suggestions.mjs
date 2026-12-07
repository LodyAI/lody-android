import { EphemeralStore } from 'loro-crdt/base64';
import {
  EphemeralStoreAdaptor,
  EphemeralStreamCrdt,
} from '@loro-dev/streams-crdt/loro';
import {
  streamsWebSocket,
  streamsWebSocketEnabled,
} from '../vendor/cloud-runtime/src/runtime/live-read.ts';

// Official Lody prompt-suggestions ephemeral protocol (@lody/shared prompt-suggestions.ts).
export const PROMPT_SUGGESTION_TTL_MS = 24 * 60 * 60 * 1000;
const MAX_ID_LENGTH = 256;
const MAX_TEXT_LENGTH = 16_384;
const MAX_ENTRIES = 512;

export function promptSuggestionKey(machineId, sessionId) {
  return `${encodeURIComponent(machineId)}:${encodeURIComponent(sessionId)}`;
}

export function promptSuggestionsURL(grant, workspace) {
  const base = new URL(grant.gatewayBaseUrl);
  if (grant.shardHostSuffix && /^[a-z0-9.-]+$/i.test(grant.shardHostSuffix)) {
    base.protocol = 'https:';
    base.host = `presence.${grant.shardHostSuffix}`;
    base.port = '';
  }
  return `${base.toString().replace(/\/$/, '')}/ds/lody/${encodeURIComponent(`${workspace}:meta`)}?ephemeral=prompt-suggestions`;
}

function isNonEmptyId(value) {
  return typeof value === 'string' && value.length > 0 && value.length <= MAX_ID_LENGTH;
}

function isOptionalId(value) {
  return value === undefined || (typeof value === 'string' && value.length <= MAX_ID_LENGTH);
}

export function parsePromptSuggestionEntry(key, value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return null;
  const { machineId, sessionId, sourceTurnId, suggestionId, result } = value;
  if (!isNonEmptyId(machineId) || !isNonEmptyId(sessionId)) return null;
  if (key !== promptSuggestionKey(machineId, sessionId)) return null;
  if (!isOptionalId(sourceTurnId) || !isOptionalId(suggestionId)) return null;
  if (!result || typeof result !== 'object' || Array.isArray(result)) return null;
  if (result.type === 'failed') return null;
  if (result.type !== 'completed') return null;
  if (result.text === null) return null;
  if (typeof result.text !== 'string' || result.text.length > MAX_TEXT_LENGTH) return null;
  if (result.text.trim().length === 0) return null;
  return { machineId, sessionId, text: result.text };
}

export function activePromptSuggestions(states) {
  if (!states || typeof states !== 'object') return [];
  const entries = [];
  for (const [key, value] of Object.entries(states)) {
    const parsed = parsePromptSuggestionEntry(key, value);
    if (parsed) entries.push(parsed);
  }
  entries.sort((a, b) =>
    a.machineId !== b.machineId
      ? a.machineId < b.machineId ? -1 : 1
      : a.sessionId < b.sessionId ? -1 : a.sessionId > b.sessionId ? 1 : 0,
  );
  return entries.length > MAX_ENTRIES ? entries.slice(0, MAX_ENTRIES) : entries;
}

export function watchPromptSuggestions(workspace, getGrant, publish) {
  let stopped = false;
  let generation = 0;
  let close = () => {};
  let retry;
  let retryAttempt = 0;
  let last = '';

  const emit = (entries) => {
    const next = JSON.stringify(entries);
    if (last === next) return;
    last = next;
    publish(entries);
  };

  const clear = () => emit([]);

  const start = async () => {
    const version = ++generation;
    close();
    close = () => {};
    clear();
    try {
      const grant = await getGrant();
      if (stopped || version !== generation) return;
      const store = new EphemeralStore(PROMPT_SUGGESTION_TTL_MS);
      const room = new EphemeralStreamCrdt({
        streamUrl: promptSuggestionsURL(grant, workspace),
        auth: async () => (await getGrant()).token,
        ...(streamsWebSocketEnabled
          ? {
              webSocket: streamsWebSocket(
                getGrant,
                grant.gatewayBaseUrl,
                workspace,
              ),
            }
          : {}),
        adaptor: EphemeralStoreAdaptor(store),
      });
      let joined = false;
      let disconnectedAt = Date.now();
      const emitSnapshot = () => {
        if (stopped || version !== generation || !joined) return;
        emit(activePromptSuggestions(store.getAllStates()));
      };
      const detach = store.subscribe(emitSnapshot);
      const tick = setInterval(() => {
        if (!joined && Date.now() - disconnectedAt >= 25_000) reconnect();
      }, 5_000);
      close = () => {
        clearInterval(tick);
        detach();
        // Close transport before destroying its WASM store. Only disposeLegacy
        // releases the pooled WebSocket lease; `close` alone keeps it open.
        void (streamsWebSocketEnabled ? room.disposeLegacy() : room.close())
          .catch(() => {})
          .finally(() => store.destroy());
      };
      const result = await room.join({
        onStatusChange: (status) => {
          if (stopped || version !== generation) return;
          if (joined && status !== 'joined') disconnectedAt = Date.now();
          joined = status === 'joined';
          if (joined) {
            retryAttempt = 0;
            emitSnapshot();
          } else {
            clear();
            if (status === 'error' || status === 'disconnected') reconnect();
          }
        },
      });
      if (!result.ok && version === generation) reconnect();
    } catch {
      if (version === generation) reconnect();
    }
  };

  function reconnect() {
    if (stopped || retry) return;
    ++generation;
    close();
    close = () => {};
    clear();
    const delayMs = Math.min(30_000, 3_000 * 2 ** Math.min(retryAttempt++, 4));
    retry = setTimeout(() => {
      retry = undefined;
      void start();
    }, delayMs);
  }

  void start();

  return () => {
    stopped = true;
    ++generation;
    clearTimeout(retry);
    retry = undefined;
    close();
    close = () => {};
    clear();
  };
}
