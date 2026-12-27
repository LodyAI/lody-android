import test from 'node:test';
import assert from 'node:assert/strict';
import {
  StreamsRoutes,
  managedGatewayFor,
  parseRetryAfter,
} from '../vendor/cloud-runtime/src/runtime/streams-routes.ts';
import { StreamsQuality } from '../vendor/cloud-runtime/src/runtime/streams-quality.ts';
import { PATH_WATCH_DEBOUNCE_MS, watchPath } from '../src/streams-pilot.mjs';

const gateway = 'https://api.streams-api-x.loro.dev';
const tokyo = 'https://tokyo-streams.lody.ai';
const gcp = 'https://streams-api.loro.dev';

class FakeEventWebSocket {
  static instances = [];
  static throwOnConstruct = undefined;
  static reset() {
    FakeEventWebSocket.instances = [];
    FakeEventWebSocket.throwOnConstruct = undefined;
  }
  constructor(url, protocols) {
    if (FakeEventWebSocket.throwOnConstruct) {
      throw FakeEventWebSocket.throwOnConstruct(url, protocols);
    }
    this.url = url;
    this.protocols = protocols;
    this.protocol = Array.isArray(protocols) ? protocols[0] : protocols;
    this.readyState = 0; // CONNECTING
    this.closed = undefined;
    this._listeners = new Map();
    FakeEventWebSocket.instances.push(this);
  }
  addEventListener(type, fn) {
    const set = this._listeners.get(type) ?? new Set();
    set.add(fn);
    this._listeners.set(type, set);
  }
  removeEventListener(type, fn) {
    this._listeners.get(type)?.delete(fn);
  }
  _emit(type, event = {}) {
    const handler = this['on' + type];
    if (typeof handler === 'function') handler(event);
    for (const fn of [...(this._listeners.get(type) ?? [])]) fn(event);
  }
  emitOpen() {
    this.readyState = 1;
    this._emit('open', {});
  }
  emitError() {
    this._emit('error', {});
  }
  emitClose(code = 1006, reason = '') {
    this.readyState = 3;
    this._emit('close', { code, reason });
  }
  close(code = 1000, reason = '') {
    this.closed = { code, reason };
    if (this.readyState !== 3) {
      this.readyState = 3;
      this._emit('close', { code, reason });
    }
  }
}

