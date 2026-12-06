# Dot Launcher 1.5.0 — Architecture & Engineering Reference

**Package / Application ID:** `com.dotlauncher.app` (`namespace = "com.example"`)  
**Version:** `1.5.0` (`versionCode = 4`)  
**SDK:** `minSdk = 24`, `targetSdk = 36`, Kotlin + Jetpack Compose + Material 3 + Room + DataStore

---

## 1. High-Level Architecture

Dot Launcher 1.5.0 extends the v1.2.0 unidirectional MVVM architecture with five modular subsystems while keeping hot UI paths isolated from unnecessary recompositions:

- **Preferences (`LauncherPreferencesRepository`, DataStore):** Theme, accent palette, Dynamic Color, grid/icon/clock/gesture settings, Dock pins, Hidden apps, selected Icon Pack package, Notification Dots toggle, active Home page ID, and legacy migration flags.
- **Home Workspace (`WorkspaceDatabase` + `RoomWorkspaceRepository`, Room):** Persistent multi-page Home layout, Home Folders, and Native App Widget placements.
- **App Discovery & Icons (`AndroidAppRepository`, `AppIconCache`, `IconPackManager`):** `LauncherApps`-backed app index, single-lock 8 MB byte-budgeted LRU icon cache with `(packageRevision, cacheGeneration)` tokens, and standard Nova/ADW `appfilter.xml` icon pack loader.
- **Native App Widgets (`LauncherAppWidgetHost`, `AndroidWidgetHostBridge`, `WidgetFlowController`):** Lifecycle-safe `AppWidgetHost` integration with deterministic ID allocation/cleanup and bind/configure orchestration.
- **Optional Notification Dots (`DotNotificationListenerService`, `NotificationDotStore`):** Strictly opt-in, privacy-preserving, in-memory unread dot counters.
- **Local Backup & Restore (`LauncherBackupManager`):** Zero-permission Storage Access Framework (SAF) versioned JSON export/import with strict pre-mutation validation.

---

## 2. Phase A — Room Workspace Schema & Migrations

### Database Schema (`WorkspaceDatabase`, version `2`)

| Table | Primary Key | Foreign Keys / Indexes | Purpose |
|---|---|---|---|
| `home_pages` | `id` (auto) | `sortOrder` | Ordered Home pages (`title`, `sortOrder`). At least 1 page is always preserved; deleting the last remaining page is rejected in both repository and UI. |
| `workspace_items` | `id` (auto) | `FK(pageId -> home_pages.id ON DELETE CASCADE)`, indices `(pageId, sortOrder)`, `(componentKey)`, `(appWidgetId)` | Unified ordered items on each page: `APP`, `FOLDER`, or `WIDGET`. Stores widget metadata (`appWidgetId`, `providerComponent`, `widgetLabel`, `colSpan`, `rowSpan`, `needsRebind`). |
| `folder_apps` | `(folderItemId, componentKey)` | `FK(folderItemId -> workspace_items.id ON DELETE CASCADE)`, index `(folderItemId, sortOrder)` | Ordered apps belonging to a `FOLDER` item. |
| `workspace_meta` | `key` | — | Metadata flags (including idempotent `legacy_migration_v1_done` guard). |

### Migrations
- **Room `MIGRATION_1_2`:** Explicit non-destructive SQL migration adding `widgetLabel TEXT` and `needsRebind INTEGER NOT NULL DEFAULT 0` to `workspace_items` so existing v1 databases upgrade cleanly without `fallbackToDestructiveMigration()`.
- **One-Time Legacy DataStore Migration (`migrateLegacyHomePinsIfNeeded`):** Runs inside a single Room `withTransaction` block. If `legacy_migration_v1_done` is absent and no pages exist yet, creates Page 1 (`Home`) and imports deduplicated `homePinnedComponents` from DataStore while preserving Dock pins and hidden apps untouched. Subsequent calls are strictly idempotent no-ops.

