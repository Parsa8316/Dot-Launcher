# Dot Launcher 2.0.0 — Architecture & Engineering Reference

**Package / Application ID:** `com.dotlauncher.app` (`namespace = "com.example"`)  
**Version:** `2.0.0` (`versionCode = 7`)  
**SDK:** `minSdk = 24`, `targetSdk = 36`, Kotlin + Jetpack Compose + Material 3 + Room (v3) + DataStore + ProfileInstaller

---

## 1. Architecture Overview

Dot Launcher 2.0.0 builds directly on the verified v1.5.2 MVVM / Repository / StateFlow architecture without introducing background services, network permissions, Usage Access, Accessibility Services, or heavy third-party frameworks.

### Subsystem Map
- **Preferences (`LauncherPreferencesRepository` / `PreferencesBackupStore`, DataStore):** Theme, accent palette, Dynamic Color, Home/Drawer grid density, icon size, clock/date toggles, configurable Dock slot count (`3..6`), Dock pins, Drawer Favorites (`<= 12`), Hidden apps, customizable Home gestures (`swipeUpAction`, `swipeDownGestureAction`, `doubleTapAction`, plus per-slot `LAUNCH_APP` component keys), selected Icon Pack package, Notification Dots opt-in flag, active Home page ID, and legacy migration flags.
- **Home Workspace (`WorkspaceDatabase` v3 + `RoomWorkspaceRepository`, Room):** Persistent multi-page Home layout (`home_pages`), unified ordered items (`workspace_items`: `APP`, `FOLDER`, `WIDGET`), folder memberships (`folder_apps`), and single-row durable rollback journal (`restore_journal`). Explicit non-destructive migrations (`MIGRATION_1_2`, `MIGRATION_2_3`) remain intact with zero destructive fallback.
- **App Discovery & Icons (`AndroidAppRepository`, `AppIconCache`, `IconPackManager`):** `LauncherApps`-backed app index with pre-normalized `normalizedLabel` and `normalizedPackageName`, single-lock 8 MB byte-budgeted LRU `AppIconCache` with `(packageRevision, cacheGeneration)` tokens, and Nova/ADW/Apex/Go `appfilter.xml` icon pack discovery.
- **Native App Widgets (`LauncherAppWidgetHost`, `AndroidWidgetHostBridge`, `WidgetFlowController`):** Lifecycle-scoped `AppWidgetHost` (`onStart()` / `onStop()`), Bundle-persisted `PendingWidgetBindRequest` across Activity recreation, container-measured `updateAppWidgetSize()`, and deterministic `deleteAppWidgetId()` cleanup.
- **Optional Notification Dots (`DotNotificationListenerService`, `NotificationDotStore`):** Opt-in, disabled-by-default, zero-retention when off, in-memory `(packageName, notificationKey)` counts only, with live snapshot sync when enabled on an already-connected service.
- **Local Backup & Restore (`LauncherBackupManager`):** Zero-permission SAF JSON export/import (`schemaVersion = 2`, backward-compatible with `schemaVersion = 1`) backed by v1.5.2's coordinated rollback journal and `StartupRecoveryState` startup gate.
- **Performance & Benchmarking (`:benchmark` module + `androidx.profileinstaller`):** Standalone `com.android.test` Macrobenchmark & Baseline Profile module targeting `:app`'s non-debuggable `benchmark` build type.

---

## 2. v2.0 Feature Subsystems

### 2.1 Advanced Home Gesture Customization
- **Model (`LauncherModels.kt`):**
  - `HomeGestureSlot`: `SWIPE_UP`, `SWIPE_DOWN`, `DOUBLE_TAP`.
  - `HomeGestureAction`: `NONE`, `OPEN_APP_DRAWER`, `QUICK_SEARCH`, `OPEN_NOTIFICATIONS`, `RETURN_HOME`, `OPEN_SETTINGS`, `OPEN_CUSTOMIZE`, `OPEN_PAGE_MANAGER`, `LAUNCH_APP`.
