# Changelog

All notable changes to **Dot Launcher** (`com.dotlauncher.app`) are documented in this file.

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
