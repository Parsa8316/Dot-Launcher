# Dot Launcher 1.5 — Performance & Battery Benchmarking Guide

This document separates **implemented optimizations**, **honest feature power/memory trade-offs**, **automated CI/JVM checks**, **reproducible physical-device benchmark procedures**, and **actual measured results**.

> **Honesty & Measurement Policy:** Do **not** claim lower battery consumption than Nothing Launcher or stock Android launchers without running real side-by-side measurements on the same physical device under matched display brightness, refresh rate, wallpaper, widget set, notification access state, and usage conditions.

---

## 1. Implemented Optimizations (v1.5.2)

- **Zero network & zero storage permissions:** `INTERNET` and `ACCESS_NETWORK_STATE` remain explicitly stripped in `AndroidManifest.xml`; Backup & Restore uses Android's Storage Access Framework (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`) with zero broad storage permissions. No `WorkManager` jobs, wake locks, or polling loops exist.
- **Lifecycle-bound passive receivers & widget host:** `ACTION_TIME_TICK`, `ACTION_TIME_CHANGED`, `ACTION_TIMEZONE_CHANGED`, `ACTION_BATTERY_CHANGED`, `LauncherApps.Callback`, and `AppWidgetHost.startListening()` register in `MainActivity.onStart()` and detach/call `stopListening()` in `MainActivity.onStop()`, stopping UI/widget updates while the launcher is not visible.
- **Lazy multi-page workspace (`HorizontalPager(beyondViewportPageCount = 0)`):** Only the currently visible Home page composes its item grid and `AppWidgetHostView` containers. Offscreen pages are not pre-composed or kept alive unnecessarily.
- **Room-backed relational workspace (`WorkspaceDatabase`, schema v3):** Home pages, apps, folders, widget placements, and the single-row `restore_journal` live in indexed SQLite tables queried reactively via `Flow` with atomic `withTransaction` mutations and explicit non-destructive schema migrations (`MIGRATION_1_2`, `MIGRATION_2_3`).
- **Single-lock byte-budgeted icon LRU cache with global generation epoch (`AppIconCache`):** Backed by an 8 MB access-ordered `LinkedHashMap`, per-package revision tracking, and a monotonic global `cacheGeneration` protected by a single lock. Switching or uninstalling an Icon Pack calls `clearIconCache()`, atomically emptying entries, advancing `cacheGeneration`, and cancelling stale in-flight decodes so old themed/default bitmaps can never overwrite the new icon set.
- **Single active icon pack parsing (`IconPackManager`):** Only the currently selected icon pack's `appfilter.xml` is parsed and kept in memory as a lightweight component/package string map; drawables are decoded lazily on demand through `AppIconCache` and never preloaded in bulk.
- **Isolated StateFlows (`LauncherViewModel`):** Workspace snapshots (`workspace`), telemetry (`telemetry`), icon packs (`installedIconPacks`), and notification dot counts (`notificationDotCounts`) are exposed separately from `LauncherUiState`, preventing unrelated Home/Drawer/Settings recompositions.
- **Pure AMOLED `#000000` default dark surface & restrained animations:** Short transitions honoring both `AnimationLevel` and `ANIMATOR_DURATION_SCALE`, with zero infinite animations or real-time blur shaders.
- **Memory trim callbacks:** `TRIM_MEMORY_COMPLETE` (`0f`) routes to `clearIconCache()`, advancing `cacheGeneration` and cancelling obsolete in-flight decodes, while partial memory trims (`0.5f`) perform bounded LRU eviction without resetting `cacheGeneration`.

---

## 2. Honest Power & Memory Trade-Offs (v1.5.2)

v1.5.x includes two optional Android-integrated capabilities that change the baseline resource profile when a user enables them:

1. **Optional Notification Dots (`DotNotificationListenerService`):**
   - **Disabled by default** (`notificationDotsEnabled = false`) and requires explicit user opt-in in Android's **Notification access** system settings.
   - **Not zero-overhead when Android Notification Access is granted:** Once Android binds a `NotificationListenerService`, the OS delivers notification lifecycle callbacks (`onNotificationPosted` / `onNotificationRemoved`) to the app process even when the Home screen is in the background. In v1.5.1, when the in-app Notification Dots toggle is OFF, `DotNotificationListenerService` performs an immediate early-return before inspecting any `StatusBarNotification` fields and `NotificationDotStore` retains zero entries in memory (`keysByPackage` cleared). When enabled, it reads only `packageName` + `key` with zero disk I/O and synchronizes once on enable without polling. Users prioritizing strictly zero OS service binding should leave Notification Access revoked in Android system settings.
