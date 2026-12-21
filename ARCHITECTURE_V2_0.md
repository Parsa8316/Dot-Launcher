# Dot Launcher 2.0.2 — Architecture & Engineering Reference

**Package / Application ID:** `com.dotlauncher.app` (`namespace = "com.example"`)  
**Version:** `2.0.2` (`versionCode = 9`)  
**SDK:** `minSdk = 24`, `targetSdk = 36`, Kotlin + Jetpack Compose + Material 3 + Room (v3) + DataStore + ProfileInstaller

---

## 1. Architecture Overview

Dot Launcher 2.0.2 builds directly on the verified v1.5.2 / v2.0.0 / v2.0.1 MVVM / Repository / StateFlow architecture without introducing background services, network permissions, Usage Access, Accessibility Services, or heavy third-party frameworks.

### Subsystem Map
- **Preferences (`LauncherPreferencesRepository` / `PreferencesBackupStore`, DataStore):** Theme, accent palette, Dynamic Color, Home/Drawer grid density, icon size, clock/date toggles, configurable Dock slot count (`3..6`), Dock pins, internal crash-recovery marker (`PENDING_DOCK_ROOM_CLEANUP_COMPONENTS`), Drawer Favorites (`<= 12`), Hidden apps, customizable Home gestures (`swipeUpAction`, `swipeDownGestureAction`, `doubleTapAction`, plus per-slot `LAUNCH_APP` component keys), selected Icon Pack package, Notification Dots opt-in flag, active Home page ID, and legacy migration flags.
- **Home Workspace (`WorkspaceDatabase` v3 + `RoomWorkspaceRepository`, Room):** Persistent multi-page Home layout (`home_pages`), unified ordered items (`workspace_items`: `APP`, `FOLDER`, `WIDGET`), folder memberships (`folder_apps`), and single-row durable rollback journal (`restore_journal`). Explicit non-destructive migrations (`MIGRATION_1_2`, `MIGRATION_2_3`) remain intact with zero destructive fallback.
- **App Discovery & Icons (`AndroidAppRepository`, `AppIconCache`, `IconPackManager`):** `LauncherApps`-backed app index with pre-normalized `normalizedLabel` and `normalizedPackageName`, single-lock 8 MB byte-budgeted LRU `AppIconCache` with `(packageRevision, cacheGeneration)` tokens, and Nova/ADW/Apex/Go `appfilter.xml` icon pack discovery.
- **Native App Widgets (`LauncherAppWidgetHost`, `AndroidWidgetHostBridge`, `WidgetFlowController`):** Lifecycle-scoped `AppWidgetHost` (`onStart()` / `onStop()`), unified Activity Result API (`widgetBindPermissionLauncher` & `widgetConfigureLauncher`), Bundle-persisted `PendingWidgetBindRequest` with explicit `PendingWidgetStage` and orphaned-ID cleanup, container-measured `updateAppWidgetSize()`, and deterministic `deleteAppWidgetId()` cleanup.
- **Optional Notification Dots (`DotNotificationListenerService`, `NotificationDotStore`):** Opt-in, disabled-by-default, zero-retention when off, in-memory `(packageName, notificationKey)` counts only, with live snapshot sync when enabled on an already-connected service.
- **Local Backup & Restore (`LauncherBackupManager`):** Zero-permission SAF JSON export/import (`schemaVersion = 2`, backward-compatible with `schemaVersion = 1`) backed by v1.5.2's coordinated rollback journal and `StartupRecoveryState` startup gate.
- **Performance & Benchmarking (`:benchmark` module + `androidx.profileinstaller`):** Standalone `com.android.test` Macrobenchmark & Baseline Profile module targeting `:app`'s non-debuggable `benchmark` build type, with `<profileable android:shell="true" />` scoped strictly to `app/src/benchmark/AndroidManifest.xml`.

---

## 2. v2.0 / v2.0.1 Feature & Hardening Subsystems

### 2.1 Conflict-Free Home Gesture Customization
- **Model (`LauncherModels.kt`):**
  - `HomeGestureSlot`: `SWIPE_UP`, `SWIPE_DOWN`, `DOUBLE_TAP`.
  - `HomeGestureAction`: `NONE`, `OPEN_APP_DRAWER`, `QUICK_SEARCH`, `OPEN_NOTIFICATIONS` (labeled **Notification settings** / `تنظیمات اعلان‌ها` in UI), `RETURN_HOME`, `OPEN_SETTINGS`, `OPEN_CUSTOMIZE`, `OPEN_PAGE_MANAGER`, `LAUNCH_APP`.
