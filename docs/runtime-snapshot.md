# Shared runtime source and dependency updates

`runtime/vendor/cloud-runtime` snapshots the pinned iOS submodule's
`packages/cloud-runtime` verbatim. `vendor/PROVENANCE.json` records the base commit and reviewed updates.
`vendor/SHA256.json` records every mirrored file. Each asset build checks the
snapshot for changed, added or missing files and symlinks. The drift test modifies
a disposable copy.

The Session input snapshot shares the WebView receipt reader, operation
fingerprints and synthetic events with iOS. The JVM tests run the vendored
reader over Loro and Roost fixtures and decode the results through the native
runtime protocol. Legacy queue moves reuse the stored timestamp. Unpaused
inputs also keep the original sender’s stored name, so Send and Steer match
the desktop history entry on Roost. Only the test resources contain the
generated scenarios. The Session input update copies the iOS `markDispatch`
function into the Android entry point so the current ledger and machine
are checked in the same serialized write as the dispatch pointer.

The `longSessionWindow` update mirrors iOS tool summaries and the Loro
transcript window. Tool output stays in the document until detail is requested.
When the newest turns fill the 8 MiB window, subsequent updates reuse that
boundary. Android keeps its IndexedDB storage and existing stream recovery.

The Today cross-day snapshot adds the `moveAcross` command and its optional
second page result. Both hosts consume the same outline and linked undo;
the provenance entry `todayCrossDay` records the source revision.

For Roost, snapshot the generated `src/runtime/upstream-roost.js` and the runtime
licenses. Keep `vendor/upstream-roost/` and `scripts/build-upstream-roost.mjs` in
the iOS package, where the iOS asset build verifies the generated module.

The `metaPeerLease` entry records the iOS source hashes for the shared Meta writer.
Android machine edits open a fresh settings replica for each write. The runtime
binds its client to the same account, gateway, bucket and stream as the catalog
writer so both use one queue, including conversation creation. The peer and
clock stay in memory. Losing an acknowledgement, observing a missing stream,
evicting an idle queue or restarting the WebView makes the next write use a
new peer. This does not remove existing peers from stored snapshots.

The `incrementalCatalog` entry mirrors the companion iOS publisher, channel,
contract and catalog-specific changes to the runtime entry and generated schema.
Android consumes the same copy ranges and literal rows in its serial decoder.

For an intentional update:

1. Select and record a reviewed upstream commit. Export `packages/cloud-runtime` from the iOS submodule into a temporary directory using `git -C apps/mobile/ios archive <commit> packages/cloud-runtime` and omit the Roost authoring paths above and their E2EE counterparts (`vendor/upstream-e2ee/`, `scripts/build-upstream-e2ee.mjs`, `scripts/sync-upstream-e2ee.mjs`).
2. Compare that export against the current snapshot. Review protocol changes, licensing and browser dependencies. Preserve Android adaptation in `runtime/src`, outside the snapshot.
3. Replace the snapshot only after reviewing the diff; update PROVENANCE and SHA256 together. Generate hashes with the exported `hashes()` function in `runtime/snapshot.mjs`, directed at the reviewed source directory. No build regenerates the manifest automatically.
4. Run snapshot verification, `npm ci`, JS tests, asset build, JVM and Android bridge tests. Update `runtime/contract/fixtures.json` only for an intentional contract change. Capture actual WebView/WASM results and verify release assets contain no diagnostics.

Roost 0.5.0 sessions sync bidirectionally over Loro Streams on
`{workspaceId}:sh:{sessionId}` in bucket `lody`, reusing the workspace Streams
grant and pooled workspace WebSocket connection (`workspaceSocketPoolKey`) with
no `historyToken` broker or `lody-rh` bucket. The session envelope carries
`historySync` (`source: 'streams'`, `phase`, optional `httpStatus`, and
`writeBlocked`) and `historyAnchorId` for reopening paged transcripts. The
conversation connection overlay matches iOS `ChatOverlay` (hidden while live or
within the 4 s grace window, `Connecting` / live status thereafter), while
`historySync` remains parsed on `SessionSnapshot` and write-blocked refusals
surface on send without interrupting reads.

The Status view runtime (lody-ios `status-view-runtime`, see PROVENANCE `statusView`)
vendors the shared Lody layout, planner and golden vectors under
`src/protocol/lody-shared`; `runtime/test/status-view.test.mjs` runs every vector against
those copies. `runtime/contract/fixtures.json` `catalogStatusView` is the snapshot's
synthetic `catalog-status-view.json`, the Kotlin golden catalog; a test keeps them equal.
The desktop-parity refresh (PROVENANCE `statusViewDesktopParity`: lody-ios `36f4b8b2` and
`1de65de0`, Lody `266d50695`) nests rows by the shared `resolveStatusViewParentRowId`
(`parentConversationId`, an explicit `null` detaching, else the opener), publishes the result
as `statusView.parents` for native families and sub-conversation counts, marks
seven-day-quiet rows `idle` without settling them, and adds `setParentConversation`
(bridged as `setParentConversation(sessionId, parentConversationId)`; Kotlin
`StatusViewCommand.SetParent`), validated like desktop `validateSetParentConversation`.
The `statusViewFollowsParent` refresh (lody-ios#499) places a sub-conversation where its parent is, unless
either is settled: rows carry `followsParent` and `placeholderParentId`, absent from older runtimes and caches.
Since the desktop-parity refresh the snapshot also presents `message_quote` spans in history and accepts
`quotes` on sends; Android keeps its own quote adapter in `runtime/src` and strips `quotes`
before the shared send, so quotes are written once. Android's send hook (`runtime/src/network.mjs`) also does what the shared `sendTurn` handler adds
around `sendTurn`: `/shortcut:<slug>` tokens expand before references, and a conversation's first
turn selects the workspace's default MCP servers (`sessionMcpSelection`, with a Streams grant asked
of native through `contractBridge.requestGrant`); later turns keep their persisted selection. The catalog-budget harness extracts
`watch` / `publish` from `src/runtime/index.ts`, so it supplies their module constants and
Status view inputs explicitly.

Every WebView document (`runtime/src/{main,debug,network}.mjs`) first imports the vendored
`src/runtime/platform-fallbacks.ts` (`AbortSignal.any`, Chrome 116; `URL.canParse`, Chrome 120),
then Android's own `AbortSignal.timeout` fallback (`runtime/src/abort-signal-timeout.mjs`,
Chrome 103; iOS needs none). The bundles target Chrome 100. Each fallback installs only where
the API is missing; the individual fallback modules only export, so a document must import
`platform-fallbacks.ts`, not them. `runtime/test/network-document.test.mjs` bundles the network
document with all three deleted, reads through its guarded fetch and checks `URL.canParse`.

