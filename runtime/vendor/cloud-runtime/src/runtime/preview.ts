import type { LoroDoc } from 'loro-crdt/base64';
import type { RpcReply } from './machine-rpc';

export type PreviewTarget = { protocol: 'http' | 'https'; host: string; port: number; path?: string };
type ResponseKey = { type: 'rpc-secret-public-key-v1'; algorithm: 'ECDH-P256-AES-256-GCM'; keyId: string; publicKey: { kty: 'EC'; crv: 'P-256'; x?: string; y?: string } };
type PreviewProof = { runtimeNonce: string; requestId: string; requestToken: string };
type ControlArgs = { workspaceId: string; machineId: string; sessionId: string; userId: string; rpc: (method: string, params: object, timeoutMs: number) => Promise<RpcReply>; mintToken: (intent: object) => Promise<unknown> };
type ControlResult = { url?: string; expiresAt?: number; active?: boolean; error?: string; message?: string; status?: number };

const LOOPBACK = new Set(['localhost', '127.0.0.1', '::1', '[::1]']);
const TUNNEL_HOST = /^[a-z0-9]+(?:-[a-z0-9]+)*\.trycloudflare\.com$/;
const TOKEN_PARAM = '__lody_preview_token';
const DEFAULT_TTL_MS = 60 * 60_000;
const AAD_LABEL = 'lody-machine-rpc-secret-v1';
const ECDH = { name: 'ECDH', namedCurve: 'P-256' } as const;

const runtimeNonces = new Map<string, string>();
const nonceInFlight = new Map<string, Promise<string | undefined>>();
let cachedNoSecretKey: Promise<ResponseKey> | undefined;

function target(value: unknown): PreviewTarget | undefined {
  const v = value as Record<string, unknown> | undefined;
  if (!v || (v.protocol !== 'http' && v.protocol !== 'https') || typeof v.host !== 'string' || !LOOPBACK.has(v.host.trim().toLowerCase()) || typeof v.port !== 'number' || !Number.isInteger(v.port) || v.port < 1 || v.port > 65535) return undefined;
  if (v.path === undefined) return { protocol: v.protocol, host: v.host, port: v.port };
  return typeof v.path === 'string' && v.path.startsWith('/') ? { protocol: v.protocol, host: v.host, port: v.port, path: v.path } : undefined;
}

export function previewSummary(doc: LoroDoc): { label: string; active: boolean } | undefined {
  const t = previewTarget(doc);
  if (!t) return undefined;
  const status = (doc.getMap('preview').toJSON() as Record<string, any>).connection?.status;
  return { label: `${t.host}:${t.port}`, active: status === 'active' || status === 'creating' };
}

export function previewTarget(doc: LoroDoc): PreviewTarget | undefined {
  const s = doc.getMap('preview').toJSON() as Record<string, any>;
  if (['reported', 'validating', 'available'].includes(s.candidate?.status)) return target(s.candidate.target);
  if (['creating', 'active'].includes(s.connection?.status)) return target(s.connection.target);
  return undefined;
}

function parseTunnelUrl(value: unknown): URL | undefined {
  if (typeof value !== 'string') return undefined;
  try {
    const u = new URL(value);
    return u.protocol === 'https:' &&
      !u.username &&
      !u.password &&
      !u.port &&
      TUNNEL_HOST.test(u.hostname) &&
      (!u.searchParams.has(TOKEN_PARAM) || Boolean(u.searchParams.get(TOKEN_PARAM)))
      ? u
      : undefined;
  } catch {
    return undefined;
  }
}

export function viewerUrl(publicUrl: unknown, path = '/'): string | undefined {
  const gateway = parseTunnelUrl(publicUrl);
  if (!gateway) return undefined;
  const viewer = new URL(path, gateway.origin);
  if (viewer.origin !== gateway.origin) return undefined; // Block `//host` protocol-relative paths.
  gateway.searchParams.forEach((v, k) => viewer.searchParams.set(k, v));
  return viewer.href;
}

const posNum = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) && v > 0 ? v : undefined);
const resolveExpiresAt = (r: Record<string, any> | undefined) => posNum(r?.expiresAt) ?? (posNum(r?.connection?.updatedAt) ?? Date.now()) + DEFAULT_TTL_MS;

