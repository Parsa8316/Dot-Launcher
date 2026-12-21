# Changelog

All notable changes to **Dot Launcher** (`com.dotlauncher.app`) are documented in this file.

## [2.0.2] - 2026-12-21 (`versionCode = 9`) — Home Gesture Reliability & Production Release Engineering

### Fixed & Hardened
- **Home Background Swipe Reliability (Physical Devices):**
  - Updated `HomeWorkspaceGrid`, `HomeWorkspaceComponents`, `HomeScreen`, and `DotMatrixComponents` so vertical swipes on the empty Home background register reliably while keeping taps, long-presses, widgets, and interactive controls protected (`markHomeInteractiveChild(blockSwipes = true)` on non-swipeable controls; `userScrollEnabled = canScrollVertically` on inner grids; `userScrollEnabled = safePages.size > 1` on `HorizontalPager`), without introducing background services or reducing battery efficiency.
  - Preserved clear EN/FA notification settings messaging noting Android platform restrictions without adding `AccessibilityService`, `NotificationListenerService`, `EXPAND_STATUS_BAR`, or hidden APIs.
- **Production Release Version & Signing Pipeline:**
  - Bumped `versionName` to `"2.0.2"` and `versionCode` to `9` (`applicationId = "com.dotlauncher.app"` unchanged), and synced default backup `appVersion` values in `BackupModels.kt`, `LauncherBackupManager.kt`, and `LauncherViewModel.kt`.
  - Hardened `.github/workflows/build-debug.yml` release job: validates all four signing secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), enforces `umask 077` and `chmod 600` on temporary keystore/verification files with guaranteed `trap ... EXIT` cleanup, verifies valid Base64, keystore readability, alias existence, and private key password via non-mutating `keytool` checks, aligns (`zipalign -f -p 4` / `-c -p 4`), signs with `apksigner`, verifies final alignment and public SHA-256 certificate digest, checks `aapt2 dump badging` metadata (package ID, SDK levels, tag match), and publishes **only** `DotLauncher-release-signed.apk` on `v*` GitHub Releases.
  - Added `android.permission.EXPAND_STATUS_BAR` to the CI merged manifest forbidden-permission audit.
- **Documentation & Verification:**
  - Updated `README.md`, `ARCHITECTURE_V2_0.md`, and `BENCHMARKING.md` with v2.0.2 metadata, signing identity & update compatibility guidance (`INSTALL_FAILED_UPDATE_INCOMPATIBLE` and SAF backup warning), and SDK installation/verification commands.

---

## [2.0.1] - 2026-12-09 (`versionCode = 8`) — Critical Fixes & Engineering Hardening

### Fixed & Hardened
- **Widget Activity State Restoration & Unified Activity Result API:**
  - Removed `android:stateNotNeeded="true"` from `.MainActivity` in `app/src/main/AndroidManifest.xml` so Android actually invokes `onSaveInstanceState()` / `onCreate(savedInstanceState)` across Activity recreation.
  - Migrated widget configuration from deprecated `onActivityResult()` / `REQUEST_CONFIGURE_APPWIDGET` to AndroidX Activity Result API (`widgetConfigureLauncher` alongside `widgetBindPermissionLauncher`).
  - Added explicit `PendingWidgetStage` (`AWAITING_BIND`, `AWAITING_CONFIGURE`), strict `PendingWidgetBindRequest.fromBundle()` validation, orphaned widget ID cleanup on malformed Bundles, and duplicate-callback / completed-ID protection in `WidgetFlowController`.
- **Macrobenchmark `profileable` Manifest & Honest Baseline Profile Workflow:**
  - Added `app/src/benchmark/AndroidManifest.xml` declaring `<profileable android:shell="true" tools:targetApi="q" />` exclusively for the non-debuggable `:app` `benchmark` build type (verified absent from `release` and `debug` merged manifests).
  - Added `<queries><package android:name="com.dotlauncher.app" /></queries>` to `benchmark/src/main/AndroidManifest.xml`.
  - Kept custom `app/src/main/baseline-prof.txt` unfabricated until generated on physical Android hardware.