- **Gesture Detection (`GestureContainer.kt`):**
  - Vertical swipe detection on empty Home space dispatches `onSwipeUp` / `onSwipeDown`.
  - Optional `onDoubleTapHome` is only registered when `doubleTapAction != HomeGestureAction.NONE`, ensuring **zero double-tap disambiguation latency** for single taps when Double Tap is disabled (`NONE`).
- **Dispatch & Safety (`LauncherViewModel.handleHomeGesture`):**
  - Routes each slot cleanly without hidden Android APIs or Accessibility Services.
  - `LAUNCH_APP` resolves the target component against installed apps; if uninstalled, `handlePackageRemoved()` automatically prunes stale gesture component references from DataStore.
  - Legacy `swipeDownAction` remains bidirectionally synced with `swipeDownGestureAction` for backward compatibility.
- **Settings UI (`SettingsScreen.kt`, `WorkspaceDialogs.kt`):**
  - Single-dialog host (`GestureActionPickerContent` + `GestureAppPickerContent` with header search toggle) prevents double-dialog churn and unwanted automatic keyboard popups when selecting a target app.

### 2.2 Improved App Drawer
- **Pre-Normalized Search (`AppInfo.normalizedPackageName`):** Instant filtering checks both `normalizedLabel` and `normalizedPackageName` without per-keystroke allocations.
- **Back-Clears-Search-First (`LauncherViewModel.onBackPressed`):** Pressing Back while the Drawer has a non-empty search query clears the query first; pressing Back again exits the Drawer to Home.
- **Alphabetical Section Headers & Rail Mapping (`AppDrawerScreen.kt`):**
  - Both Grid and List modes group apps under explicit alphabetical `SectionHeader` entries (`A`–`Z`, `#`) when not searching.
  - The fast alphabetical index rail maps each letter to its exact header item index in `LazyVerticalGrid` / `LazyColumn`.
- **Privacy-First User-Managed Favorites (`favoriteDrawerComponents`):**
  - Users explicitly pin/unpin up to `MAX_DRAWER_FAVORITES = 12` apps via the App Action Sheet (zero Usage Access permission, zero usage telemetry).
  - Rendered as a horizontal strip above the alphabetical index when search is empty, with automatic pruning on package uninstall.
- **Query-Aware Empty State:** Empty search results offer a one-tap **Clear Search** reset pill; truly empty discovery offers **Retry Discovery**.

### 2.3 Flexible Persistent Dock
- Configurable `SUPPORTED_DOCK_SLOTS = 3..6` (`default = 5`) persisted in DataStore and Backup Schema v2.
- `FavoritesDock` uses `BoxWithConstraints` to adapt icon and slot sizing across 3–6 slots and compact/medium/expanded widths while preserving `>= 48dp` interactive targets.
- Edit Mode reveals inline reorder (`<` / `>`) and remove (`×`) controls backed by `LauncherViewModel.reorderDockApps()` and `togglePinToDock()`.

### 2.4 Widget Reliability Improvements
- **Recreation-Safe Bind/Configure (`PendingWidgetBindRequest`):** `toBundle()` / `fromBundle()` serializes active bind/configure metadata into `MainActivity.onSaveInstanceState()`, restoring pending requests after Activity recreation so an in-flight system widget bind or configure activity never leaks an `appWidgetId` or silently drops the widget.
- **Real Measured Widget Sizing (`WidgetHostCard`):** Wraps `AndroidView` in `BoxWithConstraints` and passes actual measured `maxWidth` / `maxHeight` dp bounds to `AppWidgetHostView.updateAppWidgetSize()`, keyed on `(widget.appWidgetId, widget.providerComponent)` for clean view recycling.

