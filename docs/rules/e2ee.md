# End-to-end encryption (Android)

Read before changing the E2EE host bridge, key custody, the E2EE cloud allowlist, or any screen that unlocks, pairs, recovers or manages an encrypted workspace. These rules bind every caller of the area, not only files in its directory.

- The shared runtime (`upstream-e2ee.js`, `e2ee-*.ts`) owns every cryptographic decision. Android is the host: it keeps keys at rest, speaks to the cloud for the runtime, and shows its state. Never reimplement a protocol step in Kotlin, and never patch the vendored runtime; a missing protocol field goes to the iOS runtime and is re-snapshotted ([runtime rules](runtime.md)).

- No plaintext fallback, ever. If custody, the Keystore or a host call is unavailable the workspace stays locked or errors; content is shown only in `E2eeStateKind.Unlocked`. Unknown state strings parse to `Error`. Never log keys, slot bytes, safety numbers, recovery material or server bodies.

- Key custody (`e2ee/E2eeCustody`) mirrors iOS `E2EEKeychain`: names are digests scoped by account and workspace, slots are opaque bytes up to 256 KiB, and the 32-byte key-encryption key is created on first use. Every file lives in `noBackupFilesDir`, is sealed with AES-GCM by a non-exportable Android Keystore key and is bound (AAD) to its own name. An unreadable, altered or moved slot is an error (`e2ee_custody_unreadable`), never an empty slot. Custody survives sign-out like iOS (the device's keys are the device's); it is removed per workspace when the cloud confirms an encrypted workspace's deletion. Tests use a JVM sealer with the same contract; do not weaken the Keystore sealer for tests.

- Host calls travel `runtime → e2eeHost event → ReadOnlyCloudRuntime → E2eeHostService → e2eeHostReply parts → runtime`. The runtime sends only the five named calls (`e2eeCustody`, `e2eeCloud`, `e2eePasskey`, `e2eeSaveFile`, `e2eeAttachmentBlob`); the bridge bounds open calls (16), reply size (12 MiB) and ordering, and any gap, bad JSON or native failure becomes one retryable `e2ee_host_unavailable`, never a partial value. A custody call must name the verified account.

- `E2eeCloud` is a fixed allowlist of Convex function names per kind plus the checkpoint snapshot object (`/e2ee/workspaces/{id}/snapshots/{digest}/manifest|chunks/{n}`). Credentials stay native; a path outside the allowlist is refused before any request. Errors reach the runtime only as sanitized lowercase codes, never server text. Keep the list identical to iOS `E2EECloud.allowedConvexPaths` and `@lody/cloud-api`.

- Capabilities not yet implemented are reported honestly (`e2eePasskey available: false`), so the runtime offers another recovery method instead of failing late.