2. **Native Android App Widgets (`AppWidgetHost` / `AppWidgetHostView`):**
   - `MainActivity` strictly scopes `AppWidgetHost.startListening()` to `onStart()` and `stopListening()` to `onStop()`, and `HorizontalPager(beyondViewportPageCount = 0)` avoids inflating offscreen widget views.
   - However, **third-party widget providers control their own update schedules, remote views, and bitmap payloads**. Heavy widgets (live maps, high-frequency clocks, large image feeds) increase memory PSS and wakeup frequency independently of Dot Launcher's own code.

---

## 3. Automated CI / JVM Verification (Not Device Benchmarks)

The following checks run in GitHub Actions / local JVM without a physical device (`clean`, `:app:testDebugUnitTest`, `:app:lint`, `:app:assembleDebug`, and `:app:assembleRelease`):

- **Core & concurrency tests:** `LauncherUnitTests`, `AppIconCacheConcurrencyTest`, `AndroidAppRepositoryConcurrencyTest`, `LauncherComposeUiTest`, `ThemeAndLocalizationTest`.
- **v1.5.2 Workspace, Widget, Icon Pack, Notification & Backup Recovery regression suites:**
  - `WorkspaceDatabaseAndMigrationTest`: Room CRUD, multi-page creation/reordering/last-page deletion guard, folder lifecycle, safe transactional folder deletion (exact capacity boundary, full-page abort with zero mutation, duplicate prevention across pages/folders/Dock, destructive mode), uninstalled app cleanup, one-time idempotent legacy DataStore migration, and real SQLite `v1 -> v3` and `v2 -> v3` migrations.
  - `WidgetFlowControllerTest`: Bind-allowed, bind-confirmation-required, configure-activity flow, user cancel/deny/error `deleteAppWidgetId()` cleanup, and widget removal cleanup.
  - `IconPackManagerTest`: Standard & malformed `appfilter.xml` parsing, component & package-level fallback, pack switching invalidating `AppIconCache` global `cacheGeneration`, and active pack uninstall fallback.
  - `NotificationDotStoreTest`: Disabled-by-default zero internal retention (`keysByPackage` cleared), ignored events while disabled with zero resurrection on re-enable, immediate synchronization from already-connected `ActiveNotificationSnapshotProvider`, duplicate-key idempotence, per-package counts, disconnect reset, and permission revocation reset.
  - `LauncherBackupManagerTest`: Full backup/restore round-trip, oversized (> 2 MB) & corrupt JSON rejection, Room failure preservation, DataStore failure live rollback preserving exact bound `appWidgetId`s, partial rollback failure (DataStore or Room) preserving `restore_journal` intact and reporting honest sanitized diagnostics, idempotent multi-attempt recovery retry, Phase 3 journal-clear failure protecting widget IDs, strict journal schema/field validation, non-destructive v1.5.1 legacy journal recovery, corrupted/unsupported journal preservation without deletion or overwrite, missing app filtering, missing icon pack fallback, and unbound widget placeholders (`needsRebind = true`).
  - `StartupRecoveryViewModelTest`: Startup recovery gating for `NoPendingRecovery`, `RolledBackInterruptedRestore`, and `RecoveryFailed` (DataStore failure, corrupted journal, unexpected read exception); race prevention ensuring legacy migration, default seeding, and mutations cannot run before verified `StartupRecoveryState.Ready`; safe `retryStartupRecovery()`; and live transition into blocked recovery state when an in-app restore ends with `recoveryPending = true`.
  - `LauncherV15ComposeUiTest`: Multi-page Home workspace pager, folder overlay dialog (including inline `folder_error_banner` keeping folder open), page manager single-page delete guard, widget picker, icon pack dialog, `StartupRecoveryOverlay` blocked/retry UI in English and Persian (`fa-ldrtl`) RTL with `1.5x` font scale, and Settings controls under Persian RTL.

Automated JVM tests, Android Lint, and debug/unsigned-release builds validate software correctness, schema migrations, and concurrency safety; they do **not** measure physical GPU frame times, real memory PSS, real widget IPC latency, or battery drain.

---

## 4. Reproducible Physical-Device Benchmark Procedures