async function getRuntimeNonce(args: ControlArgs, forceRefresh = false) {
  const key = `${args.workspaceId}:${args.machineId}`;
  if (!forceRefresh) {
    const cached = runtimeNonces.get(key);
    if (cached) return { nonce: cached, fromCache: true };
  } else runtimeNonces.delete(key);
  let pending = nonceInFlight.get(key);
  if (!pending) {
    // Older CLIs drop unknown methods without replying, so silence means unsupported.
    pending = args
      .rpc('machine/preview-control', {}, 15_000)
      .then((c) => {
        const n = (c?.result as Record<string, unknown> | undefined)?.runtimeNonce;
        if (typeof n !== 'string' || !n) return undefined;
        runtimeNonces.set(key, n);
        return n;
      })
      .catch(() => undefined)
      .finally(() => {
        if (nonceInFlight.get(key) === pending) nonceInFlight.delete(key);
      });
    nonceInFlight.set(key, pending);
  }
  const nonce = await pending;
  return nonce ? { nonce, fromCache: false } : undefined;
}

const isRuntimeChanged = (reply: RpcReply): boolean => {
  const r = reply.result as Record<string, any> | undefined;
  return r?.success !== true && [r?.message, r?.error, reply.error?.message, reply.error?.code].some((v) => typeof v === 'string' && v.includes('Preview runtime changed'));
};

const failure = (reply: RpcReply): ControlResult => {
  const r = reply.result as Record<string, any> | undefined;
  return { error: r?.error ?? reply.error?.code ?? 'failed', message: r?.message ?? reply.error?.message };
};

async function runSigned(
  args: ControlArgs,
  operation: object,
  method: string,
  extra: object,
  timeoutMs: number,
  prefetched?: { nonce: string; fromCache: boolean },
): Promise<{ reply: RpcReply; proof: PreviewProof } | { error: string; status?: number }> {
  const mint = async (
    force: boolean,
    known?: { nonce: string; fromCache: boolean },
  ): Promise<{ proof: PreviewProof; fromCache: boolean } | { error: string; status?: number }> => {
    const resolved = known ?? (await getRuntimeNonce(args, force));
    if (!resolved) return { error: 'unsupported' };
    const requestId = crypto.randomUUID();
    const requestToken = await args.mintToken({ workspaceId: args.workspaceId, machineId: args.machineId, sessionId: args.sessionId, runtimeNonce: resolved.nonce, requestId, operation });
    if (typeof requestToken === 'string') return { proof: { runtimeNonce: resolved.nonce, requestId, requestToken }, fromCache: resolved.fromCache };
    const status = (requestToken as { status?: number } | undefined)?.status;
    return status ? { error: status === 400 ? 'backend_rejected' : 'unauthorized', status } : { error: 'unauthorized' };
  };
  const exec = (proof: PreviewProof) => args.rpc(method, { sessionId: args.sessionId, requestedByUserId: args.userId, proof, ...extra }, timeoutMs);
  const first = await mint(false, prefetched);
  if ('error' in first) return first;
  const reply = await exec(first.proof);
  if (!first.fromCache || !isRuntimeChanged(reply)) return { reply, proof: first.proof };
  const refreshed = await mint(true);
  if ('error' in refreshed) return refreshed;
  return { reply: await exec(refreshed.proof), proof: refreshed.proof };
}

const b64u = (b: Uint8Array) => btoa(String.fromCharCode(...b)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const unb64u = (v: string) => {
  const s = v.replace(/-/g, '+').replace(/_/g, '/');
  return Uint8Array.from(atob(s.padEnd(Math.ceil(s.length / 4) * 4, '=')), (c) => c.charCodeAt(0));
};

async function responseRecipient(needsDecrypt = true) {
  const pair = await crypto.subtle.generateKey(ECDH, false, ['deriveKey']);
  const { x, y } = await crypto.subtle.exportKey('jwk', pair.publicKey);
  const key: ResponseKey = { type: 'rpc-secret-public-key-v1', algorithm: 'ECDH-P256-AES-256-GCM', keyId: b64u(crypto.getRandomValues(new Uint8Array(16))), publicKey: { kty: 'EC', crv: 'P-256', x, y } };
  if (!needsDecrypt) return { key, decrypt: undefined };
  const decrypt = async (env: Record<string, any>, context: string) => {
    if (env.keyId !== key.keyId) throw new Error('key_mismatch');
    const epk = env.ephemeralPublicKey;
    const sender = await crypto.subtle.importKey('jwk', { kty: 'EC', crv: 'P-256', x: epk?.x, y: epk?.y }, ECDH, false, []);
    const shared = await crypto.subtle.deriveKey({ name: 'ECDH', public: sender }, pair.privateKey, { name: 'AES-GCM', length: 256 }, false, ['decrypt']);
    const pt = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: unb64u(env.iv), additionalData: new TextEncoder().encode(`${AAD_LABEL}\0${key.keyId}\0${context}`) }, shared, unb64u(env.ciphertext));
    return new TextDecoder().decode(pt);
  };
  return { key, decrypt };
}

