# Catalog cache and recovery (Android)

Read before changing the catalog repository, its stores, persistence or connection recovery. These rules bind every caller of the area, not only files in its directory.

- `CatalogRepository` owns the selected workspace, one runtime subscription and the typed display projection. Pages observe its StateFlow; they never own a WebView or parse cache JSON.

- `CatalogStore` / `AccountContextStore` are suspend ports. Keep account context in AtomicFile and each plaintext catalog in a scoped SQLite database under noBackupFilesDir. The IO worker reuses immutable rows by identity and advances its index only after the transaction commits. Use the same CatalogJson field mapping for the bridge, cache and Outbox. Keep required bridge fields strict and preserve the defaults for older Outbox entries. No credentials, CRDT replicas, cursors or send intents belong in this cache.

- Cached account/workspace context is unverified. Grant requests require online account validation. Login switching, logout and credential revocation cancel owned work before clearing projections. Network failures retain cached display, never label it LIVE.

- Only a matching catalog + synced event pair may persist. Stamp `RuntimeEmission.generation` at native receipt before buffering; never infer the origin generation at collection time. Revisions restart per generation. Preserve the confirmed sync or failure across same-generation suspension; READY alone cannot clear either. Catalog pairs already posted before suspension remain consumable, with PAUSED presentation until foreground resumes. Unchanged confirmed snapshots do not rewrite the cache unless a previous write failed. Coalesce retries on the same schedule as ordinary updates.

- Persist with a scope-owned conflated worker; disk latency must not backpressure cloud event delivery. Cancel and join the worker before clearing/switching its scope.

- RuntimeLifecycle owns one process-lifetime network subscription. Network validation is a recovery hint for an unavailable read lease, not proof of cloud liveness; backgrounding never registers another callback or starts recovery work. Foreground conversation auto-reconnect may also invoke `CatalogRepository.recoverConnection(requireUnavailablePhase = false)` for an unusable (`FAILED`/`STOPPED`/absent) or `catalog_limit` lease. Both paths preserve a matching STARTING, READY or SUSPENDED lease while its runtime owns transient read/grant retries, and re-select an `E2EE` workspace only while the opt-in Rust runtime is selected. A terminal metadata `catalog_limit` failure ends the metadata watcher even when the WebView remains READY, so a foreground/network hint may replace that lease. Later transient failures must not overwrite that terminal recovery reason within the same generation. Otherwise replace only an absent or unusable lease.