### Invariants Enforced Atomically
- Duplicate app placement across Home pages and Home folders is prevented (`addAppToPage`, `addAppToFolder`, `groupAppsIntoFolder`).
- Uninstalling an app automatically prunes matching `APP` items and `folder_apps` rows (`pruneUninstalledPackages`) while preserving valid folders or safely dissolving empty folders on removal.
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
- **Privacy Guarantee:** `DotNotificationListenerService` inspects **only** `StatusBarNotification.packageName` and `StatusBarNotification.key`. It **never** reads, stores, caches, exports, or logs notification titles, text, ticker content, extras, actions, or sender names.
- **In-Memory Only:** `NotificationDotStore` tracks `Map<String, Set<String>>` in memory and exposes `StateFlow<Map<String, Int>>` (`packageName -> activeCount`). Toggling Notification Dots off or revoking Notification Access immediately clears all counts and suppresses badges across Home apps, Home folders (aggregated count), Dock, and App Drawer.
- **Battery Transparency:** Settings clearly states that Notification Dots are optional and require Android Notification Access; see `BENCHMARKING.md` §2 for the system-binding power note.

---

## 6. Phase E — Local Backup & Restore (SAF)

- **Zero Storage Permissions:** Uses `ActivityResultContracts.CreateDocument("application/json")` for export and `ActivityResultContracts.OpenDocument()` for import.
- **Versioned JSON Schema (`schemaVersion = 1`):** Serialized via `org.json.JSONObject` / `JSONArray` (zero reflection/ProGuard risk) containing `schemaVersion`, `appVersion`, `exportedAtEpochMs`, `preferences`, `pages` (with nested `items` and folder `apps`).
- **Pre-Mutation Validation:**
  - Enforces a hard **2 MB** (`MAX_BACKUP_BYTES = 2 * 1024 * 1024`) input cap before decoding.
  - Rejects unknown/unsupported `schemaVersion`, malformed JSON, missing/empty pages, unknown item types, invalid widget spans, or corrupted fields **before touching Room or DataStore**.
- **Safe Application Semantics:**
  - Uninstalled apps referenced in Home pages, folders, Dock, or Hidden lists are skipped cleanly (non-fatal warnings reported in `BackupRestoreResult`).
  - Missing icon pack package falls back automatically to System Default (`null`).
  - Widgets are **never** restored with raw `appWidgetId` integers from another device/install; they are always created as unbound placeholders (`appWidgetId = INVALID_APPWIDGET_ID`, `needsRebind = true`) and any previously bound host widget IDs on the device are cleaned up via `deleteAppWidgetId()`.
  - Workspace replacement runs atomically inside Room `withTransaction`, followed by atomic DataStore update via `applyRestoredPreferences`.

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

1. Install signed Release APK (`com.dotlauncher.app`, `1.5.0`) on Android 12–15 device and set as default Home app.
2. Verify upgrade from v1.2.0 preserves Home pins (migrated into Page 1), Dock, Hidden apps, theme/accent/Dynamic Color, and grid settings.
3. Create/rename/reorder/delete pages, drag/group apps into folders, launch/rename/remove folder apps, and verify Dock stays global across pages.
4. Add resizable and configurable App Widgets (e.g., Calendar, Clock, Weather); cancel bind/configure dialogs to confirm zero leaked widget IDs; resize and remove widgets; background/resume launcher to confirm clean `startListening()`/`stopListening()`.
5. Install a Nova/ADW-compatible icon pack, apply it, verify immediate icon refresh across Home/Folders/Dock/Drawer, uninstall the pack, and verify automatic fallback to system icons.
6. Keep Notification Dots OFF and verify zero bound services; then enable Notification Access + toggle ON, post/dismiss notifications, verify dots appear/clear on Home, Folders, Dock, and Drawer without leaking notification content.
7. Export a backup JSON via SAF, modify layout, restore the JSON, confirm preferences/pages/folders restore accurately, missing apps are skipped safely, and widgets appear as rebindable placeholders.
8. Run `BENCHMARKING.md` §4 commands and record real device metrics in §5.