The current runtime pins Flock 0.6.1, Loro 1.21.2, `loro-repo` 0.29.2, Streams Client
0.17.1 and Streams CRDT 0.26.2 (upgraded from Loro 1.19.1 in the `c10c58a5` snapshot,
[lody-ios#250](https://github.com/LodyAI/lody-ios/pull/250)). npm overrides keep
`@loro-dev/flock-wasm`, `loro-crdt`, `@loro-dev/streams-client` and `@loro-dev/streams-crdt` single-copy across
transitive dependencies, and esbuild aliases bare `@loro-dev/flock-wasm` imports (used by
`loro-repo`) to `@loro-dev/flock-wasm/base64` so all Flock usage initializes asynchronously
from inlined WASM without Node built-ins. After a 401/403 the client resends only when its
auth callback returns a different token; the catalog invalidates the cached grant and
retries from its cursor (while suspension and 429 rate-limit backoff retain the cached grant).
Control requests and durable uploads each retain a 15-second budget, with
`uploadTimeoutMs` set explicitly because SDK 0.12+ defaults uploads to 60 seconds.
The full iOS snapshot also carries Loro transcript windowing and explicit pending-input
reconciliation; it does not replay history appends during recovery.

Android bundles Loro through `runtime/src/loro-wasm.mjs`: both `loro-crdt` and
`loro-crdt/base64` resolve to the official `loro-crdt/web` entry, with its WASM bytes
inlined by esbuild and initialized asynchronously before dependent modules run.
This avoids the base64 entry's synchronous `new WebAssembly.Module`, which Android
WebView can reject above 4 KiB on its main thread, including on supported devices.
Flock's base64 entry already initializes asynchronously. No network fetch, vendor
patch, dependency change or WebView upgrade is required. The real WebView suite
checks production document readiness and actual Flock/Loro snapshot round trips.

The production lockfile remains pinned. Phase 1 reported Zod advisory **GHSA-mrhx-c7xc-m3w5** against 3.25.76. Phase 2 pins **4.6.7** and verifies real shared schemas: accepted identities, strict extra-field rejection, shortcut variants, share object validation, and oversized constrained collections failing before per-item error allocation. The oversized-input test failed on v3 and passes on the patched version. `npm audit --omit=dev` reports zero known vulnerabilities for this lockfile. No source snapshot changes or v3 compatibility shim were needed.

The Roost 0.4.0 update in `PROVENANCE.json` records the upstream bidirectional
replica packaged in `src/runtime/upstream-roost.js` (`@loro-dev/roost@0.4.0`).
The `roost050UnsignedOwners` entry upgrades that module to `@loro-dev/roost@0.5.0`,
which reads wire v1 and v2 and writes v2. The stored device seed only derives the
public owner ID. Roost 0.4.0 skipped v2 frames while advancing its cursor, so a
stream with older progress is read once more from its start.
With Developer Mode and the Roost History beta preference enabled, new
conversations and Tabs use Roost on compatible owners (`sessionHistory >= 5`)
and Loro on other owners. Session metadata stores the choice.

Roost sessions tail-join the latest window on `lody/{workspaceId}:sh:{sessionId}`
via the shared workspace Streams grant and page older turns backward by cursor
(`loadOlderSession`), restoring to `historyAnchorId` across reconnects. User
messages, permission answers, and proposal notice outcomes write directly to
`:sh:` (refusing v4 daemons with `roost_input_unsupported` before writing, and
surfacing HTTP `403` `space_read_only` as `workspace_read_only` with
`historySync.writeBlocked` while keeping reads live). Loro `:s:` carries only
the control document, `humanInputReceipts`, and the FIFO message queue (`mq`).
Native `SessionOutbox` owns optimistic sends and `RetryPendingInput`
reconciliation; sign-out clears WebView storage (`WebStorage.deleteAllData()`)
including IndexedDB and the `localStorage` Ed25519 device identity seed.

Roost reports a live session after the control stream and the active history
reader are ready. An access refusal clears history readiness and stops retries
for that binding. The composer takes command readiness from the runtime
projection. A readable Roost window and a caught-up control stream allow Stop,
Steer and permission answers while the history subscription reconnects. Send
also needs the history metadata.

References: https://github.com/advisories/GHSA-mrhx-c7xc-m3w5 and https://zod.dev/v4/changelog. Audit evidence is retained separately for each phase.

Bridge protocol 2 adds an explicit command capability handshake, `$cancel`, native command deadlines, and ordered message chunks. It wraps the original JS runtime; it does not change the upstream cloud protocol. Fixtures use synthetic catalog data matching the vendored event shapes, not captured user data. The offline document exposes `ping`, `setActive`, and `probeSchema`. The network document additionally advertises `connect`, `grant`, `watchSession`, `closeSession`, `creationOptions`, `createSession`, `sendText`, used through the native scoped runtime. Session reads reuse the upstream Loro projection and emit typed text messages to Compose. Both network gates restrict reads and the creation/dispatch writes described below to the current workspace; returning to the list stops the session subscription.

The snapshot carries every catalog field Android reads (session owner, `machineOs`, git
state, PR merge state), the 16 MiB per-window catalog input budget and per-config
creation capabilities, so no bundle-time source adapters remain. A later difference
belongs in the next re-snapshot, not in a patch over the snapshot. `catalog-budget.test.mjs`
still runs the bundled watcher against a synthetic transport to pin the budget.

The snapshot at `7f742986` gates the composer's prompt shortcuts by their saved project,
computer and agent scope (as web) instead of dropping every scoped or referencing one,
answers `cmd` mention reads from the runtime's last shortcut listing while reading a fresh
one, and reports a listing with an unreadable or pending owner index as incomplete rather
than empty. The `promptShortcuts` list action (Settings and `shortcutBody`) lists what is
readable; send-time `/shortcut:` expansion keeps the strict listing.

The Today daily outline notes update (`PROVENANCE.json` `todayDailyNotes`, mirrored from
iOS `20b304ec`) vendors `src/contract/today.ts`, `src/runtime/today.ts`,
`src/runtime/handlers/today.ts`, `src/runtime/live-read.ts`, and
`src/protocol/lody-shared/{ids,session-link-schemes,today-outline,today-types}.*`, plus
`markSessionUnread`. Both network gates (`runtime/src/read-access.mjs` and
`cloud/StreamAccess.kt`) permit workspace-scoped `{workspace}:td:{encodedUserId}:{YYYY-MM-DD}`
streams for reads and writes (blocking `DELETE`, `/bootstrap` writes, and cross-workspace
paths), while Android keeps its bridge adapter in `runtime/src/today-commands.mjs` and its
plaintext-only generation-fenced offline snapshot cache in `today/TodaySnapshotCache.kt`.

The snapshot at `6308c98c` adds `androidEmulatorControl`: the signed `android-emulator/control`
lifecycle call (list/start/status/stop, with `quality` sent only to hosts advertising
`androidEmulatorQuality`), whose viewer URL arrives encrypted to a per-request key exactly as
`iosSimulatorControl`'s does. The catalog adds `machineEmulators` (any OS whose CLI advertises
`androidEmulator`) and each session's `androidEmulatorPreviewRequestId`. It also carries main's
mention-expansion wording.

The snapshot at `44771001` makes `listDir` (Project files) list the conversation's own
folder, its worktree when it has one, through the machine's `file/list-dir` (capability
`sessionDirectoryListing`), so the list matches what `readFile` opens. Machines without the
capability, and encrypted workspaces whose machines answer `unsupported_protocol`, keep the
local-project listing.

The snapshot at `2d1971eb` projects Agent Role and schedule proposal notices (`proposal`) and
agent file `mimeType` into the transcript, and adds `decideProposal`: Save writes the Role through
the Agent Roles settings path, Create saves the schedule under the proposal id, and both record the
outcome in the notice. An unconfirmed upload keeps the proposal undecided for an explicit retry.

The snapshot at `76340385` adds each Project group conversation's members to the catalog
(`projectRun`: placement order, branch, diff, publish state and the current PR per repository,
for the group context capsule) and the group's `ownerUserId` to `projectGroups` (Settings ›
Projects).

The snapshot at `041760cf` adds catalog `Project.repositories` for multi-repository projects
(their `projectRun` GitHub members), which the conversation uses to open its members' PR links
in the native PR panel. It also carries the runtime's prompt shortcut caches (access directory
for 30 s, grants, bodies; forgotten when the account or workspace changes): Settings lists with
`fresh`, while the composer's `shortcutBody` may use the recent directory. The unused
`publishedShares` call is gone.

The `scheduleOfflineTargets` update mirrors only the schedule-target files: `creationOptions`
accepts `includeOffline`, which skips the online filter for schedule targets (new chats keep
online-only agents), and `schedules` derives `ownedMachineIds` and clocks from workspace
metadata as well as synced machine streams. The transcript windowing hunks in `project.ts` and
`session.ts` remain outside the snapshot.

