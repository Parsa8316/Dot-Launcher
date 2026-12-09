# Dot Launcher 1.5.2 — Architecture & Engineering Reference

> **Note:** This document describes the v1.5.2 baseline. For the current v2.0.0 architecture (advanced gestures, Drawer favorites & section headers, flexible 3–6 slot Dock, widget state persistence, Backup Schema v2, `:benchmark` Macrobenchmark module, and hardened CI), see [`ARCHITECTURE_V2_0.md`](ARCHITECTURE_V2_0.md).

**Package / Application ID:** `com.dotlauncher.app` (`namespace = "com.example"`)  
**Version:** `1.5.2` (`versionCode = 6`)  
**SDK:** `minSdk = 24`, `targetSdk = 36`, Kotlin + Jetpack Compose + Material 3 + Room + DataStore

---

## 1. High-Level Architecture

Dot Launcher 1.5.2 extends the v1.2.0 unidirectional MVVM architecture with five modular subsystems hardened for data safety, privacy, and crash recovery while keeping hot UI paths isolated from unnecessary recompositions:

- **Preferences (`LauncherPreferencesRepository` / `PreferencesBackupStore`, DataStore):** Theme, accent palette, Dynamic Color, grid/icon/clock/gesture settings, Dock pins, Hidden apps, selected Icon Pack package, Notification Dots toggle, active Home page ID, and legacy migration flags.
- **Home Workspace (`WorkspaceDatabase` + `RoomWorkspaceRepository`, Room):** Persistent multi-page Home layout, Home Folders, Native App Widget placements, and the durable `restore_journal` table.
- **App Discovery & Icons (`AndroidAppRepository`, `AppIconCache`, `IconPackManager`):** `LauncherApps`-backed app index, single-lock 8 MB byte-budgeted LRU icon cache with `(packageRevision, cacheGeneration)` tokens, and standard Nova/ADW `appfilter.xml` icon pack loader.
- **Native App Widgets (`LauncherAppWidgetHost`, `AndroidWidgetHostBridge`, `WidgetFlowController`):** Lifecycle-safe `AppWidgetHost` integration with deterministic ID allocation/cleanup and bind/configure orchestration.
- **Optional Notification Dots (`DotNotificationListenerService`, `NotificationDotStore`):** Strictly opt-in, privacy-preserving, in-memory unread dot counters with zero-retention disabled state and connected-service synchronization.
- **Local Backup & Restore (`LauncherBackupManager`):** Zero-permission Storage Access Framework (SAF) versioned JSON export/import with strict pre-mutation validation and durable two-phase rollback coordination across Room and DataStore.

---

## 2. Phase A — Room Workspace Schema & Migrations

### Database Schema (`WorkspaceDatabase`, version `3`)

| Table | Primary Key | Foreign Keys / Indexes | Purpose |
|---|---|---|---|
| `home_pages` | `id` (auto) | `sortOrder` | Ordered Home pages (`title`, `sortOrder`). At least 1 page is always preserved; deleting the last remaining page is rejected in both repository and UI. |
| `workspace_items` | `id` (auto) | `FK(pageId -> home_pages.id ON DELETE CASCADE)`, indices `(pageId, sortOrder)`, `(componentKey)`, `(appWidgetId)` | Unified ordered items on each page: `APP`, `FOLDER`, or `WIDGET`. Stores widget metadata (`appWidgetId`, `widgetProvider`, `widgetLabel`, `colSpan`, `rowSpan`, `needsRebind`). |
| `folder_apps` | `id` (auto) | `FK(folderId -> workspace_items.id ON DELETE CASCADE)`, indices `(folderId, sortOrder)`, `(componentKey)` | Ordered apps belonging to a `FOLDER` item. |
| `restore_journal` | `id` (`1`) | — | Single-row durable rollback journal persisted atomically inside SQLite during backup restore (`phase`, pre-restore exact workspace JSON with bound widget IDs, pre-restore/target preferences JSON, previous widget IDs CSV). |

