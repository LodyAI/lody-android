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

test('lazy business WS pre-open failure decouples WS backoff (60s..30m) from healthy HTTPS, falls back on WS, and clears on open/path change', async (t) => {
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

  const routes = new StreamsRoutes(async (base) => {
    if (base === tokyo) return 20;
    if (base === gcp) return 150;
    return 250;
  });
  t.after(() => routes.reset());

  await routes.configure(gateway, ['tokyo', 'gcp'], now + 10 * 3_600_000, new Set(), null);

  // First business WS on Tokyo fails before open with abnormal code 1006 -> 60s WS backoff.
  const ws1 = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws1.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  ws1.emitClose(1006);

  // Decoupled: HTTPS fetch still preserves healthy Tokyo (e.g. MITM proxy allowing HTTPS but blocking WS Upgrade).
  const httpUrls = [];
  await routes.fetch(
    async (url) => {
      httpUrls.push(String(url));
      return new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.deepEqual(httpUrls, [`${tokyo}/ds/lody/workspace:meta`], 'pre-open WS failure must keep working HTTPS on Tokyo');

  // Next business WS skips backed-off Tokyo and immediately falls back to GCP.
  const ws2 = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws2.url, 'wss://streams-api.loro.dev/ds/ws', 'must immediately fall back to next fastest WS route');

  // At +30s (still within 60s WS backoff), WS still picks GCP.
  advance(30_000);
  const ws2b = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws2b.url, 'wss://streams-api.loro.dev/ds/ws');

  // After 60s WS backoff expires, WS tries Tokyo again; a second pre-open failure (1002) doubles backoff to 120s.
  advance(31_000);
  const ws3 = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws3.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  ws3.emitClose(1002);

  // At +90s (within 120s doubled backoff), WS still skips Tokyo for GCP.
  advance(90_000);
  const ws4 = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws4.url, 'wss://streams-api.loro.dev/ds/ws', 'second pre-open WS failure must double backoff to 120s');

  // Physical path change immediately clears WS backoff so Tokyo is tried again.
  await routes.pathChanged();
  const ws5 = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws5.url, 'wss://tokyo-streams.lody.ai/ds/ws');

  // Intentional closure on revocation (closingSockets guard) must not trigger WS failure backoff.
  await routes.configure(gateway, ['gcp'], now + 10 * 3_600_000, new Set(), null);
  assert.deepEqual(ws5.closed, { code: 1000, reason: '' });
  await routes.configure(gateway, ['tokyo', 'gcp'], now + 10 * 3_600_000, new Set(), null);
  const ws6 = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(ws6.url, 'wss://tokyo-streams.lody.ai/ds/ws', 'intentional socket closure must not put Tokyo into WS backoff');
});

