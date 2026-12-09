# Dot Launcher 2.0 — Performance & Battery Benchmarking Guide

This document separates **implemented optimizations**, **honest feature power/memory trade-offs**, **automated CI/JVM & build verification**, **Macrobenchmark & Baseline Profile workflows**, **reproducible physical-device ADB procedures**, and **actual measured results**.

> **Honesty & Measurement Policy:** Do **not** claim lower battery consumption than Nothing Launcher or stock Android launchers without running real side-by-side measurements on the same physical device under matched display brightness, refresh rate, wallpaper, widget set, notification access state, and usage conditions.

---

## 1. Implemented Optimizations (v2.0.0)

- **Zero network, storage, Usage Access, or Accessibility permissions:** `INTERNET` and `ACCESS_NETWORK_STATE` remain explicitly stripped in `AndroidManifest.xml`; Backup & Restore uses Android's Storage Access Framework (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`); Drawer Favorites are strictly user-managed without Usage Access; Home gestures require no Accessibility Service. No `WorkManager` jobs, wake locks, or polling loops exist.
- **Lifecycle-bound passive receivers & widget host:** `ACTION_TIME_TICK`, `ACTION_TIME_CHANGED`, `ACTION_TIMEZONE_CHANGED`, `ACTION_BATTERY_CHANGED`, `LauncherApps.Callback`, and `AppWidgetHost.startListening()` register in `MainActivity.onStart()` and detach/call `stopListening()` in `MainActivity.onStop()`.
- **Zero-delay single tap when Double Tap gesture is disabled:** `GestureContainer` only attaches double-tap pointer detection when `doubleTapAction != HomeGestureAction.NONE`, avoiding Android's double-tap timeout delay on ordinary Home taps.
- **Pre-normalized Drawer search & accurate section indexing:** `AppInfo` caches `normalizedLabel` and `normalizedPackageName` once at discovery time; Drawer alphabetical section headers and A–Z rail indices are derived via `remember` without per-frame string allocations.
- **Lazy multi-page workspace (`HorizontalPager(beyondViewportPageCount = 0)`):** Only the active Home page composes its item grid and `AppWidgetHostView` containers.
- **Room-backed relational workspace (`WorkspaceDatabase`, schema v3):** Indexed SQLite tables queried reactively via `Flow` with atomic `withTransaction` mutations and explicit non-destructive schema migrations (`MIGRATION_1_2`, `MIGRATION_2_3`).
- **Single-lock 8 MB byte-budgeted icon LRU cache with global generation epoch (`AppIconCache`):** Protected by a single lock with per-package revision tracking and monotonic `cacheGeneration`. Switching or uninstalling an Icon Pack calls `clearIconCache()`, atomically emptying entries, advancing `cacheGeneration`, and cancelling stale in-flight decodes.
- **Single active icon pack parsing (`IconPackManager`):** Only the active pack's `appfilter.xml` is parsed and kept in memory; drawables decode lazily on demand through `AppIconCache`.
- **Isolated StateFlows (`LauncherViewModel`):** Workspace snapshots, telemetry, icon packs, startup recovery state, and notification dot counts are exposed on separate `StateFlow`s to limit recomposition scope.
- **Pure AMOLED `#000000` default dark surface & restrained animations:** Short transitions honoring both `AnimationLevel` and `ANIMATOR_DURATION_SCALE`, with zero infinite animations or real-time blur shaders.
- **ART Profile installation readiness (`androidx.profileinstaller` + `:benchmark`):** `:app` ships `androidx.profileinstaller:1.4.1` and a non-debuggable `benchmark` build type wired to the `:benchmark` Macrobenchmark & Baseline Profile module.

---

## 2. Honest Power & Memory Trade-Offs (v2.0.0)

Two optional Android-integrated capabilities change the baseline resource profile when a user enables them:

1. **Optional Notification Dots (`DotNotificationListenerService`):**
   - **Disabled by default** (`notificationDotsEnabled = false`) and requires explicit user opt-in in Android's **Notification access** system settings.
   - **Not zero-overhead when Android Notification Access is granted:** Once Android binds a `NotificationListenerService`, the OS delivers notification lifecycle callbacks to the app process even while Home is backgrounded. When the in-app toggle is OFF, `DotNotificationListenerService` immediately early-returns and `NotificationDotStore` retains zero entries in memory. Users prioritizing strictly zero OS service binding should leave Notification Access revoked in Android system settings.
2. **Native Android App Widgets (`AppWidgetHost` / `AppWidgetHostView`):**
   - `MainActivity` scopes `AppWidgetHost.startListening()` to `onStart()` and `stopListening()` to `onStop()`, and `HorizontalPager(beyondViewportPageCount = 0)` avoids inflating offscreen widget views.
   - **Third-party widget providers control their own update schedules, remote views, and bitmap payloads.** Heavy widgets increase memory PSS and wakeup frequency independently of Dot Launcher's code.

---

## 3. Automated CI / JVM Verification (Not Device Benchmarks)

The following checks run in CI (`build-and-test` job) and locally without a physical device (`clean`, `:app:testDebugUnitTest`, `:app:lint`, `:app:assembleDebug`, `:app:assembleRelease`, and `:benchmark:assembleBenchmark`):