### Migrations
- **Room `MIGRATION_1_2`:** Explicit non-destructive SQL migration adding `widgetLabel TEXT` and `needsRebind INTEGER NOT NULL DEFAULT 0` to `workspace_items` so existing v1 databases upgrade cleanly without `fallbackToDestructiveMigration()`.
- **Room `MIGRATION_2_3`:** Explicit non-destructive SQL migration creating `restore_journal` without modifying any existing user workspace tables.
- **One-Time Legacy DataStore Migration (`migrateLegacyHomeIfNeeded`):** Runs inside a single Room `withTransaction` block and is strictly gated behind verified startup recovery (`StartupRecoveryState.Ready`). Neither legacy migration nor initial default workspace seeding can run before recovery succeeds or while recovery is blocked/failed. If no pages exist yet after recovery completes, creates Page 1 (`Home`) and imports deduplicated `homePinnedComponents` from DataStore while preserving Dock pins and hidden apps untouched. Subsequent calls are strictly idempotent no-ops.

### Invariants Enforced Atomically
- Duplicate app placement across Home pages, Home folders, and Dock is prevented (`addAppToPage`, `addAppToFolder`, `mergeAppsIntoFolder`, `deleteFolder`).
- **Safe Transactional Folder Deletion (`deleteFolder`):** When `releaseAppsToPage = true`, computes the exact set of non-duplicate apps to restore and verifies capacity against `MAX_ITEMS_PER_PAGE - (pageItems.size - 1)` (preserving `MAX_ITEMS_PER_PAGE = 32`) *before* executing any delete or insert inside `database.withTransaction`. If the page cannot fit every restored app, the transaction aborts with `WorkspaceResult.LimitReached`, zero database rows change, the folder remains open, and `FolderOverlayDialog` displays a localized inline error banner (`folder_error_banner`). On success, the folder is deleted and released apps are spliced into the folder's original position preserving both page order and folder member order. Explicit destructive deletion (`releaseAppsToPage = false`) removes the folder without releasing its apps.
- Uninstalling an app automatically prunes matching `APP` items and `folder_apps` rows (`handlePackageRemoved`) and marks widgets from the removed package as `needsRebind = true` while returning orphaned widget IDs for host cleanup.
- Moving apps across pages, reordering items/pages, and deleting a page (re-homing its non-widget items or clearing them safely while releasing widget IDs) execute inside Room transactions.

---

## 3. Phase B — Native Android App Widgets

### Lifecycle & Host Management
- `LauncherAppWidgetHost` (`HOST_ID = 1024`) is owned at the activity/bridge layer via `AndroidWidgetHostBridge`.
- `MainActivity.onStart()` invokes `widgetHostBridge.startListening()`; `MainActivity.onStop()` invokes `widgetHostBridge.stopListening()`. No widget host listening occurs while the launcher is backgrounded.
- `MultiPageHomeWorkspace` uses `HorizontalPager(beyondViewportPageCount = 0)` so only the active page mounts its `AppWidgetHostView` instances.

### Allocation, Bind, Configure & Guaranteed Cleanup (`WidgetFlowController`)
1. User selects a provider in `WidgetPickerScreen` (populated from `AppWidgetManager.installedProviders`, filtered and grouped cleanly).
2. `WidgetFlowController.beginAddWidget()` allocates a fresh `appWidgetId`.
3. Attempts `bindAppWidgetIdIfAllowed(appWidgetId, provider)`.
   - If `false`, launches `AppWidgetManager.ACTION_APPWIDGET_BIND` via `ActivityResultContracts.StartActivityForResult()`.
   - On denial/cancel/activity error, immediately calls `deleteAppWidgetId(appWidgetId)` and clears pending state.
4. Once bound, if the provider declares a `configure` activity, launches `startAppWidgetConfigureActivityForResult(...)`.
   - On `RESULT_CANCELED` or failure, immediately calls `deleteAppWidgetId(appWidgetId)`.
5. Only after bind (and optional configuration) succeed is the `WIDGET` row inserted into Room with `needsRebind = false`.
6. Deleting a widget (or deleting a page containing widgets, or replacing the workspace during backup restore) deletes every bound `appWidgetId` via `deleteAppWidgetId(...)`.
7. **Restore / Missing Provider Placeholders:** Widgets imported from backups are stored with `appWidgetId = INVALID_APPWIDGET_ID` and `needsRebind = true`. `WidgetHostCard` renders a clean placeholder with one-tap **Rebind** (running the real bind + configure flow and updating the existing Room item in place) or **Remove**.