test('default probe issues only stateless GET /readyz (never anonymous WSS) and rejects captive portal HTML', async (t) => {
  const prevFetch = globalThis.fetch;
  const prevWs = globalThis.WebSocket;
  const seenFetch = [];
  let wsCalls = 0;
  globalThis.WebSocket = class {
    constructor() {
      wsCalls++;
      throw new Error('anonymous WS probe must not run');
    }
  };
  globalThis.fetch = async (url, init) => {
    seenFetch.push({ url: String(url), init });
    if (String(url) === `${tokyo}/readyz`) {
      return new Response('<html>Captive Portal Login</html>', {
        status: 200,
        headers: { 'content-type': 'text/html' },
      });
    }
    if (String(url) === `${gcp}/readyz`) {
      return new Response('ready\n', { status: 200 });
    }
    return new Response('ok', { status: 200 });
  };
  t.after(() => {
    globalThis.fetch = prevFetch;
    globalThis.WebSocket = prevWs;
  });

  const routes = new StreamsRoutes();
  t.after(() => routes.reset());
  const now = Date.UTC(2027, 0, 1);
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => 0.5);

  await routes.configure(gateway, ['tokyo', 'gcp'], now + 600_000, new Set(), null);

  assert.equal(wsCalls, 0, 'probe() must not open anonymous WebSocket connections');
  assert.deepEqual(
    seenFetch.map((entry) => entry.url).sort(),
    [`${gateway}/readyz`, `${gcp}/readyz`, `${tokyo}/readyz`].sort(),
  );
  for (const entry of seenFetch) {
    assert.equal(entry.init.credentials, 'omit');
    assert.equal(entry.init.cache, 'no-store');
    assert.equal(entry.init.redirect, 'error');
  }

  // Only GCP answered with exact "ready"; both captive portal HTML on Tokyo and "ok" on direct were rejected.
  const fetched = [];
  await routes.fetch(
    async (url) => {
      fetched.push(String(url));
      return new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.deepEqual(fetched, [`${gcp}/ds/lody/workspace:meta`]);
});

test('late grant renewal updates expiry in place without killing healthy proxied sockets', async (t) => {
  const prevWs = globalThis.WebSocket;
  FakeEventWebSocket.reset();
  globalThis.WebSocket = FakeEventWebSocket;
  t.after(() => {
    globalThis.WebSocket = prevWs;
  });

  let now = Date.UTC(2027, 0, 1);
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => 0.5);

  const routes = new StreamsRoutes(async (base) => (base === tokyo ? 20 : 200));
  t.after(() => routes.reset());

  await routes.configure(gateway, ['tokyo', 'gcp'], now + 60_000, new Set(), null);
  const socket = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(socket.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  socket.emitOpen();

  // Grant expires 10 seconds BEFORE renewal arrives (late renewal).
  now += 70_000;
  await routes.configure(gateway, ['tokyo', 'gcp'], now + 600_000, new Set(), null);

  assert.equal(socket.closed, undefined, 'late renewal with same offer must preserve open proxied socket');
  assert.equal(socket.readyState, 1);
});

test('partial route revocation closes only sockets on withdrawn routes', async (t) => {
  const prevWs = globalThis.WebSocket;
  FakeEventWebSocket.reset();
  globalThis.WebSocket = FakeEventWebSocket;
  t.after(() => {
    globalThis.WebSocket = prevWs;
  });

  let now = Date.UTC(2027, 0, 1);
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => 0.5);

  let prefer = tokyo;
  const routes = new StreamsRoutes(async (base) => (base === prefer ? 20 : 300));
  t.after(() => routes.reset());

  // Open a Tokyo socket first.
  await routes.configure(gateway, ['tokyo', 'gcp'], now + 3_600_000, new Set(), null);
  const tokyoSocket = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(tokyoSocket.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  tokyoSocket.emitOpen();

  // Switch selection to GCP and open a GCP socket too.
  prefer = gcp;
  now += 20 * 60_000;
  routes.pathChanged();
  await routes.refresh();
  const gcpSocket = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(gcpSocket.url, 'wss://streams-api.loro.dev/ds/ws');
  gcpSocket.emitOpen();

  // Withdraw GCP only (`['tokyo']`): GCP socket closes with 1000, Tokyo socket stays open.
  await routes.configure(gateway, ['tokyo'], now + 3_600_000, new Set(), null);
  assert.deepEqual(gcpSocket.closed, { code: 1000, reason: '' });
  assert.equal(tokyoSocket.closed, undefined);

  // Retained 2-route Tokyo socket disconnecting still safely falls back without crashing.
  tokyoSocket.emitClose(1006);
  const nextUrls = [];
  await routes.fetch(
    async (url) => {
      nextUrls.push(String(url));
      return new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.deepEqual(nextUrls, [`${gateway}/ds/lody/workspace:meta`]);
});

test('lazy business WS pre-open failure applies exponential backoff (60s..30m), falls back, and clears on open/path change', async (t) => {
  const prevWs = globalThis.WebSocket;
  FakeEventWebSocket.reset();
  globalThis.WebSocket = FakeEventWebSocket;
  t.after(() => {
    globalThis.WebSocket = prevWs;
  });

  let now = Date.UTC(2027, 0, 1);
  let perf = 10_000;
  const advance = (ms) => {
    now += ms;
    perf += ms;
  };
  t.mock.method(Date, 'now', () => now);
  t.mock.method(performance, 'now', () => perf);
  t.mock.method(Math, 'random', () => 0);

  const probed = [];
  const routes = new StreamsRoutes(async (base) => {
    probed.push(base);
    if (base === tokyo) return 20;
    if (base === gcp) return 150;
    return 250;
  });
  t.after(() => routes.reset());

  await routes.configure(gateway, ['tokyo', 'gcp'], now + 10 * 3_600_000, new Set(), null);

  // First business WS on Tokyo fails before open with abnormal code 1006 -> 60s backoff, falls back to GCP.
  const ws1 = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws1.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  ws1.emitClose(1006);

  const ws2 = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws2.url, 'wss://streams-api.loro.dev/ds/ws', 'must immediately fall back to next fastest route');

  // While Tokyo is in 60s backoff, probing at +30s skips Tokyo.
  probed.length = 0;
  advance(30_000);
  await routes.refresh();
  assert.equal(probed.includes(tokyo), false, 'backed-off Tokyo route must not be probed during backoff');

  // After 60s backoff + 120s quality penalty expire (and routine interval elapses), Tokyo is probed and re-selected.
  probed.length = 0;
  advance(10 * 60_000);
  await routes.refresh();
  assert.equal(probed.includes(tokyo), true);
  const ws3 = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws3.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  ws3.emitClose(1002); // Second pre-open failure doubles backoff to 120s.

  // At +90s (still within 120s doubled backoff), Tokyo stays skipped.
  probed.length = 0;
  advance(90_000);
  await routes.refresh();
  assert.equal(probed.includes(tokyo), false, 'second pre-open WS failure must double backoff to 120s');

  // Physical path change immediately clears backoff so Tokyo is probed again.
  probed.length = 0;
  await routes.pathChanged();
  assert.equal(probed.includes(tokyo), true);

  // Intentional closure on revocation (closingSockets guard) must not trigger WS failure backoff.
  const wsConnecting = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(wsConnecting.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  await routes.configure(gateway, ['gcp'], now + 10 * 3_600_000, new Set(), null);
  assert.deepEqual(wsConnecting.closed, { code: 1000, reason: '' });
  probed.length = 0;
  await routes.configure(gateway, ['tokyo', 'gcp'], now + 10 * 3_600_000, new Set(), null);
  assert.equal(probed.includes(tokyo), true, 'intentional socket closure must not put Tokyo into WS backoff');
});

test('429 and 503 Retry-After suppress both business routing and active /readyz probes', async (t) => {
  assert.equal(parseRetryAfter('45'), 45_000);
  assert.equal(parseRetryAfter('0'), 1_000);
  assert.equal(parseRetryAfter('999'), 300_000);
  const fixedNow = Date.UTC(2027, 0, 1, 0, 0, 0);
  assert.equal(parseRetryAfter(new Date(fixedNow + 90_000).toUTCString(), fixedNow), 90_000);

  let now = fixedNow;
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => 0);

  const probed = [];
  let tokyoProbeResult = 20;
  const routes = new StreamsRoutes(async (base) => {
    probed.push(base);
    if (base === tokyo) return tokyoProbeResult;
    if (base === gcp) return 80;
    return 200;
  });
  t.after(() => routes.reset());

  await routes.configure(gateway, ['tokyo', 'gcp'], now + 3_600_000, new Set(), null);

  // Business fetch gets 429 + Retry-After: 120 on Tokyo -> cools down Tokyo and falls back to GCP.
  const sent = [];
  const res429 = await routes.fetch(
    async (url) => {
      sent.push(String(url));
      return new Response('rate limited', { status: 429, headers: { 'Retry-After': '120' } });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.equal(res429.status, 429);
  assert.deepEqual(sent, [`${tokyo}/ds/lody/workspace:meta`]);

  // Next business fetch routes to GCP instead of cooled-down Tokyo.
  sent.length = 0;
  await routes.fetch(
    async (url) => {
      sent.push(String(url));
      return new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.deepEqual(sent, [`${gcp}/ds/lody/workspace:meta`]);

  // At +60s (still within 120s Retry-After), refresh() skips probing Tokyo.
  probed.length = 0;
  now += 60_000;
  await routes.refresh();
  assert.equal(probed.includes(tokyo), false);

  // Probe-returned Retry-After on GCP (simulating 503 Retry-After on /readyz) cools down GCP too.
  now += 61_000;
  tokyoProbeResult = { ms: Infinity, retryAfterMs: 90_000 };
  await routes.refresh();
  probed.length = 0;
  now += 60_000;
  await routes.refresh();
  assert.equal(probed.includes(tokyo), false);
});

test('routine probe interval jitters ±25%, healthy steady-state defers up to 60m, and resume() honors 5m cooldown', async (t) => {
  const prevWs = globalThis.WebSocket;
  FakeEventWebSocket.reset();
  globalThis.WebSocket = FakeEventWebSocket;
  t.after(() => {
    globalThis.WebSocket = prevWs;
  });

  // StreamsQuality.healthy() check
  const q = new StreamsQuality();
  assert.equal(q.healthy('tokyo', 900_000, 1000), false);
  q.observe('tokyo', 'ack', 120, 1000);
  assert.equal(q.healthy('tokyo', 900_000, 5000), true);
  q.observe('tokyo', 'disconnect', 0, 6000);
  assert.equal(q.healthy('tokyo', 900_000, 7000), false);

  // ±25% routine jitter: random=0 -> 7.5m (450s), random=1 -> 12.5m (750s).
  let now = Date.UTC(2027, 0, 1);
  let rand = 0;
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => rand);

  let probes = 0;
  const routes = new StreamsRoutes(async (base) => {
    probes++;
    return base === tokyo ? 20 : 200;
  });
  t.after(() => routes.reset());

  await routes.configure(gateway, ['tokyo'], now + 10 * 3_600_000, new Set(), null);
  const initialProbes = probes;

  // Same-network resume within 5 minutes skips immediate re-probe.
  routes.setForeground(false);
  now += 4 * 60_000;
  routes.setForeground(true);
  assert.equal(probes, initialProbes, 'resume() within 5m of successful race must not re-probe');

  // With an open business socket, routine probe at 8m (past 7.5m min jitter) is deferred.
  const openSocket = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  openSocket.emitOpen();

  now += 4 * 60_000; // 8m total
  await routes.refresh();
  assert.equal(probes, initialProbes, 'healthy steady-state with open socket defers routine re-probe');

  // Past 60m quiet ceiling, routine re-probe runs again.
  now += 61 * 60_000;
  await routes.refresh();
  assert.ok(probes > initialProbes, 'routine probe must eventually run after 60m quiet ceiling');

  // Resume after >5m without failures triggers a fresh probe.
  const beforeResume = probes;
  routes.setForeground(false);
  now += 6 * 60_000;
  routes.setForeground(true);
  await Promise.resolve();
  assert.ok(probes > beforeResume, 'resume() after 5m cooldown triggers probe');
});

test('watchPath debounces rapid online and connection change bursts by 500ms and cleans up safely', (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  assert.equal(PATH_WATCH_DEBOUNCE_MS, 500);

  const target = new EventTarget();
  const connection = new EventTarget();
  let calls = 0;
  const stop = watchPath({ online: () => calls++ }, { target, connection });

  target.dispatchEvent(new Event('online'));
  t.mock.timers.tick(200);
  connection.dispatchEvent(new Event('change'));
  t.mock.timers.tick(300);
  connection.dispatchEvent(new Event('change'));
  t.mock.timers.tick(499);
  assert.equal(calls, 0, 'must not fire before 500ms quiet window');

  t.mock.timers.tick(1);
  assert.equal(calls, 1, 'burst of online + connection changes coalesces to one routes.online() call');

  // Stopping cancels a pending timer and unhooks listeners.
  target.dispatchEvent(new Event('online'));
  t.mock.timers.tick(250);
  stop();
  t.mock.timers.tick(500);
  connection.dispatchEvent(new Event('change'));
  t.mock.timers.tick(500);
  assert.equal(calls, 1, 'stopped watcher must not fire pending or future events');

  // Unconfigured StreamsRoutes or throwing teardown target never raises unhandled errors.
  const unconfigured = new StreamsRoutes();
  const stopUnconfigured = watchPath(unconfigured, { target, connection });
  target.dispatchEvent(new Event('online'));
  t.mock.timers.tick(500);
  stopUnconfigured();

  const stopThrowing = watchPath(
    {
      online() {
        throw new Error('destroyed');
      },
    },
    { target, connection },
  );
  target.dispatchEvent(new Event('online'));
  t.mock.timers.tick(500);
  stopThrowing();

  assert.equal(managedGatewayFor('https://write-a.streams-api-x.loro.dev'), gateway);
});
