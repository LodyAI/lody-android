# Cloud runtime (Android)

Read before changing the WebView runtime, its owner and lifecycle, the `CloudRuntime` contract or the vendored runtime snapshot. These rules bind every caller of the area, not only files in its directory.

- Host the browser cloud runtime in a native-owned WebView. Business code depends on a platform-neutral Kotlin interface; WebView, JSON bridging and watchdog internals remain inside the implementation. Preserve command/event semantics across Swift and Kotlin so a future native runtime can replace the WebView implementation.

- Keep watchdog deadlines outside JavaScript, fence callbacks by runtime generation, bound automatic restarts, suspend deadlines in background, and never replay writes after recovery. `RuntimeHealth` owns a single monotonic-clock state machine (`Idle`, `Active(Starting | Ready | Bootstrapping(streams))`, `Suspended`) with explicit `now` timestamps (no default `0L` sentinel on `suspend`). Cold repo bootstrap (`repo_join` / `bootstrap`) grants a strictly bounded per-stream grace (`BOOTSTRAP_DEADLINE_MS = 90_000L`, never sliding an already-active stream's expiry, shifted across background suspension, and cleared on restart/disposal) so large synchronous WASM `Flock.importFile` imports and initial catalog projection do not trip the 8 s steady-state heartbeat; `"meta"` stays open until `synced` or `SyncFailed`, and WebView frame arrival acknowledges liveness immediately before background JSON decoding (`decodeFrame`). Long-lived credentials stay native; only short-lived Streams grants and scoped machine proofs may enter the runtime. A machine ACK is delivery, not completion. Android leaves `StartParams.nativeRepoStorage` unset/`false` so WebView keeps using Chromium LevelDB IndexedDB, while surfacing strictly sanitized `DiagnosticEvent` `repo_*` and debug-only `runtime_recover` / `runtime_failed` stage/stream-kind/code traces in `ConnectionTrace` (never payloads, tokens, or raw IDs).

- The vendored cloud-runtime source is an unchanged, provenance-tracked snapshot of `../ios/packages/cloud-runtime` ([snapshot rules](../runtime-snapshot.md)). Keep the Roost authoring source and generator in iOS. Snapshot the verified browser module and licenses for Android. Bridge code lives in `runtime/src`; when Android needs a protocol field, add it to the iOS runtime and re-snapshot instead of patching the snapshot at bundle time. Retain dependency licenses and reproducible asset generation.

- `LodyApplication` owns `RuntimeOwner`; pages never create or destroy a runtime. Tie foreground/background to ProcessLifecycleOwner, not Activity callbacks. Every operation supplies its expected account/workspace scope; switching/logout cancels the old lease and observers.

- **Peer Lease invariant.** All WebView Workspace Meta writes, including Android machine rename and removal, use the shared runtime's `stageFlockAppend`. One owner serializes each staging peer's writes and advances its clock strictly, including across uncached settings reads. Pass the cancellation signal when available and recheck account and workspace after waiting. Reuse only after a confirmed append to the same stream. An uncertain result retires the peer. Never copy a peer from the live Flock, persist a lease in the catalog or revive one after a WebView restart. Rust clients leave peer ownership to the repo engine.

- Features depend on the suspend/StateFlow `CloudRuntime` contract. Keep JSON, WebView and callback transport inside the adapter. Debug-only commands and fixture scopes stay under `src/debug`.

- Negotiate protocol/capabilities before READY. Keep native control/query/diagnostic deadlines and bounded chunk assembly; coroutine cancellation removes native waiters and cooperatively aborts JS. Cancellation is not rollback. No replay across recovery or process restart.

- Initialize bundled WASM asynchronously.

- Negotiate incremental catalogs. Bind copy ranges to the confirmed base in one generation and publish only the complete revision at its matching `synced`. Keep staging and rejection inside the serial decoder. A gap requests one baseline. The refresh retains its identity and deadline as frames arrive. Neither an old heartbeat nor a late callback can clear a newer wait. Reject oversized catalogs as a sync failure while keeping the runtime available for later revisions.

- Run JS, JVM owner/protocol tests and Android WebView tests for runtime changes. Snapshot drift checks are part of asset generation; update hashes and provenance only after reviewing an intentional source update. See `docs/runtime-snapshot.md`.

- Native iOS page ownership/reveal fixes do not replace Android's Compose lifecycle or transcript implementation; retain the existing Android session owner boundaries.

- Catalog revisions require healthy synchronized metadata. Pending or failed machine streams keep their last projection and cannot block other machines; their errors are diagnostics. Operations still require their target machine to be ready. The 16 MiB budget applies per bootstrap/catch-up window; old-replica limits fall back to a fresh bootstrap before becoming terminal.

- Catalog and cached-settings recovery use exact decimal byte offsets and snapshot cost estimates. Optional snapshot failures retain usable incremental state. Frame imports yield between 12 ms slices and honor cancellation. Two machine initializations may run at once; metadata and live reads bypass their queue. A 16 ms publication window reads the current scope and merges bursts; machine catalog/provider projection shares one scan.