- **Conflict-Free Home Background Gestures:**
  - Replaced dual `pointerInput` Home gesture handlers with a single `awaitEachGesture` pipeline coordinated by `HomeGestureCoordinator`, `PointerEventPass.Initial` child marking (`markHomeInteractiveChild`), and `NestedScrollConnection` scroll tracking, scoped exclusively to the middle `home_gesture_surface` (`enabled = !isHomeEditMode`).
  - App tiles, folders, widgets, Dock tiles, page indicators, scrollable grids, horizontal page swipes, and Home Edit Mode never trigger unintended Home swipes or double-tap gestures; vertical swipes require clear vertical dominance (`abs(dy) > abs(dx) * 1.5f`) and fire at most once per gesture.
- **Honest Notification Settings Gesture Labeling (EN + FA):**
  - Updated English and Persian UI labels and helper explanations for `HomeGestureAction.OPEN_NOTIFICATIONS` to clearly state **Notification settings** (`تنظیمات اعلان‌ها`) and note that Android's system notification settings screen opens rather than pulling down the notification shade directly, while keeping enum names and v1/v2 backup compatibility unchanged.
- **Safe Dock Capacity Reduction & Overflow Management:**
  - Reducing Dock capacity (e.g., `6 -> 3`) preserves all pinned apps in exact order without silent truncation and emits a localized overflow notice.
  - Added accessible **Dock Overflow** management (`DockOverflowDialog`, `dock_overflow_button`, Edit Mode Dock overflow list, Customize Home entry, and Settings entry) allowing users to launch, promote/reorder, move back to Home, or remove overflow apps — verified in English and Persian RTL at `1.5x` font scale.
- **Crash-Safe Home-to-Dock Transfer & Startup Reconciliation:**
  - Rewrote Home-to-Dock pinning as a crash-safe two-phase transfer (`dockTransferMutex`): Phase 1 atomically commits Dock placement + durable `PENDING_DOCK_ROOM_CLEANUP_COMPONENTS` marker in DataStore; Phase 2 cleans Room placement and clears the marker only after Room succeeds.
  - Failures during DataStore write leave Room untouched (zero app loss); failures during Room cleanup or process death between phases hide duplicate Home rendering via `suppressedComponentKeys`, surface an inline `dock_reconciliation_banner` retry affordance, and reconcile idempotently on startup strictly **after** `StartupRecoveryState.Ready`.
  - Uninstalled apps and Backup restores cleanly prune/clear pending cleanup markers.
- **Regression Tests & CI Hardening:**
  - Added `WidgetStateRestorationTest`, `HomeGesturePointerUiTest`, `DockHardeningAndTransferTest`, and `DockOverflowComposeUiTest`.
  - Extended `.github/workflows/build-debug.yml` `build-and-test` job to assemble `:app:assembleBenchmark` and assert merged manifest invariants (`profileable` present only in `benchmark`, `stateNotNeeded` absent from all variants).

---

## [2.0.0] - 2026-12-09 (`versionCode = 7`)

### Added
- **Customizable Home Gestures:** Independently configure **Swipe Up**, **Swipe Down**, and **Double Tap** on empty Home space across 9 actions (`None`, `Open App Drawer`, `Quick Search`, `Open Notifications`, `Return Home`, `Open Settings`, `Customize Home`, `Manage Pages`, and `Launch Specific App` with a searchable app picker). Double-tap detection incurs zero single-tap delay when set to `None`.
- **Improved App Drawer:**
  - User-managed **Favorites** strip (up to 12 apps, zero Usage Access permission) with toggle in the App Action Sheet and automatic uninstall pruning.
  - Alphabetical section headers (`A`–`Z`, `#`) in both Grid and List layouts with exact A–Z fast-index rail mapping.
  - Pre-normalized package-name search alongside label search, Back-clears-search-first navigation, and query-aware empty-search reset.