---

## 4. Phase C — Standard Icon Packs & Cache Invalidation

### Discovery & Parsing
- `AndroidManifest.xml` declares `<queries>` intents for standard launcher icon pack actions (`org.adw.launcher.THEMES`, `com.novalauncher.THEME`, `com.gau.go.launcherex.theme`, `com.anddoes.launcher.THEME`).
- `IconPackManager` discovers installed packs via `PackageManager` and parses `res/xml/appfilter.xml` (with fallback to `assets/appfilter.xml`) using `AppFilterParser`.
- `AppFilterParser` safely handles malformed XML, `ComponentInfo{pkg/cls}` entries, relative `.Activity` class names, and package-level fallback mappings without crashing on non-standard packs.

### Icon Fidelity & Cache Safety
- Original colorful icons are preserved by default; optional `Monochrome Icons` still applies as a separate user-controlled visual filter.
- If the active icon pack does not map an app or its drawable fails to load, `AndroidAppRepository` falls back cleanly to the app's original system icon.
- Switching icon packs or uninstalling the currently active icon pack updates `IconPackManager` (falling back to system default on uninstall) and calls `AppRepository.clearIconCache()`, which atomically empties `AppIconCache`, increments the monotonic global `cacheGeneration`, and cancels obsolete in-flight decodes so stale icons can never repopulate the cache.

---

## 5. Phase D — Optional Notification Dots & Privacy

- **Disabled by default:** `LauncherPreferences.notificationDotsEnabled = false`.
- **Android Permission Model:** Declares `DotNotificationListenerService` with `android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"`. Does **not** request `POST_NOTIFICATIONS`, SMS, call log, or storage permissions.
- **Privacy Guarantee:** `DotNotificationListenerService` inspects **only** `StatusBarNotification.packageName` and `StatusBarNotification.key` (plus ongoing / group-summary flags for filtering). It **never** reads, stores, caches, exports, or logs notification titles, text, ticker content, extras, actions, or sender names.
- **Zero-Retention Disabled State:** Whenever Notification Dots are disabled (or Android Notification Access is revoked), `NotificationDotStore` immediately clears both its internal `keysByPackage` map and published `activeCounts` (`emptyMap()`). Both `DotNotificationListenerService` and `NotificationDotStore` fast-path ignore all incoming posted/removed/snapshot events while disabled so zero notification metadata is retained in memory and re-enabling can never resurrect stale events received while disabled.
- **Connected-Service Live Synchronization:** `DotNotificationListenerService` registers an `ActiveNotificationSnapshotProvider` on `onListenerConnected()` and detaches it on `onListenerDisconnected()` / `onDestroy()`. When the user enables Notification Dots while the listener service is already bound, `NotificationDotStore.setEnabled(true)` immediately performs a one-shot snapshot pull outside the lock—without restarting the service or introducing polling loops—so existing active notifications appear immediately.
- **Battery Transparency:** Settings clearly states that Notification Dots are optional and require Android Notification Access; see `BENCHMARKING.md` §2 for the system-binding power note.

---

## 6. Phase E — Local Backup & Restore (SAF) & Coordinated Recovery

- **Zero Storage Permissions:** Uses `ActivityResultContracts.CreateDocument("application/json")` for export and `ActivityResultContracts.OpenDocument()` for import.
- **Versioned JSON Schema (`schemaVersion = 1`):** Serialized via `org.json.JSONObject` / `JSONArray` (zero reflection/ProGuard risk) containing `schemaVersion`, `appVersion`, `exportedAtEpochMs`, `preferences`, `pages` (with nested `items` and folder `apps`).
- **Pre-Mutation Validation:**
  - Enforces a hard **2 MB** (`MAX_BACKUP_SIZE_BYTES = 2 * 1024 * 1024`) input cap before decoding.
  - Rejects unknown/unsupported `schemaVersion`, malformed JSON, missing/empty pages, unknown item types, invalid widget spans, or corrupted fields **before touching Room or DataStore**.