const noSecretRecipient = async () => ({ key: await (cachedNoSecretKey ??= responseRecipient(false).then((r) => r.key)), decrypt: undefined });

/** One signed device-preview lifecycle call; the viewer URL is decrypted only for this request. */
async function deviceControl(args: ControlArgs & { command: { action: string } }, platform: 'ios-simulator' | 'android-emulator') {
  const method = `${platform}/control`;
  const needsSecret = args.command.action !== 'list' && args.command.action !== 'stop';
  const [recipient, prefetched] = await Promise.all([needsSecret ? responseRecipient() : noSecretRecipient(), getRuntimeNonce(args, false)]);
  if (!prefetched) return { error: 'unsupported' };
  const res = await runSigned(args, { action: platform, command: args.command, responseKey: recipient.key }, method, { command: args.command, responseKey: recipient.key }, 45_000, prefetched);
  if ('error' in res) return res;
  const result = res.reply.result as Record<string, any> | undefined;
  if (result?.success !== true) return failure(res.reply);
  if (!result.preview) return result;
  const { viewerUrlEnvelope, ...preview } = result.preview;
  if (!viewerUrlEnvelope) return { ...result, preview };
  if (!recipient.decrypt) throw new Error('unexpected_viewer_url');
  const ctx = JSON.stringify([method, args.workspaceId, args.machineId, args.sessionId, res.proof.requestId]);
  const url = parseTunnelUrl(await recipient.decrypt(viewerUrlEnvelope, ctx));
  if (!url) throw new Error('invalid_viewer_url');
  return { ...result, preview: { ...preview, viewerUrl: url.href } };
}

export const iosSimulatorControl = (args: ControlArgs & { command: { action: string } }) => deviceControl(args, 'ios-simulator');
export const androidEmulatorControl = (args: ControlArgs & { command: { action: string } }) => deviceControl(args, 'android-emulator');

export async function createPreview(args: ControlArgs & { target: PreviewTarget; restart?: boolean }): Promise<ControlResult> {
  const restart = args.restart === true;
  const approval = { source: 'browser_address', targetClass: 'loopback', target: args.target, confirmedByUserId: args.userId, confirmedAt: Date.now() };
  const res = await runSigned(args, { action: 'create', target: args.target, restart }, 'session/preview-create', { target: args.target, approval, ...(restart ? { restart: true } : {}) }, 290_000);
  if ('error' in res) return res;
  const result = res.reply.result as Record<string, any> | undefined;
  const url = viewerUrl(result?.connection?.publicUrl, args.target.path);
  return result?.success === true && url ? { url, expiresAt: resolveExpiresAt(result), active: true } : failure(res.reply);
}

export async function statusPreview(args: ControlArgs & { target?: PreviewTarget }): Promise<ControlResult> {
  const res = await runSigned(args, { action: 'status' }, 'session/preview-status', {}, 20_000);
  if ('error' in res) return res;
  const result = res.reply.result as Record<string, any> | undefined;
  if (result?.success !== true) return failure(res.reply);
  if (result.connection?.status === 'active') {
    const cp = result.connection?.target?.path;
    const url = viewerUrl(result.connection?.publicUrl, args.target?.path ?? (typeof cp === 'string' && cp.startsWith('/') ? cp : '/'));
    if (url) return { url, expiresAt: resolveExpiresAt(result), active: true };
  }
  return { active: false };
}

export async function revokePreview(args: ControlArgs & { stopProcess?: boolean }): Promise<ControlResult> {
  const stop = args.stopProcess === true ? { stopProcess: true } : {};
  const res = await runSigned(args, { action: 'revoke', ...stop }, 'session/preview-revoke', stop, 35_000);
  if ('error' in res) return res;
  return (res.reply.result as Record<string, unknown> | undefined)?.success === true ? {} : failure(res.reply);
}