### Prerequisites
- Physical Android device (Android 12–15 recommended) with USB Debugging or Wireless ADB.
- Signed Release APK (`com.dotlauncher.app`, `versionName = 1.5.2`, R8 enabled) installed and set as default Home app.
- For comparative battery tests, lock manual display brightness (e.g., 50%), fixed refresh rate, identical wallpaper, matched widget set (or zero widgets for baseline), matched notification access state (off vs. on documented separately), and unplugged battery state.

### 4.1 App Startup (Cold & Warm)
```bash
# Cold start (repeat 5 times, record median TotalTime & WaitTime)
adb shell am force-stop com.dotlauncher.app
adb shell am start -W -n com.dotlauncher.app/com.example.MainActivity

# Warm start (switch to another app, then return to launcher; repeat 5 times)
adb shell am start -W -n com.dotlauncher.app/com.example.MainActivity
```

### 4.2 Multi-Page Swipe, Folder Open & App Drawer Latency
```bash
adb shell dumpsys gfxinfo com.dotlauncher.app reset
# Swipe across 3 Home pages, open a folder, swipe up to App Drawer, perform 10 drawer flings
adb shell dumpsys gfxinfo com.dotlauncher.app framestats
```
Record `Total frames rendered`, `Janky frames` (count and %), and `50th / 90th / 95th / 99th percentile` frame times (target `< 16.6 ms` at 60 Hz or `< 8.3 ms` at 120 Hz).

### 4.3 Application & Icon Cache Memory Usage
```bash
# Baseline on Home immediately after cold start (default icons, no widgets)
adb shell dumpsys meminfo com.dotlauncher.app

# Apply an Icon Pack, place 2 widgets, scroll entire App Drawer, return Home, wait 10s
adb shell dumpsys meminfo com.dotlauncher.app
```
Compare `TOTAL PSS`, `Native Heap`, `Dalvik Heap`, `Graphics`, and **Settings → Architecture & Telemetry** (`Icons: <M> (<used> / 8.0 MB)`). Confirm cached bytes remain at or below `8.0 MB` and verify `AppWidgetHost` releases listening state when backgrounded.

### 4.4 Background Services & Idle CPU (Notification Dots Off vs. On)
```bash
# Baseline (Notification Dots OFF): verify zero bound services and zero held wake locks
adb shell dumpsys activity services com.dotlauncher.app
adb shell dumpsys power | grep -i dotlauncher

# Leave idle on Home for 5 minutes with no touches, then inspect CPU
adb shell dumpsys cpuinfo | grep -i dotlauncher
```
Repeat with Notification Access granted + Notification Dots enabled to quantify the actual `NotificationListenerService` delta on the target device.

### 4.5 Battery Consumption vs. Stock Launcher
Run matched 12–24 hour sessions on the same device starting from 100% charge:
- **Session A:** Stock / default launcher (`<stock.launcher.package>`)
- **Session B:** Dot Launcher 1.5.2 (Baseline: AMOLED black, 0 widgets, Notification Dots OFF)
- **Session C (optional):** Dot Launcher 1.5.2 (With widgets + Icon Pack + Notification Dots ON)

Before unplugging each session:
```bash
adb shell dumpsys batterystats --reset
```
At the end of each session:
```bash
adb shell dumpsys batterystats --charged com.dotlauncher.app
adb shell dumpsys batterystats --charged <stock.launcher.package>
```
Compare estimated power use (mAh), foreground vs. background CPU time, wakeup/alarm/job counts, and screen-on time.

---

## 5. Actual Measured Results

| Metric | Device / Android Version | Dot Launcher 1.5.2 (Baseline) | Dot Launcher 1.5.2 (Widgets + Dots ON) | Stock Launcher Baseline | Status |
|---|---|---|---|---|---|
| Cold / Warm Startup (`TotalTime`) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
| Multi-Page & Drawer Frame Times (90th/95th ms) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
| Memory (`TOTAL PSS` idle / after scroll) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
| Icon Cache Telemetry (`<used> / 8.0 MB`) | — | Not yet measured | Not yet measured | N/A | Pending physical device |
| Idle CPU (5 min Home / 10 min screen-off) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
| Janky Frames (% across 10 drawer flings) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
| 12–24h Battery (`batterystats` mAh) | — | Not yet measured | Not yet measured | Not yet measured | Pending physical device |