Workspace and file diff reads accept the machine's `branch` / `uncommitted`
comparison (`scope`); omitting it keeps the machine default. The vendored
contract carries `DiffScope` and the optional field on both parameter objects.
Mirrored from iOS `a4960c9`; the snapshot keeps its existing composer
context-usage mirror, and that iOS commit's preview contract additions stay out.

## Catalog read recovery

Both the catalog and session client retain `uploadTimeoutMs: 15000`.

Catalog transport, authorization and rate-limit failures retry from the last
successfully imported offset and cursor, retaining the verified in-memory Flock.
The watcher reports failure and stays unhealthy until an `upToDate` response;
partial catch-up cannot publish a synchronized catalog. An explicit Android
`runtime_suspended` abort retains the grant; actual transport/auth failures
invalidate it before retrying. Malformed responses, invalid cursors and corrupt
imports still take the bootstrap recovery path. The current catch-up window budget
survives read retries and resets at `upToDate`. A limit while catching up an old
replica falls back to a fresh bootstrap; only a fresh bootstrap exceeding the
16 MiB / 100-page budget is terminal. Healthy metadata publishes independently
of machine streams, retaining their last synchronized projections. Machine
failures emit diagnostics and disable only that target; metadata failures retain
workspace `syncError` semantics. Owner cancellation
ends retries without publishing late results. Writes are never replayed.

## Android text creation

`create-commands.mjs` exposes creation options, `createSession` and `sendText` using native scope identity. Presence is read through the grant origin; the UI offers online agents and wakeable cloud agents. `createSession` validates the selection and writes only the session; the native outbox then sends its first turn through `sendText`, which bootstraps the session replica and sends in order, retaining IDs and never retrying writes. Before the write, a selection the live options or Roles refuse, or a failed read of them, reports `rejected`; after it, only a channel refusal made before the handler runs (`invalid_params`, `unsupported_method`) is `rejected`, and every other failure is `unknown`. Like iOS `WorkspaceBilling`, `ReadOnlyCloudRuntime` reads the workspace plan projection (`billing:getWorkspaceBillingEntitlement` → `{effectivePlanTier, checkoutPending}`, cached for a minute after a successful read) through its `BillingProvider` before `createSession`, `sendText` and an edit's send, and the adapter passes it as `billingEntitlement` to upstream `createSession`, `sendTurn` and `editSession`, which apply the free-plan 200-session quota and checkout-pending checks. A failed read sends `null`, the runtime's fail-open policy. A create refusal's `reason` is returned with `rejected`. `createTab` carries the same entitlement (a Tab is a session, so the 200-session quota applies as on Web); its refusal reason reaches the conversation's snackbar. The snapshot's creation carries the public local-project `useWorktree` field. `CreateSessionParams` names it explicitly: the channel parses request payloads with the method schema, which strips a field the schema does not list, so an unlisted `useWorktree` never reaches the handler that writes `project.useWorktree`. Native and JavaScript network gates permit only the exact workspace stream kinds needed for persistence and dispatch. An accepted Machine RPC is not task completion.

Creation keeps cached choices visible until presence is known. The open creation
page refreshes from catalog/presence events, not a timer. Selecting an online provider revalidates its cached capabilities with `machine/acp-capabilities-refresh` through the
existing machine RPC transport, coalesced per provider/runtime; failed probes may retry on a later selection after a 30-second cooldown. Discovery is bounded
and serialized per machine. Its progress frames are not final replies; validated
final capabilities are held in a workspace/config-scoped display overlay and
passed through the normal capability projection. These capabilities are synchronized from the shared iOS runtime snapshot.

Creation reads healthy machine replicas independently: another machine's failed
sync does not block its agents or session creation. `creationOptionsChanged`
wakes both native pickers even before the whole catalog can report synced.
Matching `acpModelCapability` source versions supply per-model effort/Fast
controls; mismatched declarations never overwrite current capabilities. Below
them, each model's own option list recorded by a desktop or mobile model refresh
(`acpModelConfigOptions` pointers to shared `acpModelConfigOptionsShape` lists)
supplies that model's effort ladder and Fast toggle; `modelReasoningEfforts`
still wins over a record, and an unrecorded model keeps the snapshot.

Settings › Agents refreshes a provider (row menu or the editor's Refresh models
and modes) through `agentProviderProbe` with `readModelOptions`. The runtime sends
the field only to machines advertising `acpModelOptionsRead`, waits up to twenty
minutes, and emits `agentProviderRefreshProgress` naming each model. Save and test
remains the quick probe.

Agent discovery merges live `agent-*` repo metadata with machine Flock configs,
matching the daemon. Machine configs win by machine/config identity; deleted
metadata and agents outside readable healthy machines are excluded. Only display
fields reach native UI, never launch environments or credentials.

## Schedules