### 2.5 Accessibility, RTL & Localization
- Added explicit Compose semantics across Home, Drawer, Dock, Folders, and Settings (`heading()` on section headers, `selected` on active tabs/options, `Role.Switch` on toggles, `Role.Tab` on page indicators, `Role.Button` on action controls).
- Enforced `minimumInteractiveComponentSize()` (`>= 48dp`) on interactive banners, pills, dialog actions, and dock/folder controls.
- `FolderOverlayDialog` supports vertical scrolling for `1.5x` font scales and compact viewports.
- Automated test `localization_englishAndPersianStringKeysHaveExactParity` verifies 1:1 XML key parity between `res/values/strings.xml` and `res/values-fa/strings.xml`.

---

## 3. Backup & Restore Schema v2 & v1.5.2 Recovery Guarantees

- **Schema Versioning:**
  - `BACKUP_SCHEMA_VERSION = 2` (exports all v1.5.x fields plus `dockSlotCount`, `swipeUpAction`, `swipeDownGestureAction`, `doubleTapAction`, `swipeUpAppComponent`, `swipeDownAppComponent`, `doubleTapAppComponent`, and `favoriteDrawerComponents`).
  - `MIN_SUPPORTED_BACKUP_SCHEMA_VERSION = 1`: v1.5.x backups import cleanly, mapping legacy `swipeDownAction` into `swipeDownGestureAction` and applying safe v2.0 defaults (`dockSlotCount = 5`, `swipeUpAction = OPEN_APP_DRAWER`, `doubleTapAction = NONE`, `favoriteDrawerComponents = emptyList()`).
  - Strict validation rejects out-of-range `dockSlotCount` (`< 3` or `> 6`), unknown gesture enum values, oversized payloads (`> 2 MB`), or malformed structures **before mutating Room or DataStore**.
- **Unchanged v1.5.2 Recovery Invariants:**
  - Room `restore_journal` (`journalSchemaVersion = 1`) persists pre-restore workspace and preferences before mutation.
  - Rollback restores and verifies DataStore first, then restores Room and clears `restore_journal` **only** when both stores verify cleanly; partial rollback failures or corrupted/unsupported journals preserve `restore_journal` intact.
  - `LauncherViewModel` gates initial seeding, legacy migration, and all mutations behind `StartupRecoveryState.Ready`, displaying the blocking localized `StartupRecoveryOverlay` with safe retry on `RecoveryFailed`.

---

## 4. Performance Engineering & Hardened CI

### 4.1 Macrobenchmark & Baseline Profile Module (`:benchmark`)
- `app/build.gradle.kts` adds `androidx.profileinstaller:1.4.1` and a non-debuggable `benchmark` build type (`initWith(release)`, `isDebuggable = false`, signed with standard debug key for local/device benchmarking) while keeping the existing commented `signingConfigs` and `debug`/`release` configurations intact.
- `:benchmark` (`com.android.test`, `targetProjectPath = ":app"`) provides:
  - `StartupBenchmark` (Cold & Warm `StartupTimingMetric` across `CompilationMode.None()` and `CompilationMode.Partial()`).
  - `LauncherInteractionBenchmark` (`FrameTimingMetric` covering Home page swiping, App Drawer open/scroll, and Settings scroll).
  - `BaselineProfileGenerator` (`BaselineProfileRule` exercising Home, Drawer, and Settings startup/CUJ paths).
- Compiled and verified via `./gradlew :benchmark:assembleBenchmark`; physical-device execution is documented in `BENCHMARKING.md`.

### 4.2 Hardened CI Workflow (`.github/workflows/build-debug.yml`)
- Top-level least-privilege default: `permissions: contents: read`.
- **`build-and-test` job** (runs on pushes, PRs, and `workflow_dispatch`):
  - Zero access to release signing secrets or `contents: write`.
  - Runs `./gradlew :app:testDebugUnitTest :app:lint :app:assembleDebug :app:assembleRelease :benchmark:assembleBenchmark --no-daemon`.
  - Uploads Debug APK, unsigned Release APK, and test/lint reports as workflow artifacts.
- **`release` job** (strictly tag-only `startsWith(github.ref, 'refs/tags/v')`, `needs: build-and-test`):
  - Isolated `permissions: contents: write`.
  - Decodes keystore and signs/publishes GitHub Releases only for explicit version tags.
