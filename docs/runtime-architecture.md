# WebView runtime integration

## Accepted decisions

Android uses Compose + Foundation and Material 3 where appropriate. Product UI and semantic design tokens stay separate from platform interactions. iOS and Android implement their own native components.

The initial runtime reuses the browser runtime hosted by a native-owned WebView. Commands/events keep the shared runtime's semantics; business code depends on a Kotlin interface that can later be implemented natively.

## Boundaries in this integration

```text
Compose screens → RuntimeOwner (Application, account/workspace lease)
                          ↓ CloudRuntime: StateFlow / typed events / suspend commands
                 WebViewRuntime coroutine adapter
                          ↓ internal WebViewCloudRuntime backend
                 Android bridge protocol 2 → bundled cloud-runtime → WASM
```

- `runtime/vendor/cloud-runtime`: source snapshot with documented patches. See the origin commit and license in `runtime/vendor/PROVENANCE.json`. There is no import or build dependency on the iOS checkout.
- `runtime/src/dispatch.mjs`: adapter around existing command names, with request/reply correlation and an explicit allowlist. Unknown names, including inherited properties and writes, are refused.
- `runtime/src/main.mjs`: core compatibility entry. Preserves the upstream `webkit.messageHandlers.dataRuntime` message shape through a thin Android shim.
- `runtime/src/network.mjs`: authenticated runtime entry with workspace commands, subscriptions and incremental catalog delivery.
- `runtime/src/debug.mjs`: debug-only compatibility checks and fault injection. Contains real Flock/Loro snapshot round trips and framed updates, not a fake success fixture.
- `CloudRuntime`: platform-independent Kotlin contract with StateFlow status/capabilities/faults, typed events and suspending commands. Callers may use any dispatcher; the WebView facade marshals work to Main. A fake implementation exercises the same contract in JVM tests.
- `RuntimeOwner`: one account/workspace lease per Application. Repeated activation retains the lease; switching or logout cancels its operations and collectors, stops the old backend and fences late events. `use(expectedScope)` rejects stale callers.
- `WebViewCloudRuntime`: WebView creation/destruction, secure origin, bridge validation, generations, request limits and native watchdog.
- `LodyApplication` owns the scoped runtime and observes ProcessLifecycleOwner. Activities only collect status and submit typed commands; recreation and navigation retain the host.

The network runtime feeds typed catalog updates and synchronization confirmations to `CatalogRepository`. It retains the last confirmed snapshot while a revision is in flight. Offline cache writes coalesce complete snapshots independently of WebView delivery. Adding future operations requires extending typed commands/results while retaining the existing JS wire semantics. Arbitrary JavaScript evaluation is never a business API.

## Native ownership and failure semantics

- Exact local document served through WebViewAssetLoader at `https://lody.ai/android-runtime/…`; no remote document load. This preserves the official origin for a later CORS investigation, but does not prove cloud CORS works.
- Network access denied by request interception and CSP (`connect-src 'none'`); no INTERNET permission in this offline app. Missing local resources fail closed.
- Origin-scoped `addWebMessageListener`, main-frame check, owning WebView identity and generation fencing. Unsupported WebView bridge capability fails explicitly.
- Main-thread WebView calls; a native Handler uses monotonic time. Startup deadline 20s; heartbeat deadline 8s; three automatic restarts per rolling 60s, matching Swift RuntimeHealth.
- Background suspends the watchdog, cancels pending requests and retains the WebView. Foreground resets the deadline and resumes. No background service or keepalive.
- Native deadlines are classified: control/heartbeat 5s, queries 30s, diagnostics 15s. At most 32 pending calls, with two slots reserved for control/heartbeat on both sides. Coroutine cancellation removes the native waiter and sends cooperative `$cancel`; it does not roll back side effects.
- Ordinary bridge messages allow 8 MiB UTF-8, with at most two concurrent assemblies, 512 chunks each and 8 Mi UTF-16 units aggregate. Frames carry up to 16,384 UTF-16 units of data and the native host caps each encoded frame at 192 Ki characters. The 5s assembly deadline freezes in the background. Disposal clears assemblies.
- The network runtime negotiates `catalogDeltas`. Ordered frames replace the projects, sessions and metadata tables at base zero. Later updates use `copy` for disjoint ranges of the confirmed revision and `insert` for new rows. An omitted table is unchanged and an empty run list clears a table. Metadata fragments form one JSON object when concatenated. The decoder commits a complete revision on matching `synced` and delivers the typed catalog and confirmation together. A gap requests `requestCatalog` on the same WebView. A partial or unanswered refresh has a 30-second foreground deadline. Disposal releases all staged and confirmed rows.
- Protocol 2 handshake requires the core capability set before READY. The core entry advertises ping, setActive and probeSchema. The network entry also advertises catalogDeltas and requestCatalog. Unknown commands fail explicitly; malformed bridge payloads recover through the bounded native path.
- Stop/replacement cancels pending requests. Old-generation replies cannot complete new calls. Recovery never queues/replays writes.
- Renderer process loss disposes the failed view and uses the same bounded recovery path. The device suite terminates a real renderer, observes recovery and checks the old pending call fails rather than replaying.
- Long-lived credentials stay native. The network runtime accepts short-lived workspace grants and scoped machine proofs.

## Compatibility evidence scope

The device suite exercises bundled production initialization, real WASM snapshots, Zstd, web crypto, streams, abort timeouts, concurrent Unicode messages, a catalog over 8 MiB followed by a single-row edit and deletion, recovery from a missing base, pending-call cancellation/timeouts, background retention, navigation blocking, missing assets and native recovery from a deliberately stalled JS loop.

These checks do **not** validate server CORS, device login, Streams HTTP transport, reconnect cursor behavior, persistence, real catalog/session data, write ordering across durable Android storage, OEM WebViews, or Android 8 minimum-device behavior. Those need separate integration stages and a wider device matrix.

## Dependency audit follow-up

`npm audit` reported GHSA-mrhx-c7xc-m3w5 against the upstream pinned `zod@3.25.76` (high severity; oversized constrained collections can exhaust memory). The published fix is a major version upgrade. This snapshot retains iOS compatibility for the network-disabled probe. Audit/migrate the shared runtime before enabling untrusted cloud payloads; do not blindly run `npm audit fix --force`.

Snapshot update and audit procedures: [runtime-snapshot.md](runtime-snapshot.md). Phase-1 acceptance scope: [phase-1-runtime.md](phase-1-runtime.md).