`schedule-commands.mjs` bridges the shared `schedules`, `scheduleDetail` and `scheduleCommand` calls with the native workspace identity. The dispatcher reduces thrown errors to one code, so schedule failures return in-band as `{error}`: the runtime's schedule codes pass through for localized copy, and any other write failure is `schedule_write_unknown`, because the write may have landed. Writes carry the caller's idempotency `requestId` and are never retried. Native waits up to 50 s for `schedules` and `scheduleDetail`, longer than the runtime's 40 s read budget, so the runtime's own outcome always arrives first. Both network gates allow `<workspace>:sr` (the Flock registry) and `<workspace>:schedule:<id>` (one schedule's Loro document) to be created, read and appended; deletes stay denied. The handler depends on `loro-mirror` 2.3.2, which shares the asynchronous Loro wrapper. It ships no license text, only `"license": "MIT"` in its package.json, so `build.mjs` accepts that declaration for this one reviewed package and records it in the license inventory.

## Operation receipts

The snapshot projects `operation_progress`, `operation_completion`, and
`operation_completion_batch` history items into `ItemSummary.operation` cards
and notices. Native `OperationEvents` consumes this display contract without
reinterpreting the durable receipt. Creation progress owns successful targets;
failure, cancellation, partial results and uncertain batch delivery remain visible.
The source commit is retained at `refs/heads/snapshot/mobile-operation-runtime`.
Its whole-package delta changes only `src/models/session.ts`,
`src/runtime/project.ts`, and `src/runtime/operation-presentation.ts`; dependency
versions and license files are unchanged. Android's bundled projection test uses
synthetic Loro history through `projectSession`, including reply text and a batch
with suppressed success plus an error.

## Agent settings

The current snapshot adds canonical provider list/save/delete/setup operations,
write-only advanced configuration, encrypted ACP authentication, binary operations,
Pi extension discovery, quota refresh and target invalidation events. Android keeps
its adapter and identity fencing outside the snapshot. Auth consent precedes opening
URLs; final method menus start a fresh flow, while resumable interactions retain their
flow. Native deadlines exceed the canonical 135-second probe, 60-second auth and
350-second operation limits. Provider setup remains daemon-owned until published.

MCP session selection remains supported. The upstream delta removes the unused
`memorySettings` contract and its two implementation files; Android has no consumer. Dependencies and license files are unchanged.

## Settings caching and Agent Roles

The snapshot at `eff22abf` lets settings list reads keep an incremental per-runtime
stream cache (cleared on account or workspace change; callers get private copies, and
writes and turn-time Role reads still bootstrap fresh), lists `agentProviders` from the synced workspace
replicas with online and own computers first, loads prompt-shortcut indexes in
parallel, accepts a Role `emoji` on save and removes the project-history action.
`role-commands.mjs` bridges `agentRoleSettings` (list / save / delete) with the native
identity and a closed error vocabulary; both network gates permit read, create and
append of `<workspace>:wf:workspace` only. Prompt shortcuts (`0f4e373f`, `lody-ios` #115):
`shortcut-commands.mjs` bridges `shortcutSettings` (list / read / save / delete) without
`visibility`, updating shortcut body documents in place (`<workspace>:shortcut:<id>`) and
indexing them in `<workspace>:shortcut-index` using the cached workspace Loro Streams token;
both network gates permit read, create and append of `<workspace>:shortcut-index` and
`<workspace>:shortcut:<id>`, with Phase 2 legacy `shortcut-index:*` / `shortcut-body:*`
fallback and `shortcutCloud` host bridge removed.

## Previews

The `directWebPreview` snapshot uses workspace RPC directly for web previews on
`previewControl` v2 computers. Legacy computers, device control and stopping the
server still require signed requests.

The bridge forwards `sessionPreview`, `iosSimulatorControl` and `androidEmulatorControl` to the
snapshot unchanged, with the verified identity, and answers the runtime's `shareRequest`
`previewToken` host call through the native machine-proof broker
(`machineToken` event, `machineTokenReply`). The network gates need no new streams: the preview calls
use the existing machine RPC request and response streams. See [Remote previews](rules/previews.md).



Catalog catch-up and cached settings now use exact decimal offset arithmetic and
the last snapshot byte size to prefer a newer snapshot only when it is estimated
to cost less. HEAD failures retain incremental recovery; the old replica remains
usable until a replacement is complete and within budget. Frame imports yield
macrotasks between 12 ms slices; individual JSON/Wasm calls remain atomic.
Two machine initialization slots leave metadata and live reads independent.
Publication coalesces bursts over 16 ms using the current scope, and catalog and
provider projections share one machine scan.

The trusted NetworkRuntime permits only the validated grant HTTPS origin, its matching
WSS origin, and any validated `shardHostSuffix` traffic-class shard origins
(`control-{a,b,c}`, `write-{a,b,c,d}`, `api-{a,b}`, `presence`) for `/ds/lody/` requests.
When the grant offers the `tokyo` or `gcp` route, it also permits that route's fixed origin
(`tokyo-streams.lody.ai`, `streams-api.loro.dev`; `ROUTE_ORIGINS` in `StreamAccess.kt`).
Routes apply only when the grant origin matches the official Streams gateway (`StreamAccess.offeredRoutes`).
While one applies, native interception also admits a credential-free `GET /readyz` on the
grant and route origins (`allowsHealth`).
The offline runtime keeps `connect-src none`. The mirrored iOS DataRuntime template
permits `https:` and `wss:` while retaining its other CSP directives.

The snapshot at `c10c58a5` ([lody-ios#250](https://github.com/LodyAI/lody-ios/pull/250))
adds workspace-scoped `LoroRepo` persistence (IndexedDB-backed doc & cursor cache with
graceful HTTP fallback when IndexedDB is unavailable), pooled Streams WebSocket transport
(`live-read.ts`), transient `error` grace window handling, and large-workspace `:meta`
`Flock.scan()` coalescing/caching (`projectMeta`, `patchMetaSession`, `stageFlockAppend`,
`markSessionRead` single-session patch). The Streams WebSocket transport is built in only
when the shared backend config sets `LODY_LORO_STREAMS_WS_ENABLED`
(`LODY_MOBILE_STREAMS_WS`, `BuildConfig.STREAMS_WEBSOCKET`); otherwise the network
document keeps `WebSocket` undefined and every request stays on HTTP. When on, caught-up
catalog and session reads, Machine RPC replies, read-only workspace presence and prompt
suggestions, and appends
(once the pooled socket is ready) use one `loro-ds-v1` socket, and `read-access.mjs`
installs the only `WebSocket`: it accepts only `wss://<grant origin>/ds/ws` (when an offered
route is selected, `routes.webSocketFactory` opens it on that route's origin), opens nothing while the runtime is inactive, closes its sockets on suspension and scope changes,
and decodes every client frame. Each frame passes exactly when its HTTP equivalent would:
JOIN = GET, APPEND = POST (by stream or by its JOIN alias), `createIfNotFound` = PUT. The
ephemeral JOINs of this workspace's `:meta` `presence` and `prompt-suggestions` channels are
the only ephemeral frames; EPH_PUB, HTTP `?ephemeral=` writes, and every other frame are denied. The fetch gate and native interception also
admit the credential-free `GET <grant origin>/ds/ws` probe; the native gate also admits it on
the route origins the grant offers (`ROUTE_ORIGINS` in `StreamAccess.kt`), through which
`routes.webSocketFactory` may open the socket. `catalog-budget.test.mjs` runs
the real watcher, tail reader, Streams SDK, LoroRepo watcher path and gate against a
synthetic `loro-ds-v1.1` server, and `read-access.test.mjs` runs both vendored `:meta`
ephemeral watchers (`machine-presence.ts` and `prompt-suggestions.ts`, built over the shared
`ephemeral-channel.ts`) and the shard origin allowlist through the gate.

The snapshot at `9f9483cc` ([lody-ios#123](https://github.com/LodyAI/lody-ios/pull/123)) sends
`readFile`, `fileDiff` and `turnDiff` for a path under a Project group member used in place
(`additional` / `link`) with that member's `rootId` and a member-relative path, as web
`toSessionFileRequestPath` does, so such conversation links no longer read the main root and
report the file outside the project.

The snapshot at `84e41933` ([lody-ios#124](https://github.com/LodyAI/lody-ios/pull/124)) carries a tool call's `activityKind` (`context_compaction` /
`codex_retry`, web `isProcessStatusToolCall`) in its transcript summary, so the conversation
shows context compaction as its own status row instead of an ordinary tool step.

The snapshot at `122a6753` ([lody-ios#189](https://github.com/LodyAI/lody-ios/pull/189)) mirrors the iOS mention-expansion and catalog live-update
readiness fix: caught-up live updates reset the 12 ms import slice after idle reads and update
catalog projections before clearing `unhealthy`, `mentionCatalog` waits up to 3 s for active
error-free stream catch-ups while failing immediately on transport errors, newly created sessions
fall back to live `meta` Flock rows before catalog flush, and `$` expansion skips code spans/fences
and numeric dollar prose.

The snapshot at `1a492f38` ([lody-ios#194](https://github.com/LodyAI/lody-ios/pull/194)) updates `agentRoles` to check only `meta` health (passing healthy-filtered `machineReplicas`, matching `agentProviders`), reuses the live caught-up `workspaceReplica` for `list` reads (waking `refreshWorkspace` when a missing stream is discovered or created and merging accepted writes into the synced replica), and emits `agentRolesChanged` from the workspace stream watcher whenever `agentRole` rows change. Dependencies and licenses are unchanged.

The `scheduleBoundLiveStatus` update at `0cc258db` ([lody-ios#208](https://github.com/LodyAI/lody-ios/pull/208)) mirrors the manual schedule Run now pre-check from `apps/mobile/ios/packages/cloud-runtime`: derives `scheduleOwnSessionId` (RFC 9562 UUIDv8) so created/active `own_session` schedules populate `destinationSessionId` alongside `existing_session`, exposes live session presence from `watchMachinePresence`, and adds the workspace-scoped `sessionLiveStatus` read (`presence` → fresh pending dispatch pointer → daemon `session/live-status` RPC → post-await local re-read). Dependencies and licenses are unchanged.

The `sendOutboxRecovery` update at `308d1b7e` ([lody-ios#213](https://github.com/LodyAI/lody-ios/pull/213)) selectively mirrors the Loro/Roost send & pending-input recovery fixes from `apps/mobile/ios/packages/cloud-runtime` (keeping `#191`/`#192` Streams SDK 0.16 and `loro-ds-v1` WebSocket transport outside this snapshot): Loro history and `mq` writes stage on a forked `LoroDoc` and import into the live replica only after `append` succeeds (tracking ambiguous IDs separately to preserve `turn_already_exists` without local ghost messages); durable handoff confirms `sendTurn` (`state: 'accepted'`, `rpcAccepted: false`) once `:s:<id>` and `:meta.latestUserMsgId` land even when transient `session/dispatch-turn` RPC times out; `markDispatch` republishes the local `meta` catalog immediately; `recoverLoroInput` splits sync/RPC budgets, catches up incrementally before falling back to bootstrap, repairs `:meta.latestUserMsgId` with Web's newer-pointer guard, and returns deterministic `RetryPendingInputResult` states (`pending`, `accepted`, `queued`, `settled`, `not_saved`, `terminal`) covering `mq`, `missingHistoryUserMsgIds` tombstones, and Roost `inputAcceptance.lookup`; and `sendTurn` / `retryPendingInput` align outer Bridge timeouts (90 s / 60 s) with inner abort signals. Dependencies and licenses are unchanged.

The `agentRolesMetaCatchUp` update at `7c653fb1` ([lody-ios#214](https://github.com/LodyAI/lody-ios/pull/214)) mirrors `src/runtime/handlers/settings.ts` so read-only `agentRoles` (`action === 'list'`) waits up to 3 s for an active error-free `state.catchingUp.get('meta')` slice before checking `replicaScope`, while offline/failed streams and Role writes still fail immediately. Dependencies and licenses are unchanged.

The `agentRolesMachineCatchUp` update at `2367ff5e` ([lody-ios#222](https://github.com/LodyAI/lody-ios/pull/222)) selectively mirrors `src/runtime/index.ts` and `src/runtime/handlers/settings.ts` so initial error-free machine stream bootstraps register in `state.catchingUp` without marking `unhealthy` and read-only `agentRoles` (`action === 'list'`) waits up to 3 s for active error-free machine bootstraps and catch-ups before classifying target availability, preventing transient `machineUnavailable` results and cache poisoning. Dependencies and licenses are unchanged.

The `composerMcpSelection` update at `de25ecc0` ([lody-ios#223](https://github.com/LodyAI/lody-ios/pull/223)) adds `mcpCatalog`, `mcpCatalogChanged`, `composer.mcpServerIds` projection, explicit `mcpServerIds` on `sendTurn`, and `projectMcpDefault` fallback in `sessionMcpSelection`. Dependencies and licenses are unchanged.

The `sessionComposerRunConfigSync` update at `34cfc577` ([lody-ios#224](https://github.com/LodyAI/lody-ios/pull/224)) mirrors `src/protocol/session-composer.ts`, `src/protocol/capability.ts`, `src/models/session.ts`, `src/runtime/project.ts` and `src/runtime/session.ts` from `apps/mobile/ios/packages/cloud-runtime`: `projectSession` and `sendTurn` resolve the composer baseline across queued turns (`mq`), pending Roost inputs, landed user turns (with sticky `agentRoleId` and `mcpServerIds`) and causally-fenced `SessionDoc.acpRuntimeConfig`, emit `composerTurnKey` for turn-level local-edit fencing, and align `permissionModeFor` defaults with Web. Dependencies and licenses are unchanged.

The `messageQueueManagement` update at `063edfc7` ([lody-ios#228](https://github.com/LodyAI/lody-ios/pull/228)) selectively mirrors `src/models/session.ts`, `src/contract/sessions.ts`, `src/contract/methods.ts`, `src/runtime/project.ts`, `src/runtime/session.ts` and `src/runtime/handlers/sessions.ts` from `apps/mobile/ios/packages/cloud-runtime` (keeping `#191`/`#192` WebSocket transport outside this snapshot): `projectSession` emits `queuedMessages` with Loro `$cid` identity, `editText`, quotes, kept attachments (`editId`), pause/edit-lease state and frozen `runConfig`; `manageMessageQueue` supports `remove`, `$cid`-preserving `reorder`, 5-minute edit-lease `lock`/`unlock`, composer `save` (with mention/shortcut/quote expansion and frozen Role preservation when config is unchanged) and `send` (explicit Loro/Roost promotion for idle/paused rows); and `controlTurn` (`action: 'steer'`) matches by `cid` or `userTurnId` and supports steering paused rows. Dependencies and licenses are unchanged.

The `outboxAutoReconciliation` update at `7604de0b` ([lody-ios#229](https://github.com/LodyAI/lody-ios/pull/229)) selectively mirrors `src/runtime/index.ts` and `src/runtime/session.ts` from `apps/mobile/ios/packages/cloud-runtime`: `watch` resumes pending Roost `acceptedInputs` whenever the `meta` Flock replica is replaced or recovers from an unhealthy/failed read, and `recoverRoostInput` repairs missing `:meta.latestUserMsgId` with a newer-pointer guard on owners without `dispatchesInput`. Dependencies and licenses are unchanged.

The `creationOptionsCatchUp` update at `d1c9b7a9` ([lody-ios#241](https://github.com/LodyAI/lody-ios/pull/241)) selectively mirrors `src/runtime/index.ts`, `src/runtime/handlers/projects.ts` and `src/runtime/handlers/settings.ts` from `apps/mobile/ios/packages/cloud-runtime` (keeping Streams WebSocket outside this snapshot): `watch` tracks initial error-free `meta` and machine stream bootstraps in `state.catchingUp` without marking `unhealthy`, and `creationOptions` (plus `agentRoles` list during initial `meta` bootstrap) waits up to 3 s for active error-free `meta` and relevant machine catch-ups/bootstraps while failing or skipping immediately on offline/errored streams. Dependencies and licenses are unchanged.

The `loroLocalSessionReads` update at `953eeb47` ([lody-ios#249](https://github.com/LodyAI/lody-ios/pull/249)) selectively mirrors `src/runtime/loro-history.ts`, `src/runtime/execution.ts`, `src/runtime/project.ts`, `src/runtime/session.ts` and `src/runtime/handlers/sessions.ts` from `apps/mobile/ios/packages/cloud-runtime` (keeping Streams WebSocket out of `session.ts`): replaces hot-path full `history.toJSON()` and `doc.toJSON()` calls on Loro sessions with `LoroHistoryIndex` and container-versioned projection caches, yields macrotasks between 12 ms slices during multi-frame session imports, stages local Loro writes via shallow snapshots, and frees evicted/stopped `LoroDoc` instances via ref-counted holds once in-flight work settles. Android's `runtime/src/message-quotes.mjs` also reads quoted user turns directly by ID from the live `LoroList`. Dependencies and licenses are unchanged.

The `messageAuthorProjection` update at `f35d2de1` ([lody-ios#251](https://github.com/LodyAI/lody-ios/pull/251)) mirrors `src/protocol/message-author.ts`, `src/models/session.ts` and `src/runtime/project.ts` from `apps/mobile/ios/packages/cloud-runtime`: projects stored `AgentMessageAuthor` snapshots (`kind: 'agent'`, source session/turn, Role snapshot with `🪼` default emoji, Agent Config/brand/cliType/agentType, formatted model `displayName` and `runtime`/`configured` source, `reasoningEffort`, `fastMode`, `planMode`) onto `EntrySummary.author` alongside human authorization `userId` across Loro and Roost history. Dependencies and licenses are unchanged.

The `newSessionLatencyPerf` update at `3a0facd2` ([lody-ios#262](https://github.com/LodyAI/lody-ios/pull/262)) refreshes the verbatim snapshot (`packages/cloud-runtime`) to eliminate full `:meta` Flock scans and full-replica staging copies (`StagedFlock` with monotonic HLC staging in `flock-stage.ts`, targeted prefix/range scans in `create-session.ts`, `handlers/mentions.ts`, and `handlers/sessions.ts`, non-free plan session count skip, and incremental `projectMetaRooms` via `flock.subscribe` batches), prioritize online machines inside `catalogBootstrapSlots(2)`, warm newly created sessions in parallel with `meta.append` (`onStreamCreated` → `warmSession` + `wakeSessionReads`), and overlap `session/dispatch-turn` reply-stream creation with `markDispatch`. Dependencies, contract and licenses are unchanged.

The `sessionLiveStatus` update at `66085ff4` ([lody-ios#267](https://github.com/LodyAI/lody-ios/pull/267)) mirrors `src/models/session.ts`, `src/runtime/machine-presence.ts`, `src/runtime/project.ts`, `src/runtime/session.ts`, and `src/runtime/index.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`: `watchMachinePresence` preserves structured `LiveSessionStatus` (`initializing` stages `git-clone` / `managed-runtime` / `acp` / `resuming` + `detail`, `running` `finalizing` / `image_generation`) and triggers immediate open-session envelope refreshes when live status changes, so native chat screens show intermediate remote progress instead of a generic connecting label. Dependencies and licenses are unchanged.

The `sessionChatOperationProgress` update mirrors `src/runtime/operation-presentation.ts` verbatim from the companion `lody-ios` change: `operation_progress` history items for `session_chat` and `session_chat_many` emit `kind: 'reply'` instead of hardcoded `'created'`, unknown `operationKind` values and items missing `target.sessionId` are ignored safely, `session_create` / `session_create_many` progress items keep `kind: 'created'`, and `session_chat` / `session_chat_many` completion cards stay visible even when `progressMessageId` is present. Dependencies and licenses are unchanged.

The `machineForMetaReadiness` update mirrors `src/runtime/handlers/context.ts` from the companion `lody-ios` fix: `machineFor` requires only healthy `meta` (`state.metaReplica && !state.unhealthy.has('meta')`) and a session with a `machineId` rather than global `state.unhealthy.size === 0` and `state.machineReplicas.has(session.machineId)`, so unrelated unhealthy machines or a missing/bootstrapping machine Flock stream do not block `readFile`, `fileDiff`, `turnDiff`, `workspaceChanges`, `listDir`, or preview RPCs. Dependencies and licenses are unchanged.

The `runtimeReliabilityAndStartupPerf` refresh at `88cd399d` ([lody-ios#272](https://github.com/LodyAI/lody-ios/pull/272)) updates the verbatim `packages/cloud-runtime` snapshot (168 files, omitting `vendor/upstream-roost/` and `scripts/build-upstream-roost.mjs`):
- Tracks per-room `storage` vs `transport` failures in `WorkspaceRepoSession` (`workspace-repo-errors.ts`, `workspace-repo.ts`, `index.ts`, `session.ts`) so local persistence errors degrade cleanly to `StreamsClient` without emitting false-offline `network_or_auth` loops or invalidating Streams grants, and classifies `failureKind === 'local-storage'` / `streamsContext.source` properly.
- Races initial `waitFor({ phase: 'caught-up' })` against terminal room disconnect/error (`terminalLoss` / `repoRoomLost`), tears down subscriptions before retry backoff, and resets failure counters only when the room is `joined`.
- Eliminates redundant startup RTTs (`probe: false` on Streams WebSocket in `live-read.ts` and `workspace-repo.ts`, `probeSnapshotBeforeLoad: !wsEnabled`) and overlaps `getGrant()` with local `LoroRepo` storage hydration in `openWorkspaceRepo`.
- Adds optional `code` on `DiagnosticEvent` (`sync.ts`) and structured `repo_*` diagnostics; Android surfaces strictly sanitized `stage`, coarse `stream` kind, and regex-validated `code` in `ConnectionTrace` without logging payloads, tokens, or IDs.
- Android keeps `StartParams.nativeRepoStorage` unset/`false` in `runtime/src/contract-bridge.mjs` so WebView continues using Chromium LevelDB IndexedDB. Dependencies and licenses are unchanged.

The `rpcDeliveredReadState` update at `4dc74e56` ([lody-ios#281](https://github.com/LodyAI/lody-ios/pull/281)) mirrors `src/models/session.ts`, `src/runtime/project.ts`, and `src/runtime/session.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`: tracks bounded per-session `rpcDeliveredTurns` on machine RPC ACKs (`session/dispatch-turn`, `session/steer`, `session/edit-and-resend`) with immediate foreground re-emit and projects a display-only `delivered` flag onto `pending` / `pending_apply` user entries when RPC-acked, steer-accepted, or already replied to by an assistant turn without mutating durable CRDT `status`. Android's `runtime/src/create-commands.mjs` forwards `rpcAccepted` so optimistic creation and Outbox sends reflect fast-path RPC delivery vs durable offline handoff. Dependencies and licenses are unchanged.

The `transcriptDuplicateIdHardening` update at `32c2234f` ([lody-ios#286](https://github.com/LodyAI/lody-ios/pull/286)) mirrors `src/runtime/project.ts` and `src/runtime/operation-presentation.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`: deduplicates projected `entry.id` across history and `activeQueued`, deduplicates `itemId` within entries and subagent runs (guarding empty or repeated `toolCallId`), coerces scalar fields and `permission.options`, and guards missing/duplicate `deliveryId`, `status`, and `item.error` on operation cards. Dependencies and licenses are unchanged.

The `createSessionReadinessWait` update at `66130de8` ([lody-ios#285](https://github.com/LodyAI/lody-ios/pull/285)) mirrors `contract/runtime-contract.json`, `src/contract/sessions.ts`, `src/runtime/handlers/sessions.ts`, and `src/runtime/index.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`: tracks active `LoroRepo` `reconnecting` transitions in `state.catchingUp` (clearing immediately on `error` while down or `disconnected`), adds bounded `waitCatchUp` for `meta` and target `machineId` in `createSession` and `createTab`, and reports typed transient reasons (`metadata_not_ready`, `machine_not_ready`, `connection_switched`) via `CreateSessionRejectReason`. Android's `runtime/src/create-commands.mjs`, `SessionOutbox.kt`, and `ChatScreen.kt` preserve these sync-readiness reasons, retry them automatically with bounded backoff (`500 ms`, `1.5 s`, `3 s`), and surface sync-retry copy on exhaustion instead of generic selection-rejected copy. Dependencies and licenses are unchanged.

The `unseenFailedTabAttention` update at `bd502f72` ([lody-ios#287](https://github.com/LodyAI/lody-ios/pull/287)) mirrors `contract/runtime-contract.json`, `src/contract/sessions.ts`, `src/models/catalog.ts`, `src/protocol/catalog.ts`, `src/runtime/archive-session.ts`, and `src/runtime/handlers/sessions.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`: projects `lastSeenFailedUserMsgId` onto `SessionCatalogItem` and extends `markSessionRead` with optional `seenFailedUserMsgId` (requiring at least one of `lastReadAt` or `seenFailedUserMsgId`) so viewing or marking read a failed tab retires its failure alert locally and in `:meta`. Android's `runtime/src/network.mjs` forwards the optional `seenFailedUserMsgId` argument through `markSessionRead`. Dependencies and licenses are unchanged.

The `unreadSessionPrefetch` update at `d61db51f` ([lody-ios#284](https://github.com/LodyAI/lody-ios/pull/284)) mirrors `src/runtime/session-prefetch.ts`, `src/runtime/workspace-repo.ts`, `src/runtime/session.ts`, `src/runtime/handlers/context.ts`, `src/runtime/handlers/lifecycle.ts`, and `src/runtime/index.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`: adds serial, unread-first background session prefetch (concurrency 1, 20-session candidate window, 3 s batch cooldown, 20 s per-session timeout, 60 s failure backoff, bounded scoped `localStorage` timestamp high-water deduplication) and one-shot `WorkspaceRepoSession.syncSessionDocOnce` with per-doc unload serialization. Loro sessions catch up into persistent IndexedDB `LoroRepo` storage and unload memory immediately (skipping unload if foreground takes ownership mid-flight), while Roost sessions warm their latest window through `acquireMobileRoostReplica` + `prepareLatestWindow` and release; prefetch pauses on background suspension, unhealthy `:meta`, or a syncing foreground session, cancels immediately on foreground open, and never emits workspace offline errors. Dependencies and licenses are unchanged.

The `forkContextMarkdownFallback` update at `d8262c50` ([lody-ios#293](https://github.com/LodyAI/lody-ios/pull/293)) mirrors `contract/runtime-contract.json`, `src/contract/sessions.ts`, `src/protocol/conversation-markdown.ts`, `src/runtime/fork-session.ts`, and `src/runtime/handlers/sessions.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`: adds typed `ForkSessionRejectReason` (`unsupported_provider`, `archived`, `read_only`, `turn_unavailable`, `not_ready`) to `forkSession`, scopes readiness to `meta` and the session's own `machineId` (with bounded `read` catch-up wait), and adds optional `throughMessageId` to `conversationMarkdown` via `conversationCopyRange` (matching Web). Android's `runtime/src/session-commands.mjs` forwards optional `throughMessageId` through `conversationMarkdown`. Dependencies and licenses are unchanged.

The `batteryAndSyncPerf` update at `eb4c5e12` ([lody-ios#297](https://github.com/LodyAI/lody-ios/pull/297)) mirrors 11 runtime files (`src/runtime/handlers/{context,lifecycle,today}.ts`, `src/runtime/{index,machine-presence,native-sqlite-repo-store,session-prefetch,session,today,upstream-roost-history,workspace-repo}.ts`) verbatim from `apps/mobile/ios/packages/cloud-runtime`, combining the upstream iOS performance fixes ([lody-ios#288](https://github.com/LodyAI/lody-ios/pull/288), [lody-ios#290](https://github.com/LodyAI/lody-ios/pull/290), [lody-ios#292](https://github.com/LodyAI/lody-ios/pull/292)) with the mobile battery optimization pass: coalesced `LoroRepo` persist/compaction (`15 min` / `2 MiB` meta compaction, `1 MiB` flock compaction, `4 MiB` external doc cache, `5 s` meta/cursor & `4 s` doc persist debounce), Roost read-amplification and background-suspension hardening, Today `:meta` full-scan avoidance and cached O(1) machine presence (`15 s` idle scan), burst-throttled catalog publishing (`>=500 ms` spacing during bursts, unchanged-catalog skip, `600 ms` machine-flock apply debounce), `runningRePrefetchCooldownMs = 5 min` (`3 s` initial delay, `1.5 s` burst debounce, `10 s` batch cooldown) in `session-prefetch.ts`, and SIMD/spread-free base64 codec in `native-sqlite-repo-store.ts`. Dependencies, contract and licenses are unchanged.

The `interruptSteerQueueOnly` update at `f3794824` ([lody-ios#304](https://github.com/LodyAI/lody-ios/pull/304)) mirrors `src/runtime/{execution,project,session}.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`: interrupt-fallback steer (`controlTurn` with `action: 'steer', interrupt: true`) tracks the active interrupting queue item locally in `state.interruptSteers` (kept across `session/cancel` ACK until CLI drains `mq`, pruned on promotion/removal/pause/Stop or 5 s post-target-finish grace, cleared immediately on failure) without writing `steerReceipts`, `lodySteerLinks`, `_lodySteerMode`, or `_lodySteerTarget`; `projectSession` projects queued `mq` items solely in `queuedMessages` (`steering: true`, `canSteer: false`) with `status: 'queued'` so no duplicate transcript bubble appears; and `execution.ts` stops grouping interrupt turns into one execution group (matching Web) so the promoted message runs as an independent ordinary turn. Dependencies, contract and licenses are unchanged.

The `subagentMetadataAndRunDetail` update at `83da9d87` ([lody-ios#309](https://github.com/LodyAI/lody-ios/pull/309)) mirrors `src/runtime/project.ts` and `src/runtime/session.ts` from `apps/mobile/ios/packages/cloud-runtime`: projects `subagent_task` timing (`startedAtEpochSeconds`, `endedAtEpochSeconds`), observed `modelId` and `reasoningEffort`, usage (`totalTokens`, `toolCallCount`), `progressSummary`, and normalized `Bash` actor across Loro and plain-object history, and aligns nested run `toolCallId` and deduplicated `#run:<index>` lookup in `locateItem` / `locateRunItem`. Contract, dependencies and licenses are unchanged.

The `excludeArchivedSessionMentions` update at `cfe95b5f` ([lody-ios#310](https://github.com/LodyAI/lody-ios/pull/310)) mirrors `src/runtime/mentions.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`: `sessionMentions` excludes archived sessions and child tabs under archived ancestors (matching Web `mention-session-source.ts` and Today), keeping active sessions ordered by latest activity descending. Dependencies, contract and licenses are unchanged.

The `projectSettings` update at `c5968fef` ([lody-ios#358](https://github.com/LodyAI/lody-ios/pull/358)) selectively mirrors `src/runtime/project-settings.ts`, `src/runtime/handlers/projects.ts`, and the `projectSettings` method schemas in `src/contract/{projects,methods}.ts` from `apps/mobile/ios/packages/cloud-runtime` (keeping E2EE outside Android's snapshot). `runtime/src/project-settings-commands.mjs` bridges all nine `projectSettings` actions (`getWorktree`, `setWorktree`, `getDefaultMcp`, `setDefaultMcp`, `getHistory`, `syncHistory`, `importHistory`, `resolveHistoryConflict`, `deleteLocalProject`) over the existing `:meta`, `:mf:*`, `:wf:workspace`, and `:rpc:{req,res}:*` streams with no network-gate expansions. Dependencies and licenses are unchanged.

The `machineAgentConfigBase` update at `83fd3658` (lody-ios `main`, after #357) re-snapshots all of `packages/cloud-runtime`, which had fallen about 66 commits behind. It brings the E2EE runtime sources and the generated `src/runtime/upstream-e2ee.js` (the X-Wing sealed box that the machine's `machine/agent-config` exchange needs), the shared per-machine RPC reply stream, scoped Streams buckets and the encrypted feature channel. Android does not start the encrypted channel yet (this WebView snapshot only; the opt-in Rust runtime opens encrypted workspaces outside it); `vendor/upstream-e2ee/` and the E2EE/Roost generator scripts stay in iOS. New runtime dependencies: `@ipld/dag-cbor`, `@noble/ciphers`, `@noble/curves`, `@noble/hashes` (the `@ipld/dag-cbor` MIT notice is kept in `vendor/licenses/` because its npm tarball omits it). The source-slicing tests (`catalog-budget`, `workspace-repo`) gained stubs for the watcher's new helpers, and `create-send-protocol` resets the shared reply stream between fixtures and expects it to be prepared once the dispatch pointer is written.
The same snapshot includes lody-ios #365: preview control (`preview.ts`) and provider RPC (`provider-rpc.ts`) speak rpc-secret v2 (X-Wing) through the new `src/runtime/rpc-secret.ts` instead of v1 (P-256), so machines can drop v1.
The same snapshot includes lody-ios #365: preview control (`preview.ts`) and provider RPC (`provider-rpc.ts`) speak rpc-secret v2 (X-Wing) through the new `src/runtime/rpc-secret.ts` instead of v1 (P-256), so machines can drop v1.

The `machineAgentConfig` snapshot at `17a70630` (lody-ios `main`, after #359 and #361) equals the iOS package again: Agent save, delete and setup retry/cancel go to the machine's `machine/agent-config` request (sealed prepare/execute, revision on every edit, idempotent `operationId` that survives a lost answer) and never write Agent rows to the shared workspace document; `agentProviders` machines carry an optional `agentBlock`; Agents that need review are hidden from the create-session list. Android has no encrypted channel, so `src/provider-commands.mjs` and the Kotlin error mapping stay Android-only. The earlier interim copy of #359 and its local `provider-machine-change.ts` deviation are gone.

The `filePreviewMaxBytes5MiB` update at `2a66196f` ([lody-ios#366](https://github.com/LodyAI/lody-ios/pull/366)) mirrors `src/runtime/files.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`, raising `READ_FILE_MAX_BYTES` from `2 MiB` to `5 MiB` to match the machine `file/preview` v3 `maxBinaryBytes` ceiling. Android's `runtime/src/network.mjs` applies `boundReadFileReply` so any heavily escaped text reply exceeding the 8 MiB bridge budget degrades cleanly to `{ status: 'error', code: 'too_large' }` instead of triggering `bridgeError`. Contract, dependencies and licenses are unchanged.

The `agentRoleFullConfig` update at `41fa5728` ([lody-ios#381](https://github.com/LodyAI/lody-ios/pull/381)) mirrors `src/contract/settings.ts`, `src/models/agent-roles.ts`, `src/models/send.ts`, `src/protocol/agent-roles.ts`, `src/protocol/config-options.ts`, `src/runtime/agent-roles.ts`, `src/runtime/handlers/projects.ts`, `src/runtime/handlers/settings.ts`, and `src/runtime/role-settings.ts` verbatim—plus selective `isSensitiveOption` / shared catch-up / `targets`-only updates in `src/runtime/create-session.ts`, `src/runtime/handlers/context.ts`, and `src/runtime/handlers/proposals.ts`—from the companion `lody-ios` change: `AgentRoleSnapshot` exposes role-safe `capabilities` (filtering sensitive option keys during projection via `isSensitiveOption`) and live `onlineMachineIds`; `agentRoles` `save` accepts `targets` authoring (`machineId`, `agentConfigId`, `alias`, `runConfig`), writing v1 for single-target (dropping alias) and v2 for multi-target while preserving stored `memory` bindings and future fields, enforcing mention-slug uniqueness across name and aliases, and canonicalizing `runConfig` for conflict and no-op revision checks. Dependencies and licenses are unchanged.

The `readFileChunkDownload` update ([lody-ios#384](https://github.com/LodyAI/lody-ios/pull/384)) mirrors `contract/runtime-contract.json`, `src/contract/files.ts`, `src/contract/methods.ts`, `src/runtime/files.ts`, and `src/runtime/handlers/content.ts` verbatim from `apps/mobile/ios/packages/cloud-runtime`, adding single-chunk `readFileChunk` (`file/download-chunk`, 512 KiB chunks with project-group `rootId` splitting, gated on machine `protocolCapabilities.fileDownload >= 1`) so native Kotlin can stream files larger than the `file/preview` ceiling directly to disk (up to 100 MiB) while staying well under the 8 MiB WebView bridge message limit. Dependencies and licenses are unchanged.

The `forkToNewWorktree` update at `79da855e` ([lody-ios#390](https://github.com/LodyAI/lody-ios/pull/390)) mirrors `contract/runtime-contract.json`, `src/contract/sessions.ts`, and `src/runtime/fork-session.ts` verbatim—plus selective `flushPublish` and `forkSession` worktree hunks in `src/runtime/handlers/context.ts`, `src/runtime/handlers/sessions.ts`, and `src/runtime/index.ts`—from the companion `lody-ios` change: extends `forkSession` with `destination` (`shared` / `new_worktree`), `acknowledgeDirtySource`, `worktreeAvailable` on `ready`, `confirmation_required` (`source_worktree_dirty`) without locking `targetSessionId`, typed `worktree_unavailable` / `worktree_failed` rejections, `local-project/git-state` probing when local project `git` is absent from Machine Flock, async settlement racing `:meta` publication against `:s:<target>` `forkOperation` failure receipts, and synchronous `flushPublish` before resolving `created`. Dependencies and licenses are unchanged.

The `sessionAutomationStatus` update mirrors `contract/runtime-contract.json`, `src/contract/{automation,methods,sharing}.ts`, `src/models/catalog.ts`, `src/protocol/catalog.ts`, `src/runtime/{automation,machine-control,preview,rpc-secret,archive-session}.ts`, and `src/runtime/handlers/{automation,context,sharing}.ts` verbatim—plus the `registerAutomation` and `clearMachineControlNonceCaches` hooks in `src/runtime/index.ts` and `src/runtime/handlers/lifecycle.ts`—from the companion `lody-ios` change: projects `SessionMeta.autoDelivery` onto catalog sessions and adds `sessionAutomation` (`list`, `settings`, `configure`, `cancel` over `machine/automation-control` + sealed/X-Wing `session/automation-control`, plaintext workspaces and `remoteAutomationControl >= 1` machines only). Android extends `contract-bridge.mjs`, `MachineRequestTokens.kt`, and `ReadOnlyCloudRuntime.kt` to broker `automationToken` against `${site}/api/session-automation/request-token` alongside `previewToken`, using the existing Machine RPC streams with no network-gate expansions. Dependencies and licenses are unchanged.

The `codeCollabV3Streams` snapshot at `f7058886` and the directory update at `2844f981` include the iOS outbox update and
ordinary Code Collab reads. The Android native bridge returns only a verified
owner's machine directory and a short-lived RPC identity. The runtime shares
the directory for 120 seconds within one login and workspace. Failed checks block
the read. Only an owner row without an advertisement selects the legacy path.

The `codeCollabV3CursorGuard` snapshot at `ca8e33e1` binds page cursors to
the account, session owner, root and generation. The native broker preserves
HTTP 401 and 403 when loading the machine directory or issuing an identity
so the runtime can signal `permission_denied` and clear the old pages.

The `codeCollabV3TeammateFallback` update at `6da60145` ([lody-ios#533](https://github.com/LodyAI/lody-ios/pull/533))
and `14519afc` ([lody-ios#536](https://github.com/LodyAI/lody-ios/pull/536)) mirrors
`src/runtime/plain-code-collab.ts`, `src/runtime/files.ts`, and
`src/runtime/handlers/content.ts` verbatim (plus the Code Collab v3 paragraph in
`README.md`): visible teammate (`canManage == false`) and null-context machine rows
remain in the native directory without a v3 `context` so they can fall back to legacy
reads, `admittedV3` prevents a previously v3-admitted machine from silently
downgrading on a later refresh, partial v3 capability subsets resolve implied
`browse`/`diffList` bits, `handlers/content.ts` verifies
`codeCollabV3StreamsFiles === 1` for `cc3.` `readFileChunk` streams, and `files.ts`
persists authenticated E2EE `context_mismatch` updates across `readFileChunk` (scoped
to `(epoch, workspaceId, machineId, userId)` and anchored to stale Meta with
capability intersection so caps never escalate, clearing on Meta catch-up or
`clearDiffCursors()`), marks `listDirV3`/`listDirOnDemand` as `coverage: 'limited'`
when `symlink`/`special` entries are filtered out, and decodes single-shot `readFileV3`
with strict fatal UTF-8 + NUL checks so raw binary bytes are preserved. Dependencies
and licenses are unchanged.

The `sharedMachineLocalProjectProjection` update mirrors `src/protocol/catalog.ts`
from the companion `lody-ios` fix so `projectRows` skips deleted local projects
(`cmd/deleteLocalProject`) and non-standalone local projects
(`standaloneVisible === false`). Dependencies and licenses are unchanged.
