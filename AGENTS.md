# Lody Android

This file is an index; the rules live in the linked documents and bind as if
written here. Before any change under `apps/mobile/android`, read the
[general rules](docs/rules/general.md). Before changing an area below, also read
its rules. These triggers bind callers outside the owning directory as well.

- Building, installing, testing on, or taking screenshots from any device or emulator: read [Devices and installation](docs/rules/devices.md).
- For the WebView runtime, its owner and lifecycle, the `CloudRuntime` contract, the vendored runtime snapshot or any Workspace Meta writer, read [Cloud runtime and the Peer Lease invariant](docs/rules/runtime.md).
- For catalog sync, copy only from the same generation’s confirmed revision. Publish and cache a complete revision only after its matching `synced`. Recover gaps with a fresh baseline. A heartbeat for the previous revision must never clear a pending refresh. Keep copied rows immutable and commit row changes with their order in one SQLite transaction against the last saved revision, since writes can be coalesced.
- Sign-in, credentials, avatars, native HTTP or the runtime's network gates: read [Authentication and network](docs/rules/auth-network.md).
- Push registration, providers or notification handling: read [Push notifications](docs/rules/push-notifications.md).
- The catalog repository, its stores, persistence or connection recovery: read [Catalog cache and recovery](docs/rules/catalog-cache.md).
- Home, the Chats list, grouping, families, the project index, the bottom bar, foldable/tablet adaptive layout, the Inspector column, pinned Today or the hidden Projects tab: read [Home](docs/rules/home.md).
- The new-chat page, creation options, submissions or project groups: read [Create session](docs/rules/create-session.md).
- The conversation transcript, turns, composer, action bar, attachments, images, Tabs, message actions, members, PRs or usage: read [Conversation](docs/rules/conversation.md).
- The web preview, iOS Simulator or Android Emulator preview, their runtime commands, the preview-token broker or the viewer host WebView: read [Remote previews](docs/rules/previews.md).
- Markdown repair, splitting or rendering in the transcript: read [Transcript Markdown](docs/rules/transcript-markdown.md).
- @ references, `/` commands or prompt shortcuts in any composer: read [Mentions and prompt shortcuts](docs/rules/mentions.md).
- The Schedules tab, its editor or its cache: read [Schedules](docs/rules/schedules.md).
- **Glass UI requirement (mandatory for all Android screens, including Settings and sub-pages)**: always use Lody's `LodyGlass` components from `app/src/main/kotlin/app/lody/android/designsystem` for floating chrome, navigation buttons, menus, search capsules, floating pills/notices, toasts and modal dialogs — provide `rememberLodyBackdrop(pageColor)` via `LocalLodyBackdrop` / `LocalLodyGlassPage`, mark scrolling page content with `.lodyBackdropSource(backdrop)`, and place floating controls outside that source subtree using `LodyRoundGlassButton`, `lodyFloatingCapsule`, `lodyFloatingSurface`, `lodyFloatingSelection`, `rememberLodyGlassPress` / `lodyGlassPress`, and `LodyDropdownMenu`. Do not fall back to plain Material `IconButton`, `TopAppBar`, `AlertDialog`, or non-glass capsules for floating controls; see the glass rules in [general rules](docs/rules/general.md).
- Settings: read [Settings](docs/rules/settings.md).
- Repository identity, PR marks, the new-chat permission face, creation keyboard handling or the conversation Tab panel: read the [cross-platform rules](../docs/rules/cross-platform.md), shared with iOS.

- Keep each pending input recoverable across runtime changes. Where local storage is permitted, confirm the draft write before clearing the matching composer or uploading attachments. Before a versioned dispatch or queue transfer, persist the [original request or source revision](docs/rules/conversation.md) and freeze the Steer target. Never downgrade a bound attempt.
- Keep a pending provider switch bound to its computer through queue promotion. Block submission until the target resolves. Never resume or steer the previous provider.

- For [Nightly crash reporting](README.md#nightly-crash-reporting), keep Crashlytics automatic
  uploads disabled. Release pending reports only for the same verified account after a fresh
  usage-sharing check. Never add account identifiers, content or credentials as crash context.
