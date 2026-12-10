# General rules (Android)

Read before any change under `apps/mobile/android`. These rules bind every caller of the area, not only files in its directory.

- Independent Android-only client. Use Kotlin and Gradle Kotlin DSL; open the root in Android Studio.

- The iOS repository is a reference for behavior and public cloud protocol only. Do not import its build, private packages, credentials, or absolute source paths.

- UI decision: use Jetpack Compose + Foundation, with Material 3 components where appropriate. Keep product components and design tokens separate from screens. iOS and Android share design semantics and component responsibilities, but keep platform-native navigation, keyboard, accessibility and lifecycle behavior. No extra UI component library by default; Home's drag reordering uses the pinned Calvin-LL Reorderable gesture library.

- Use stable dependency versions, pinned in `gradle/libs.versions.toml`; AGP owns built-in Kotlin support. AGP 9 ships Kotlin 2.2, so the root `buildscript` puts the catalog's newer Kotlin Gradle plugin (2.4) on the classpath; the Compose compiler plugin follows the same `kotlin` version.

- Preserve user edits. Never copy tokens or signing keys into the repository. Keep local SDK paths in ignored `local.properties`.

- Follow native Android navigation, lifecycle, accessibility, and background execution rules.

- Pushed full-screen pages (a conversation and new chat over Home, the Settings pages over Settings) go back with Telegram's motion through `navigation/BackGesture` (`rememberBackGesture` before the pages, `BackGestureContent` for the route): the system gesture shrinks the page into a card and slides it off after release, a swipe anywhere on the page follows the finger, and the route changes only once the page is off screen. Such a page has no unconditional `BackHandler(onBack)`; its own handlers only close what it has open, so they still come first. Keep the swipe measured outside the page's moving layer and the hold until frames settle; the reasons are in the code. Keep `BackMotion` covered by `BackMotionTest`.

- Verify scaffold changes with `./gradlew :app:assembleDebug :app:lintDebug`. Add behavioral tests when implementing behavior; do not report NO-SOURCE tasks as passing tests.

- Keep one app module and manual construction while these boundaries remain small. JSON belongs in adapters; do not introduce a second Streams client in native code or a dependency-injection framework for this probe.

- UI uses the shared mobile design system in `app/src/main/kotlin/app/lody/android/designsystem` (sources and font resources are owned by the app): `LodyTheme`, semantic tokens, Inter, Lucide `LodyIcons`. Do not hard-code colors, sizes or fonts in screens.

- Floating chrome uses `lodyFloatingSurface` / `lodyFloatingCapsule`, and a selection inside it (the selected tab) uses `lodyFloatingSelection`. On API 33+ these are one glass material (`designsystem/LodyGlass.kt`): its shader draws tone, rim, edge lines and shadow, so do not add a fill, outline, `dropShadow` or elevation to a glass surface; `elevation`, `outline` and `surfaceAlpha` apply only to the below-33 overlay fill. Glass samples the page when the screen provides `LocalLodyBackdrop` from `rememberLodyBackdrop(page)` and marks the content under its chrome with `lodyBackdropSource`; elsewhere (no backdrop, a popup window, an opaque bar) it tones the flat `LocalLodyGlassPage` colour. Keep floating surfaces outside the source subtree, and leave room around them: the shadow and outer line reach past their bounds. Dropdown menus use `LodyDropdownMenu` (imported as `DropdownMenu`) and `LodyDropdownMenuItem` (imported as `DropdownMenuItem`), never Material's directly: on API 33+ it is a glass panel in a popup that samples the screen's backdrop by screen position, and menu icons default to primary label ink (`lodyMenuItemColors`) instead of Material's muted `onSurfaceVariant` grey. `LodyTheme` disables Material's expanding dark ripple (`LocalRippleConfiguration provides null`) and installs `LodyPressIndication` (6% primary text ink while pressed, clearing immediately on release, matching `afk-surf/comma`'s `pressedFill`). The material's numbers are measured values from afk-surf/comma; change them only against new measurements of the iOS system glass.

- Forms and pushed Settings pages use the glass form kit (`designsystem/LodyGlassForms.kt`) instead of Material `AlertDialog`, `OutlinedTextField` or plain `IconButton` headers (older screens still on Material move to the kit when touched): `LodyGlassPageHeader` (round glass Back, title, trailing glass controls on an opaque page-colour bar), `LodyGlassFormSheet` (bottom sheet on `bgGrouped` with a round glass close, centred title and content), `LodyGlassCapsuleButton` (text action on a frosted glass capsule, primary or destructive ink, with an inline loading state), `LodyRoundGlassButton(enabled = …)` for icon actions such as Save, and `LodyFormSection` / `LodyFormTextField` / `LodyFormActionRow` / `LodyFormNotice` for inset grouped content. Keep its invariants: each host provides `LocalLodyGlassPage` as its own opaque colour and clears `LocalLodyBackdrop` (a sheet is another window, and a header bar is opaque), glass carries chrome and actions only while text input and grouped rows sit on solid `bgRaised` cards, and a sheet running an irreversible request passes `dismissEnabled = false` so close, scrim, Back and swipe all wait for the request to settle.

- Every user-visible string lives in `res/values/strings.xml` (or `auth.xml`) with matching entries across `res/values-b+zh+Hans`, `res/values-b+zh+Hant`, `res/values-ja`, `res/values-ko`, `res/values-es`, `res/values-fr`, and `res/values-ru`; keep all key sets and format arguments identical, and declare all supported locales in `res/xml/locales_config.xml`.

- Dark app/page base and grouped backgrounds use soft black `#111113`, aligned with iOS, including launch/window surfaces. Never add an opaque pure-black background or pure-black mode; preserve translucent scrims/shadows and artwork.