- **Journal-Based Compensating Recovery Across Room & DataStore (`restore_journal`):**
  - **Honest Cross-Store Atomicity Note:** Android Room (SQLite) and Jetpack DataStore (protobuf file) are separate persistence systems and **do not** share a true cross-store ACID transaction. Instead, `LauncherBackupManager` implements a durable journal-based compensating transaction with verified rollback and strict startup gating:
    1. **Phase 0a (Pre-check existing journal):** Inspects `restore_journal` before mutating either store. If a valid pending journal exists from an interrupted restore, recovers it first; if a corrupted or unrecoverable journal exists, aborts immediately without overwriting it (`recoveryPending = true`).
    2. **Phase 0b (Capture before-images):** Reads the exact pre-restore `WorkspaceSnapshot` (including exact page/item IDs and live bound `appWidgetId`s) and pre-restore `LauncherPreferences`, encoding them with explicit `journalSchemaVersion = 1`.
    3. **Phase 1 (Room atomic transaction):** Replaces the Room workspace and persists the singleton `RestoreJournalEntity` (`phase = ROOM_COMMITTED`) inside one SQLite `withTransaction`. If Room fails, DataStore and bound widget IDs remain untouched.
    4. **Phase 2 (DataStore commit & read-back verification):** Applies restored preferences to DataStore and reads them back to verify equivalence. If DataStore commit or verification fails, runs `executeCoordinatedRollback(...)`.
    5. **Phase 3 (Finalize):** Clears `restore_journal` and verifies it is removed. If clearing fails, runs `executeCoordinatedRollback(...)`.
    6. **Phase 4 (Widget host cleanup):** Returns `previousWidgetIdsToRelease` **only** when Phases 1–3 all succeed and verify; `MainActivity` invokes `widgetHostBridge.deleteAppWidgetId()` strictly on `BackupRestoreResult.Success`.
  - **Coordinated Rollback Ordering & Journal Preservation (`executeCoordinatedRollback`):**
    1. Attempts DataStore rollback first and verifies read-back equivalence, explicitly tracking success or failure without swallowing errors.
    2. Attempts Room rollback via `RoomWorkspaceRepository.rollbackRestoreToSnapshot(snapshot, clearJournal = dataStoreRestored)`:
       - When DataStore succeeded and verified, Room restores the exact workspace, verifies in-transaction row equivalence, and clears `restore_journal` inside the same SQLite transaction.
       - When DataStore rollback failed, Room still restores the previous workspace (minimizing divergence) while passing `clearJournal = false` so **`restore_journal` is guaranteed preserved intact**.
       - If Room rollback fails, SQLite rolls back the transaction, leaving `restore_journal` intact.
    3. Reports `VerifiedComplete` **only** when both DataStore and Room succeeded, passed post-commit verification, and `restore_journal` is confirmed cleared. Otherwise returns an explicit incomplete failure (`DATASTORE_ROLLBACK_FAILED`, `ROOM_ROLLBACK_FAILED`, `BOTH_STORES_ROLLBACK_FAILED`, or `VERIFICATION_FAILED`) with sanitized stage + exception class diagnostics (zero sensitive user data) and `restore_journal` preserved for idempotent retry.
  - **Strict Journal Validation & Non-Destructive Legacy Support (`parseAndValidateJournal`):**
    - Validates singleton ID, phase (`ROOM_COMMITTED`), widget ID CSV tokens, `journalSchemaVersion`, required workspace/page/item/folder/widget fields, ID uniqueness, widget rebind consistency, required preference fields, and `activeHomePageId` consistency.
    - Legacy v1.5.1 journals lacking `journalSchemaVersion` are adapted non-destructively in memory without modifying the stored database row; any unknown/future `journalSchemaVersion` or phase returns `UNSUPPORTED_JOURNAL_VERSION`.
    - **Corrupted, incomplete, or unsupported journals are NEVER automatically deleted or overwritten.** They are preserved in `restore_journal` for diagnostics or future recovery.
  - **Startup Recovery Gate (`StartupRecoveryState` & `StartupRecoveryOverlay`):**
    - `LauncherViewModel` starts in `StartupRecoveryState.Checking` (serialized via `recoveryMutex`) and transitions `startupRecoveryCompleted = true` / `StartupRecoveryState.Ready` **only** when `recoverInterruptedRestoreIfNeeded()` returns `NoPendingRecovery` or `RolledBackInterruptedRestore`.
    - While in `Checking` or `Failed`, `LauncherViewModel` blocks initial default seeding, legacy DataStore migration, icon-pack fallback writes, backup restores, settings resets, and all workspace/preference mutations so asynchronous startup tasks cannot race with or overwrite an unrecovered state.
    - On `RecoveryFailed` (or an incomplete live rollback leaving `recoveryPending = true`), `LauncherRoot` renders a blocking localized `StartupRecoveryOverlay` (English + Persian RTL) explaining that recovery is required and that the journal was preserved, with a safe single-flight **Retry Recovery** button.
  - **Residual Limitations (Honesty):**
    - Because Room and DataStore cannot commit atomically together, an OS kill or disk I/O failure between stores requires startup rollback recovery on the next launch.
    - If a `restore_journal` row is corrupted on disk or written by a newer unsupported version, automatic retry cannot repair it; the launcher stays safely blocked and preserves the journal rather than silently wiping user recovery data.