test('two-route direct WS/HTTP failure switches to Tokyo and retained socket ack_timeout switches route across offer changes', async (t) => {
  const prevWs = globalThis.WebSocket;
  FakeEventWebSocket.reset();
  globalThis.WebSocket = FakeEventWebSocket;
  t.after(() => {
    globalThis.WebSocket = prevWs;
  });

  let now = Date.UTC(2027, 0, 1);
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => 0);

  // Two-route mode (`['tokyo']`) where direct initially wins.
  const routes = new StreamsRoutes(async (base) => (base === gateway ? 20 : 100));
  t.after(() => routes.reset());

  await routes.configure(gateway, ['tokyo'], now + 3_600_000, new Set(), null);

  // Pre-open WS failure on direct immediately routes next WS to Tokyo while HTTPS keeps direct.
  const directWs = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(directWs.url, 'wss://api.streams-api-x.loro.dev/ds/ws');
  directWs.emitClose(1006);

  const switchedWs = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(switchedWs.url, 'wss://tokyo-streams.lody.ai/ds/ws', '2-route direct pre-open WS failure must switch WS to Tokyo');

  // Direct HTTP 503 switches selected route to Tokyo in 2-route mode too.
  await routes.pathChanged();
  const seenUrls = [];
  await routes.fetch(
    async (url) => {
      seenUrls.push(String(url));
      return seenUrls.length === 1 ? new Response('err', { status: 503 }) : new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  await routes.fetch(
    async (url) => {
      seenUrls.push(String(url));
      return new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.equal(seenUrls.at(-1), `${tokyo}/ds/lody/workspace:meta`, '2-route direct HTTP failure must switch to Tokyo');

  // Retained socket across 3-route -> 2-route downgrade still retires on ack_timeout and switches route.
  const routes3 = new StreamsRoutes(async (base) => (base === tokyo ? 20 : 120));
  t.after(() => routes3.reset());
  await routes3.configure(gateway, ['tokyo', 'gcp'], now + 3_600_000, new Set(), null);
  const retainedTokyo = routes3.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(retainedTokyo.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  retainedTokyo.emitOpen();

  // Downgrade offer to ['tokyo'] only — Tokyo socket is preserved.
  await routes3.configure(gateway, ['tokyo'], now + 3_600_000, new Set(), null);
  assert.equal(retainedTokyo.closed, undefined);

  // Send ACK timeout on the retained socket switches away from Tokyo and returns true to retire socket.
  const observer = retainedTokyo.lodyWriteObserver?.();
  assert.equal(typeof observer, 'function');
  const shouldRetire = observer('ack_timeout');
  assert.equal(shouldRetire, true, 'retained socket ack_timeout after downgrade must retire socket and switch route');
  const afterTimeoutUrls = [];
  await routes3.fetch(
    async (url) => {
      afterTimeoutUrls.push(String(url));
      return new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.deepEqual(afterTimeoutUrls, [`${gateway}/ds/lody/workspace:meta`]);
});

test('safe GET retry Retry-After cools down secondary route and all-routes failure recovers within 60s', async (t) => {
  let now = Date.UTC(2027, 0, 1);
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => 0);

  // Safe GET fails on Tokyo (503) -> retries on GCP -> GCP answers 429 Retry-After: 90 -> cools down GCP too.
  const probed = [];
  const routes = new StreamsRoutes(async (base) => {
    probed.push(base);
    return base === tokyo ? 20 : base === gcp ? 60 : 200;
  });
  t.after(() => routes.reset());

  await routes.configure(gateway, ['tokyo', 'gcp'], now + 3_600_000, new Set(), null);
  const attempts = [];
  const retryRes = await routes.fetch(
    async (url) => {
      attempts.push(String(url));
      if (String(url).startsWith(tokyo)) return new Response('down', { status: 503 });
      return new Response('throttled', { status: 429, headers: { 'Retry-After': '90' } });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.equal(retryRes.status, 429);
  assert.deepEqual(attempts, [`${tokyo}/ds/lody/workspace:meta`, `${gcp}/ds/lody/workspace:meta`]);

  // Next GET skips cooled-down GCP and goes to direct.
  const nextAttempts = [];
  await routes.fetch(
    async (url) => {
      nextAttempts.push(String(url));
      return new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.deepEqual(nextAttempts, [`${gateway}/ds/lody/workspace:meta`]);

  // All routes failing /readyz schedules recovery within 60s (not ~10m).
  let allDown = true;
  let recoveryProbes = 0;
  const routesDown = new StreamsRoutes(async (base) => {
    recoveryProbes++;
    if (allDown) return Infinity;
    return base === tokyo ? 25 : 200;
  });
  t.after(() => routesDown.reset());

  await routesDown.configure(gateway, ['tokyo'], now + 3_600_000, new Set(), null);
  const afterFailCount = recoveryProbes;
  allDown = false;
  now += 60_000;
  await routesDown.refresh();
  assert.ok(recoveryProbes > afterFailCount, 'all-routes-failed race must retry within 60s');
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

  // At +55m, healthy steady-state deferral clamps next to the 60m hard ceiling (not +55m + 7.5m = +62.5m).
  now += 47 * 60_000; // 55m total since lastRaceAt
  await routes.refresh();
  assert.equal(probes, initialProbes, 'still deferred at 55m');

  // At exactly 60m since lastRaceAt, routine re-probe runs immediately without overshooting.
  now += 5 * 60_000; // 60m total
  await routes.refresh();
  assert.ok(probes > initialProbes, 'routine probe must run at the 60m hard quiet ceiling');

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

test('sole reachable Tokyo route still retires socket on ack_timeout and preserves HTTP during pending/stale WS 1006', async (t) => {
  const prevWs = globalThis.WebSocket;
  FakeEventWebSocket.reset();
  globalThis.WebSocket = FakeEventWebSocket;
  t.after(() => {
    globalThis.WebSocket = prevWs;
  });

  let now = Date.UTC(2027, 0, 1);
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => 0);

  // Case 1: Tokyo is the ONLY reachable route (direct and GCP score Infinity).
  // An ack_timeout on the Tokyo socket must still return true to retire the broken socket
  // even while preserveIfNoHealthyAlternate keeps HTTP pinned to Tokyo.
  const routesSole = new StreamsRoutes(async (base) => (base === tokyo ? 25 : Infinity));
  t.after(() => routesSole.reset());

  await routesSole.configure(gateway, ['tokyo', 'gcp'], now + 3_600_000, new Set(), null);
  const soleSocket = routesSole.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(soleSocket.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  soleSocket.emitOpen();

  const observer = soleSocket.lodyWriteObserver?.();
  assert.equal(typeof observer, 'function');
  assert.equal(
    observer('ack_timeout'),
    true,
    'ack_timeout must retire the unhealthy socket even when Tokyo stays selected as the sole reachable route',
  );

  const soleHttp = [];
  await routesSole.fetch(
    async (url) => {
      soleHttp.push(String(url));
      return new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.deepEqual(soleHttp, [`${tokyo}/ds/lody/workspace:meta`]);

  // Case 2: During an in-flight probe (pending) or after scores expire (!fresh) with no
  // confirmed reachable alternate, a post-open WS 1006 disconnect must NOT abort the
  // in-flight probe and must keep HTTP on Tokyo.
  let holdProbe = false;
  let abortedInFlight = false;
  const releases = [];
  const routesPending = new StreamsRoutes(async (base, signal) => {
    if (holdProbe) {
      return await new Promise((resolve) => {
        signal.addEventListener(
          'abort',
          () => {
            abortedInFlight = true;
            resolve(Infinity);
          },
          { once: true },
        );
        releases.push(() => resolve(base === tokyo ? 25 : Infinity));
      });
    }
    return base === tokyo ? 25 : Infinity;
  });
  t.after(() => routesPending.reset());

  await routesPending.configure(gateway, ['tokyo'], now + 4 * 3_600_000, new Set(), null);
  const wsPending = routesPending.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(wsPending.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  wsPending.emitOpen();

  // Pass the 60m quiet ceiling so scores are stale (!fresh) and routine probe starts in flight.
  now += 61 * 60_000;
  holdProbe = true;
  const inFlight = routesPending.refresh();
  assert.ok(inFlight, 'routine probe should be in flight');

  // Post-open WS 1006 while probe is pending and scores are stale.
  wsPending.emitClose(1006);
  assert.equal(abortedInFlight, false, 'WS 1006 must not abort an in-flight probe when no healthy alternate is known');

  // HTTP remains on Tokyo rather than dropping to unreachable direct.
  const pendingHttp = [];
  await routesPending.fetch(
    async (url) => {
      pendingHttp.push(String(url));
      return new Response('ok', { status: 200 });
    },
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );
  assert.deepEqual(pendingHttp, [`${tokyo}/ds/lody/workspace:meta`]);

  // Finish all in-flight probes cleanly.
  for (const release of releases) release();
  await inFlight;
});

test('retained socket after routes.online() rejects stale pre-online writes and observes/retires new writes on ack_timeout', async (t) => {
  const prevWs = globalThis.WebSocket;
  FakeEventWebSocket.reset();
  globalThis.WebSocket = FakeEventWebSocket;
  t.after(() => {
    globalThis.WebSocket = prevWs;
  });

  t.mock.timers.enable({ apis: ['setTimeout'] });
  let now = Date.UTC(2027, 0, 1);
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => 0);

  const routes = new StreamsRoutes(async (base) => (base === tokyo ? 25 : 200));
  t.after(() => routes.reset());

  await routes.configure(gateway, ['tokyo'], now + 3_600_000, new Set(), null);
  const retained = routes.webSocketFactory(`wss://api.streams-api-x.loro.dev/ds/ws`, {
    protocols: ['loro-ds-v1.1'],
  });
  assert.equal(retained.url, 'wss://tokyo-streams.lody.ai/ds/ws');
  retained.emitOpen();

  // Capture a write observer BEFORE routes.online() rotates pathId.
  const staleObserver = retained.lodyWriteObserver?.();
  assert.equal(typeof staleObserver, 'function');

  // Physical network switch via routes.online(): rotates pathId and settles after 400ms.
  routes.online();
  t.mock.timers.tick(400);
  await Promise.resolve();
  await Promise.resolve();

  // Late ack_timeout from the pre-online write must return false and never pollute the new path.
  assert.equal(
    staleObserver('ack_timeout'),
    false,
    'stale pre-online write callback must return false after pathId changes',
  );

  // New write on the same retained socket after routes.online() must obtain a live observer
  // and return true on ack_timeout so the SDK retires the broken socket.
  const freshObserver = retained.lodyWriteObserver?.();
  assert.equal(
    typeof freshObserver,
    'function',
    'lodyWriteObserver() must remain active for new writes after routes.online()',
  );
  assert.equal(
    freshObserver('ack_timeout'),
    true,
    'new-path ack_timeout on retained socket must retire the broken connection',
  );
});

test('watchPath ignores navigator.connection RTT/downlink fluctuations when type is unchanged, preserves Retry-After, and triggers only on real type changes', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let now = Date.UTC(2027, 0, 1);
  t.mock.method(Date, 'now', () => now);
  t.mock.method(Math, 'random', () => 0);

  const target = new EventTarget();
  const connection = Object.assign(new EventTarget(), {
    type: 'wifi',
    rtt: 50,
    downlink: 10,
  });

  // Wire watchPath to a real StreamsRoutes with an active Retry-After cooldown on Tokyo.
  const probed = [];
  const routes = new StreamsRoutes(async (base) => {
    probed.push(base);
    return base === tokyo ? 20 : 200;
  });
  t.after(() => routes.reset());

  await routes.configure(gateway, ['tokyo'], now + 3_600_000, new Set(), null);
  await routes.fetch(
    async () => new Response('throttled', { status: 429, headers: { 'Retry-After': '120' } }),
    new URL(`${gateway}/ds/lody/workspace:meta`),
    `${gateway}/ds/lody/workspace:meta`,
    { method: 'GET' },
  );

  let onlineCalls = 0;
  const origOnline = routes.online.bind(routes);
  routes.online = () => {
    onlineCalls++;
    return origOnline();
  };

  const stop = watchPath(routes, { target, connection });
  t.after(() => stop());

  // RTT / downlink fluctuations with type still 'wifi' must NOT call routes.online() or clear Retry-After.
  connection.rtt = 150;
  connection.downlink = 4;
  connection.dispatchEvent(new Event('change'));
  t.mock.timers.tick(600);
  assert.equal(onlineCalls, 0, 'RTT/downlink change with identical connection.type must be ignored');

  // Tokyo Retry-After cooldown is still intact (fetch still routes to direct, probe skips Tokyo).
  probed.length = 0;
  now += 60_000;
  await routes.refresh();
  assert.equal(probed.includes(tokyo), false, 'Retry-After cooldown must survive connection RTT fluctuations');

  // Switching type from 'wifi' -> 'cellular' triggers exactly one routes.online() after 500ms debounce.
  connection.type = 'cellular';
  connection.dispatchEvent(new Event('change'));
  t.mock.timers.tick(499);
  assert.equal(onlineCalls, 0);
  t.mock.timers.tick(1);
  assert.equal(onlineCalls, 1, 'real type transition wifi -> cellular must trigger routes.online()');

  // Switching to 'none' (offline) must NOT trigger routes.online().
  connection.type = 'none';
  connection.dispatchEvent(new Event('change'));
  t.mock.timers.tick(600);
  assert.equal(onlineCalls, 1, 'transition to type="none" must not trigger routes.online()');

  // Coming back from 'none' -> 'wifi' triggers routes.online() once after 500ms.
  connection.type = 'wifi';
  connection.dispatchEvent(new Event('change'));
  t.mock.timers.tick(500);
  assert.equal(onlineCalls, 2, 'transition none -> wifi must trigger routes.online()');
});