- **Core, concurrency, theme & localization tests:** `ExampleRobolectricTest`, `LauncherUnitTests`, `AppIconCacheConcurrencyTest`, `AndroidAppRepositoryConcurrencyTest`, `LauncherComposeUiTest`, `ThemeAndLocalizationTest`.
- **v1.5.2 Workspace, Widget, Icon Pack, Notification & Backup Recovery suites:** `WorkspaceDatabaseAndMigrationTest`, `WidgetFlowControllerTest`, `IconPackManagerTest`, `NotificationDotStoreTest`, `LauncherBackupManagerTest`, `StartupRecoveryViewModelTest`, `LauncherV15ComposeUiTest`.
- **v2.0.0 Regression & UI suites:**
  - `LauncherV20FeaturesTest`: Gesture customization across all 3 slots and actions (`LAUNCH_APP` dispatch, uninstall pruning, legacy `swipeDownAction` sync), Drawer package-name search + Back-clears-search-first + user-managed Favorites (`<= 12` limit + uninstall pruning), Dock customization (`3..6` slots, pinning cap, reordering, clamping), Backup Schema v2 round-trip + v1.5.x (`schemaVersion = 1`) backward compatibility + invalid v2 field rejection, `PendingWidgetBindRequest` Bundle persistence, and exact 1:1 EN/FA string resource key parity.
  - `LauncherV20ComposeUiTest`: Settings Dock slot selector (`3..6`) + Gesture action/app picker flow, Drawer Favorites strip + alphabetical section headers + query-aware empty search reset, Home 6-slot Dock + edit-mode reorder/remove controls, and Persian RTL + `1.5x` font scale layout verification across Folder overlay and Settings.

Automated JVM tests, Android Lint, and APK compilation validate software correctness, schema migrations, concurrency safety, and benchmark harness compilation; they do **not** measure physical GPU frame times, real memory PSS, real widget IPC latency, or battery drain.

---

## 4. Macrobenchmark & Baseline Profile Commands (Physical Device Required)

The `:benchmark` module compiles cleanly (`./gradlew :benchmark:assembleBenchmark`) and is ready to execute on a connected physical Android device (API 29+ recommended; API 33+ or rooted/userdebug for `BaselineProfileGenerator`):

```bash
# 1. Run Cold & Warm Startup Macrobenchmarks
./gradlew :benchmark:connectedBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.dotlauncher.benchmark.StartupBenchmark

# 2. Run Home / Drawer / Settings Frame Timing Macrobenchmarks
./gradlew :benchmark:connectedBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.dotlauncher.benchmark.LauncherInteractionBenchmark

# 3. Generate a Baseline Profile on a compatible device (copy generated baseline-prof.txt to app/src/main/baseline-prof.txt)
./gradlew :benchmark:connectedBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.dotlauncher.benchmark.BaselineProfileGenerator
```

---

## 5. Reproducible Physical-Device ADB Procedures

### Prerequisites
- Physical Android device (Android 12–15 recommended) with USB Debugging or Wireless ADB.
- Signed Release APK (`com.dotlauncher.app`, `versionName = 2.0.0`, R8 enabled) installed and set as default Home app.
- For comparative battery tests, lock manual display brightness (e.g., 50%), fixed refresh rate, identical wallpaper, matched widget set, matched notification access state, and unplugged battery state.

### 5.1 App Startup (Cold & Warm)
```bash
adb shell am force-stop com.dotlauncher.app
adb shell am start -W -n com.dotlauncher.app/com.example.MainActivity
```

### 5.2 Multi-Page Swipe, Folder Open & App Drawer Latency
```bash
adb shell dumpsys gfxinfo com.dotlauncher.app reset
# Swipe across 3 Home pages, open a folder, swipe up to App Drawer, perform 10 drawer flings
adb shell dumpsys gfxinfo com.dotlauncher.app framestats
```

### 5.3 Application & Icon Cache Memory Usage
```bash
adb shell dumpsys meminfo com.dotlauncher.app
```
Verify **Settings → Architecture & Telemetry** reports icon cache usage at or below `8.0 MB`.

### 5.4 Background Services & Idle CPU
```bash
adb shell dumpsys activity services com.dotlauncher.app
adb shell dumpsys power | grep -i dotlauncher
adb shell dumpsys cpuinfo | grep -i dotlauncher
```

### 5.5 Battery Consumption vs. Stock Launcher
Run matched 12–24 hour sessions from 100% charge with `adb shell dumpsys batterystats --reset` before unplugging and compare `adb shell dumpsys batterystats --charged com.dotlauncher.app` against `<stock.launcher.package>`.

---

## 6. Actual Measured Results

| Metric | Device / Android Version | Dot Launcher 2.0.0 (Baseline) | Dot Launcher 2.0.0 (Widgets + Dots ON) | Stock Launcher Baseline | Status |
|---|---|---|---|---|---|
| Cold / Warm Startup (`StartupBenchmark` / `TotalTime`) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
| Home / Drawer / Settings Frame Times (`LauncherInteractionBenchmark` 90th/95th ms) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
| Memory (`TOTAL PSS` idle / after scroll) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
| Icon Cache Telemetry (`<used> / 8.0 MB`) | — | Not yet measured | Not yet measured | N/A | Pending physical device |
| Idle CPU (5 min Home / 10 min screen-off) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
| Baseline Profile (`BaselineProfileGenerator`) | — | Harness compiled | Harness compiled | N/A | Pending physical device |
| 12–24h Battery (`batterystats` mAh) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
