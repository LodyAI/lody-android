# Android native authentication

Home renders localized native email/password and registration fields. Passwords
are memory-only Compose state, never saved in a Bundle. Better Auth endpoints on
`https://backend.lody.ai` handle `/api/auth/sign-in/email`, `/sign-up/email`,
`/send-verification-email` and `/request-password-reset`. Registration without a
session explicitly sends a verification email (the server does not send on sign-up).
Verification emails use `https://backend.lody.ai/api/auth/mobile/email-verified`,
a harmless backend result page that never authorizes the app. Sign-up, sign-in
and resend requests all provide this callback URL. Password reset is requested
natively with `redirectTo: https://lody.ai/reset-password` and completed on that
existing HTTPS page. Return to native sign-in after completion; there is no Web
login or automatic native session.

Reset tokens are bearer capabilities without PKCE protection. A custom-scheme
handler can be claimed by another app, so **no reset capability may be delivered
to a custom scheme**. Android has no reset callback, reset-token storage or native
completion endpoint. This auxiliary HTTPS reset page is intentional and distinct
from the prohibited Web login flow. OAuth callbacks remain safe to redeem only
with the locally held PKCE verifier; that contract is unchanged.

Errors are mapped to localized resources; raw server messages
are never displayed or logged.

## Sign-in page

`auth/NativeSignInScreen` stays in step with iOS `OnboardingController` and deliberately differs from
web `/login` (`packages/components/src/components/login-page.tsx`) in how it offers the methods. The
jellyfish (`auth/LoginJellyfishView`) is iOS `LoginJellyfishView` on OpenGL ES 2: web's jellyfish
ray-marched once per 5 dp cell, then set in characters, ink at the crown and accent blue down the
tentacles. Its 0.8 s entrance (`LoginJellyfishBuild`) plays once, when the page first has the window's
focus: detection frames, three of them named after agents, sweep down the body and uncover the cells
they close around. Opening the email form skips the rest. With system animations off it is one still
frame. The text and buttons never move in. Below it, GitHub / Google / Apple / Discord / email are one
row of equal outlined squares between the title and the legal notice. The method that last installed
an account (`LastLoginMethod`, SharedPreferences) has an ink edge and says "Last used" to TalkBack;
the method under way shows a spinner, and Cancel takes the legal notice's place.

Email replaces the row in place with a top-aligned form that does not move when the keyboard opens,
and folds the visual away. Only the column moves during the fold: the SurfaceView keeps its size,
because resizing it every frame blocks the main thread on its GL thread. The form follows web's
sign-in / create-account form (`LoginForm`, `LoginFormTest`: create account applies web's
letters-and-digits, 8-character rule) without its description lines, and a sent verification link
shows web's "Next steps" text and its two actions.
Colours are the app's own tokens, so the first-run pages after it match. Glass is only on Back;
methods, fields and the submit button are outlined or solid.

## Provider setup (public IDs only in the app)

- Google uses AndroidX Credential Manager with the official Google ID library,
  `GetSignInWithGoogleOption`, and a per-attempt nonce. `app/build.gradle.kts` defaults
  `LODY_GOOGLE_WEB_CLIENT_ID` to production's public **Web OAuth client ID**;
  `-PLODY_GOOGLE_WEB_CLIENT_ID=…` or a Gradle user property overrides it. No secret is
  bundled. An explicitly empty value makes the Google action report that this build is
  not configured.
- In Google Cloud, register Android OAuth clients for application ID
  `ai.lody.android` and each permitted signing-certificate SHA fingerprint. The
  optional `.m3e` application ID needs its own registration. The Web client ID must
  be accepted by the backend Google provider. Enable Google Play services on the
  device. Never put the Web client **secret** in Gradle or the APK.
- GitHub, Discord and Apple Android open provider OAuth in Custom Tabs, **not** a
  Lody Web login page. Reuse the existing provider credentials and HTTPS return URLs
  `https://backend.lody.ai/api/auth/callback/{provider}`; no additional provider
  callback or separate native GitHub OAuth app is required. Apple needs
  its Services ID, server-owned signing credential, and POST callback support.
  Those credentials belong only on the backend. Deploy the native handoff routes
  before enabling production acceptance; building the app cannot configure providers.
- Android's manifest registers exactly `lody://auth/mobile-callback`. PKCE binds
  redemption to this installation even if another app registers the same scheme.
  Do not run two app variants concurrently for real provider acceptance without
  choosing the intended callback handler.

## Handoff and ownership

`AccountController` owns every login, restore, cancel and logout. Before Custom
Tabs opens, it creates independent 32-byte random state and verifier, saves them
with a ten-minute timestamp in `browser-auth.enc` under `noBackupFilesDir`, and
uses a separate Keystore AES-GCM alias from the account credential. Process death
before callback therefore retains the attempt; no Activity owns its authority.

The start URL is `/api/auth/mobile/start` with `provider`, `redirect_uri`, `state`,
`code_challenge=BASE64URL(SHA256(verifier))`, `code_challenge_method=S256`. The
callback accepts only exact scheme/authority/path with one state and one 43-character
base64url code, or one recognized error. Duplicate parameters, encoded aliases,
userinfo, ports, fragments, extra paths and token-bearing URLs are rejected.
State mismatch cannot cancel a newer login. Pending state is consumed before
native POST `/api/auth/mobile/exchange` with `code`, `code_verifier`, `redirect_uri`.
Only the HTTPS response returns a native session token; it never enters a URL,
Intent extras, UI state or WebView. Lost exchanges are not retried: sign in again.
The backend independently expires and atomically consumes the handoff.

The callback Activity clears its input Intent and delegates to application-owned
work. Activity destruction does not cancel an accepted exchange; configuration changes retain only its completion Job, never its callback URL. Native Google
credential UI, in contrast, is cancelled when its owning Activity is disposed.
Logout/cancel/new login invalidate the owner epoch and clear pending authorization;
a late uncooperative SDK/network response cannot save credentials or publish login.

Home asks the application-owned account controller to restore credentials on its
first launch in a process, even when Android supplies saved Activity state. Later
Activity creation leaves the current account or login attempt alone. An explicit
retry can still call `restore()`.

Account verification still precedes credential persistence. Existing account
ciphertext, Keystore alias, cached-unverified display, workspace scope checks and
short-lived-only runtime grants are unchanged. No device-code client remains.

## Verification and remaining acceptance

JVM tests exercise native request bodies, safe error mapping, verification-required
registration, PKCE state recovery, one-shot consumption, exact callback rejection,
expiry, replacement/cancellation and late exchange fencing. Reset coverage checks the fixed HTTPS redirect and rejection of reset links by the OAuth callback parser. Existing account cache,
revocation and grant-scope tests remain. Run:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

Real provider consent, external configuration, email delivery, Credential Manager
UI, Custom Tabs return and OS process-kill recovery require a configured backend
and a dedicated test device. Do not treat compilation or offline tests as evidence
that those external flows have succeeded. Do not clear or reinstall over the user's
signed-in preview device to test them.

Password reset is supported only when `CONVEX_SITE_URL` is exactly the canonical
production origin `https://backend.lody.ai`. Other auth/site origins are rejected
before any network request, with a localized unsupported-local-reset message; no
reset email is requested. Production keeps the existing HTTPS web reset flow.
There is no additional reset URL configuration.