- **Safe Application Semantics:**
  - Uninstalled apps referenced in Home pages, folders, Dock, or Hidden lists are skipped cleanly (non-fatal warnings reported in `BackupRestoreResult`).
  - Missing icon pack package falls back automatically to System Default (`null`).
  - Widgets imported from backup files are **never** restored with raw `appWidgetId` integers from another device/install; they are always created as unbound placeholders (`appWidgetId = INVALID_APPWIDGET_ID`, `needsRebind = true`).

---

## 7. Battery & Performance Architecture

- Zero network permissions (`INTERNET`, `ACCESS_NETWORK_STATE` removed).
- Zero storage permissions; zero `WorkManager` jobs; zero wake locks.
- Passive receivers + `AppWidgetHost` strictly bound to `onStart()` / `onStop()`.
- `HorizontalPager(beyondViewportPageCount = 0)` keeps offscreen Home pages uncomposed.
- Single-active `appfilter.xml` map + 8 MB byte-budgeted `AppIconCache` + `onTrimMemory` integration.
- Pure AMOLED `#000000` default dark surface and animation-scale-aware short transitions.

---

## 8. Physical-Device Verification Checklist (Deferred Until Release Testing)

1. Install signed Release APK (`com.dotlauncher.app`, `1.5.2`) on Android 12–15 device and set as default Home app.
2. Verify upgrade from v1.2.0, v1.5.0, and v1.5.1 preserves Home pages/pins, folders, widgets, Dock, Hidden apps, theme/accent/Dynamic Color, and grid settings via explicit Room migrations (`MIGRATION_1_2` and `MIGRATION_2_3`).
3. Create/rename/reorder/delete pages, drag/group apps into folders, attempt deleting a folder on a nearly full page (31 standalone + 1 folder of 2 apps) to verify the inline error banner keeps the folder intact with zero app loss, and verify Dock stays global across pages.
4. Add resizable and configurable App Widgets (e.g., Calendar, Clock, Weather); cancel bind/configure dialogs to confirm zero leaked widget IDs; resize and remove widgets; background/resume launcher to confirm clean `startListening()`/`stopListening()`.
5. Install a Nova/ADW-compatible icon pack, apply it, verify immediate icon refresh across Home/Folders/Dock/Drawer, uninstall the pack, and verify automatic fallback to system icons.
6. Keep Notification Dots OFF and verify zero bound services; grant Notification Access while keeping toggle OFF, verify zero dots/memory retention; toggle ON and verify currently active notifications appear immediately without restarting the service; toggle OFF or revoke permission and verify immediate reset.
7. Export a backup JSON via SAF, modify layout, restore the JSON, confirm preferences/pages/folders restore accurately, missing apps are skipped safely, and widgets appear as rebindable placeholders.
8. Run `BENCHMARKING.md` §4 commands and record real device metrics in §5.