- **Conflict-Free Pointer Isolation (`GestureContainer.kt`, `HomeScreen.kt`):**
  - `launcherHomeGestures` is attached exclusively to the middle `home_gesture_surface` (`Modifier.weight(1f)`) with `enabled = !uiState.isHomeEditMode`, keeping `HomeTopBar`, banners, and `FavoritesDock` outside background gesture capture.
  - Uses a single `awaitEachGesture` loop paired with `HomeGestureCoordinator` (`LocalHomeGestureCoordinator`) and `NestedScrollConnection`.
  - Interactive children mark touches during `PointerEventPass.Initial` (`markHomeInteractiveChild(blockSwipes = true)` on app/folder tiles, widgets, page indicator, and empty-state buttons; `blockSwipes = false` on the scrollable grid wrapper), while inner grids set `userScrollEnabled = canScrollVertically` and `HorizontalPager` sets `userScrollEnabled = safePages.size > 1` so vertical background swipes work reliably across non-scrolling Home screens.
  - Vertical swipes require clear vertical dominance (`abs(dy) > abs(dx) * 1.5f` and `abs(dy) >= threshold`), ignore active nested scrolling or horizontal pager drags, and fire at most once per gesture.
  - Double-tap fires only on empty space (never on app/folder/widget taps) using `change.uptimeMillis`, and incurs **zero** single-tap delay when `doubleTapAction == HomeGestureAction.NONE`.
- **Honest Notification Settings Action:**
  - `HomeGestureAction.OPEN_NOTIFICATIONS` preserves its enum name for v1/v2 backup and DataStore compatibility while UI copy in EN and FA clearly labels it **Notification settings** and explains that Android's system notification settings screen opens rather than pulling down the shade directly.
- **Dispatch & Safety (`LauncherViewModel.handleHomeGesture`):**
  - Routes each slot cleanly without hidden Android APIs or Accessibility Services; `handlePackageUninstalled()` prunes uninstalled `LAUNCH_APP` targets automatically.

### 2.2 Improved App Drawer
- **Pre-Normalized Search (`AppInfo.normalizedPackageName`):** Instant filtering checks both `normalizedLabel` and `normalizedPackageName` without per-keystroke allocations.
- **Back-Clears-Search-First (`LauncherViewModel.onBackPressed`):** Pressing Back while the Drawer has a non-empty search query clears the query first; pressing Back again exits the Drawer to Home.
- **Alphabetical Section Headers & Rail Mapping (`AppDrawerScreen.kt`):** Both Grid and List modes group apps under alphabetical `SectionHeader` entries (`A`–`Z`, `#`) when not searching, with exact A–Z fast-index rail mapping.
- **Privacy-First User-Managed Favorites (`favoriteDrawerComponents`):** Up to `MAX_DRAWER_FAVORITES = 12` apps pinned explicitly via App Action Sheet (zero Usage Access permission), with automatic uninstall pruning.
- **Query-Aware Empty State:** Empty search results offer **Clear Search**; empty discovery offers **Retry Discovery**.

### 2.3 Flexible Persistent Dock, Overflow Management & Crash-Safe Transfers
- **Non-Destructive Dock Capacity Reduction (`3..6` slots, default `5`):**
  - Reducing `dockSlotCount` (e.g., `6 -> 3`) preserves all pinned apps in exact order without silent truncation and emits a localized overflow notice.
  - Overflow apps remain accessible via `dock_overflow_button` above the Dock, Home Edit Mode's scrollable Dock strip, Customize Home (`customize_manage_dock_overflow_button`), and Settings (`settings_manage_dock_overflow_button`).
  - `DockOverflowDialog` provides `>= 48dp` actions to launch, move earlier/later (promoting into visible slots), move back to Home, or remove from Dock, verified in EN and FA RTL at `1.5x` font scale.
- **Crash-Safe Two-Phase Home-to-Dock Transfer (`LauncherViewModel.togglePinToDock`, `dockTransferMutex`):**
  1. **Phase 1 (DataStore-first atomic commit):** `commitDockAdditionWithPendingCleanup()` writes the new Dock list and records the component key in `PENDING_DOCK_ROOM_CLEANUP_COMPONENTS` inside a single DataStore `edit {}` transaction. If DataStore fails, Room is untouched (zero app loss).
  2. **Phase 2 (Room cleanup + marker clear):** Removes the app from Room (`removeAppByComponent`) and clears the pending marker only on success. If Room fails or process death occurs between Phase 1 and Phase 2, `suppressedComponentKeys` hides any duplicate Home rendering, `dock_reconciliation_banner` offers immediate retry, and startup reconciliation (`reconcilePendingDockCleanupsLocked`) finishes cleanup idempotently strictly **after** `StartupRecoveryState.Ready`.
  3. **Uninstall & Backup Coordination:** Uninstalling a package prunes Dock, Room, and pending cleanup markers; `applyRestoredPreferences()` clears stale pending markers on Backup restore.
  4. **Move Dock to Home (`moveDockAppToHome`):** Writes Room first (`addAppToPage`), then removes from Dock + pending markers only after Room succeeds.