- **Flexible Dock Customization:** Configurable **3 to 6 Dock slots** (default 5) with responsive `BoxWithConstraints` icon sizing and inline edit-mode reorder/remove controls.
- **Backup Schema v2 (Backward Compatible with v1):** Exports and restores v2.0 gesture bindings, Dock slot count, and Drawer Favorites while cleanly importing v1.5.x (`schemaVersion = 1`) backups and preserving all v1.5.2 rollback/recovery guarantees.
- **Performance Engineering Harness:** Added standalone `:benchmark` Macrobenchmark & Baseline Profile module (`StartupBenchmark`, `LauncherInteractionBenchmark`, `BaselineProfileGenerator`), `androidx.profileinstaller` in `:app`, and a non-debuggable `benchmark` build type.
- **Automated v2.0 Test Suites:** Added `LauncherV20FeaturesTest` and `LauncherV20ComposeUiTest` covering gestures, drawer favorites/headers/search, 3–6 slot dock, Backup v2/v1 compatibility, widget Bundle state persistence, Persian RTL + `1.5x` font scale, and 1:1 EN/FA string key parity.

### Changed & Improved
- **Widget Reliability:** Persisted `PendingWidgetBindRequest` in `MainActivity.onSaveInstanceState()`, updated `WidgetHostCard` to measure real container dimensions via `BoxWithConstraints` before calling `updateAppWidgetSize()`, and keyed `AndroidView` on `(appWidgetId, providerComponent)`.
- **Audit Fixes from Prior Versions:**
  - Added missing `com.anddoes.launcher.THEME` and `com.gau.go.launcherex.theme` icon-pack `<queries>` intents in `AndroidManifest.xml`.
  - Fixed `AppActionSheet` icon preview to pass the active `iconPackKey` so themed icons render consistently.
  - Parameterized Settings Telemetry version string with `BuildConfig.VERSION_NAME` instead of a hardcoded version string.
  - Localized new Home page default titles and made `FolderOverlayDialog` vertically scrollable under large font scales.
- **Accessibility & Localization:** Added Compose `heading()`, `selected`, `Role.Switch`, `Role.Tab`, and `Role.Button` semantics, enforced `>= 48dp` interactive touch targets across banners/pills/controls, and verified exact 1:1 key parity between English (`values/strings.xml`) and Persian RTL (`values-fa/strings.xml`).
- **CI Security Hardening:** Set least-privilege `permissions: contents: read` at workflow level in `.github/workflows/build-debug.yml`, removed all signing secret access from the `build-and-test` PR/branch job, added `:benchmark:assembleBenchmark` to CI verification, and isolated tag-only release signing into a dedicated `release` job.

---

## [1.5.2] - Maintenance Reliability Release (`versionCode = 6`)
- Gated launcher startup, initial default seeding, legacy Home migration, and destructive mutations behind verified `StartupRecoveryState.Ready` with blocking localized `StartupRecoveryOverlay` and single-flight retry.
- Hardened coordinated Room + DataStore rollback (`executeCoordinatedRollback`) so `restore_journal` is cleared only after both stores are restored and verified; corrupted or unsupported journals are preserved intact without overwriting.
- Added strict journal schema/field validation with non-destructive v1.5.1 legacy journal compatibility and `StartupRecoveryViewModelTest` / expanded `LauncherBackupManagerTest`.

## [1.5.1] - Reliability & Privacy Fixes (`versionCode = 5`)
- Made folder deletion with app release strictly transactional with pre-mutation page capacity validation and inline `folder_error_banner` error handling.
- Hardened `NotificationDotStore` and `DotNotificationListenerService` for zero-retention disabled state and live active-notification snapshot sync on re-enable without polling or service restarts.

## [1.5.0] - Workspace, Widgets, Icon Packs, Notification Dots & SAF Backup
- Added Room-backed multi-page Home workspace and Folders (`WorkspaceDatabase` v1 → v2 → v3), native `AppWidgetHost` support, Nova/ADW icon pack support, opt-in Notification Dots, and SAF local Backup & Restore.

## [1.2.0] - Theming, Localization & Polish
- Added Light/Dark/System themes with pure AMOLED `#000000` default dark surface, accent palettes, Material You Dynamic Color, and English + Persian RTL localization.

## [1.1.0] - Icon Fidelity & Concurrency-Safe Cache
- Preserved colorful app icons by default with optional Monochrome Icons and introduced the single-lock 8 MB byte-budgeted `AppIconCache` with generation-gated invalidation.