### 2.4 Widget Reliability & Activity State Restoration
- **Manifest State Saving (`app/src/main/AndroidManifest.xml`):** Removed `android:stateNotNeeded="true"` from `.MainActivity` so Android invokes `onSaveInstanceState()` / `onCreate(savedInstanceState)` reliably across Activity recreation.
- **Unified Activity Result API (`MainActivity.kt`, `LauncherAppWidgetHost.kt`):**
  - Both bind permission (`widgetBindPermissionLauncher`) and provider configuration (`widgetConfigureLauncher`) use AndroidX Activity Result API (legacy `onActivityResult()` and `REQUEST_CONFIGURE_APPWIDGET` removed).
  - `PendingWidgetBindRequest` persists `PendingWidgetStage` (`AWAITING_BIND`, `AWAITING_CONFIGURE`), validates all fields strictly in `fromBundle()`, and extracts orphaned `appWidgetId`s via `extractOrphanedWidgetId()` for cleanup when a Bundle is malformed.
  - `WidgetFlowController` tracks completed widget IDs to prevent duplicate persistence and protect completed IDs from stale cancel/cleanup calls.
- **Real Measured Widget Sizing (`WidgetHostCard`):** Wraps `AndroidView` in `BoxWithConstraints` and passes actual measured `maxWidth` / `maxHeight` dp bounds to `AppWidgetHostView.updateAppWidgetSize()`, keyed on `(widget.appWidgetId, widget.providerComponent)`.

### 2.5 Accessibility, RTL & Localization
- Compose semantics across Home, Drawer, Dock, Folders, Dialogs, and Settings (`heading()`, `selected`, `Role.Switch`, `Role.Tab`, `Role.Button`) and `>= 48dp` interactive touch targets (`minimumInteractiveComponentSize()`).
- Exact 1:1 XML key parity between `res/values/strings.xml` and `res/values-fa/strings.xml` enforced by `LauncherV20FeaturesTest.localization_englishAndPersianStringKeysHaveExactParity`.

---

## 3. Backup & Restore Schema v2 & v1.5.2 Recovery Guarantees

- **Schema Versioning:** `BACKUP_SCHEMA_VERSION = 2` (`MIN_SUPPORTED_BACKUP_SCHEMA_VERSION = 1`). v1.5.x backups import cleanly while v2 backups preserve gestures, Dock slot count, and Drawer Favorites. Pending Dock cleanup markers (`PENDING_DOCK_ROOM_CLEANUP_COMPONENTS`) are internal recovery state cleared automatically on restore and never leak into user backup JSON.
- **Unchanged v1.5.2 Recovery Invariants:** Room `restore_journal` persists pre-restore state before mutation; rollback restores and verifies DataStore then Room before deleting `restore_journal`; `StartupRecoveryState.Ready` strictly gates legacy migration, initial seeding, pending Dock reconciliation, and all destructive mutations.

---

## 4. Performance Engineering & Hardened CI

### 4.1 Macrobenchmark & Baseline Profile Module (`:benchmark`)
- `app/src/benchmark/AndroidManifest.xml` declares `<profileable android:shell="true" tools:targetApi="q" />` exclusively for `:app`'s non-debuggable `benchmark` build type; `debug` and `release` merged manifests do not contain `<profileable>`.
- `benchmark/src/main/AndroidManifest.xml` declares `<queries><package android:name="com.dotlauncher.app" /></queries>`.
- `:benchmark` (`StartupBenchmark`, `LauncherInteractionBenchmark`, `BaselineProfileGenerator`) compiles cleanly (`:app:assembleBenchmark :benchmark:assembleBenchmark`). No custom `app/src/main/baseline-prof.txt` is fabricated without real device execution.

### 4.2 Hardened CI Workflow (`.github/workflows/build-debug.yml`)
- Top-level least-privilege default: `permissions: contents: read`.
- **`build-and-test` job** (pushes, PRs, `workflow_dispatch`, zero signing secret access):
  - Runs `./gradlew :app:testDebugUnitTest :app:lint :app:assembleDebug :app:assembleRelease :app:assembleBenchmark :benchmark:assembleBenchmark --no-daemon`.
  - Verifies merged manifest invariants: `benchmark` contains `profileable`, `release` and `debug` do not contain `profileable`, and `stateNotNeeded` is absent from all variants.
- **`release` job** (strictly tag-only `startsWith(github.ref, 'refs/tags/v')`, `needs: build-and-test`, isolated `permissions: contents: write`).
