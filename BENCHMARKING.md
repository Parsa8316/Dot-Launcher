# Dot Launcher 1.2 — Performance & Battery Benchmarking Guide

This document separates **implemented optimizations**, **automated CI/JVM checks**, **reproducible physical-device benchmark procedures**, and **actual measured results**.

> **Honesty & Measurement Policy:** Do **not** claim lower battery consumption than Nothing Launcher or stock Android launchers without running real side-by-side measurements on the same physical device under matched display brightness, refresh rate, wallpaper, and usage conditions.

---

## 1. Implemented Optimizations (v1.2.0)

- **Zero background services, zero wake locks, zero network permissions:** `INTERNET` and `ACCESS_NETWORK_STATE` are explicitly stripped in `AndroidManifest.xml`; no `Service`, `WorkManager`, or polling loops exist.
- **Lifecycle-bound passive receivers:** `ACTION_TIME_TICK`, `ACTION_TIME_CHANGED`, `ACTION_TIMEZONE_CHANGED`, `ACTION_BATTERY_CHANGED`, and `LauncherApps.Callback` register in `onStart()` and unregister in `onStop()`, eliminating background wakeups while the launcher is not visible.
- **Single-lock byte-budgeted icon LRU cache with global generation epoch (`AppIconCache`):** Backed by a pure-Kotlin access-ordered `LinkedHashMap<String, CachedIconEntry>` (default 8 MB budget), a per-package revision map, and a monotonically increasing global `cacheGeneration` all protected by a single internal lock. `getToken`, `getIfTokenMatches`, and `putIfTokenMatches` atomically validate both `packageRevision` and `cacheGeneration` via `IconCacheToken`. `clear()` atomically empties entries, resets byte accounting, and advances `cacheGeneration` (without resetting per-package revisions), while `invalidatePackage()` advances only the target package's revision and `trimToFraction()` / LRU eviction leave `cacheGeneration` unchanged.
- **Deduplicated asynchronous icon loading (`AndroidAppRepository`):** Uses `ConcurrentHashMap<InFlightIconKey, Deferred<ImageBitmap?>>` keyed structurally by `(packageName, componentKey, packageRevision, cacheGeneration)` with `CoroutineStart.LAZY`, post-decode cancellation checks (`ensureActive()`), and two-argument `remove(key, deferred)` cleanup on `Dispatchers.IO`. Both `invalidatePackageIcon()` and `clearIconCache()` atomically advance cache state before cancelling only obsolete in-flight decodes (`packageRevision < newRevision` or `cacheGeneration < newGeneration`).
- **Isolated telemetry state:** Icon cache metrics (`LauncherViewModel.telemetry`) are separated from `LauncherUiState` and refreshed only on demand in Settings, so icon decodes never trigger Home or App Drawer recompositions.
- **Pure AMOLED `#000000` default dark surface & restrained animations:** Short transitions (165 ms base) honoring both the in-app `AnimationLevel` setting and Android's `ANIMATOR_DURATION_SCALE`, with zero infinite animations or real-time blur shaders.
- **Memory trim callbacks:** `MainActivity.onTrimMemory` delegates to `LauncherViewModel.onTrimMemory(fraction)` and `AndroidAppRepository.trimIconCache(fraction)`. A zero-fraction (or negative) trim (`TRIM_MEMORY_COMPLETE` → `0f`) routes to `clearIconCache()`, atomically emptying entries, advancing the global `cacheGeneration`, and cancelling obsolete in-flight decodes so non-cooperative decoders cannot repopulate stale bitmaps after the trim. Positive-fraction trims (`0.5f` on `TRIM_MEMORY_BACKGROUND`, `TRIM_MEMORY_RUNNING_LOW`, or `TRIM_MEMORY_RUNNING_CRITICAL`) remain ordinary LRU capacity trims that do not advance `cacheGeneration` or cancel active decodes.

---

## 2. Automated CI / JVM Verification (Not Device Benchmarks)

The following checks run in GitHub Actions / local JVM without a physical device (`:app:testDebugUnitTest`, `:app:lint`, `:app:assembleDebug`, and `:app:assembleRelease`):

- Unit & cache concurrency tests (`LauncherUnitTests`, `AppIconCacheConcurrencyTest`): DataStore preferences/migrations, Unicode sorting/search, byte-budget LRU eviction, atomic `(packageRevision, cacheGeneration)` token validation, deterministic cache-clear generation rejection, and 8-thread cache stress invariants.
- Robolectric integration & Compose UI tests (`AndroidAppRepositoryConcurrencyTest`, `LauncherComposeUiTest`, `ThemeAndLocalizationTest`): Deterministic `CoroutineStart.UNDISPATCHED` decode deduplication, deterministic `clearIconCache()` and zero-fraction `trimIconCache(0f)` vs in-flight decode race regressions, positive-fraction `trimIconCache(0.5f)` capacity-trim verification, package invalidation ordering, caller-cancellation propagation, non-fallback custom decoder seam verification, Dynamic Color API 35 vs API 30 fallback, English LTR, Persian (`values-fa`) RTL, and large font scaling.

Automated JVM tests, Android Lint, and debug/unsigned-release builds validate software correctness and concurrency safety; they do **not** measure physical GPU frame times, real memory PSS, or battery drain.

---

## 3. Reproducible Physical-Device Benchmark Procedures

### Prerequisites
- Physical Android device (Android 12–15 recommended) with USB Debugging or Wireless ADB.
- Signed Release APK (`com.dotlauncher.app`, `versionName = 1.2.0`, R8 enabled) installed and set as default Home app.
- For comparative battery tests, lock manual display brightness (e.g., 50%), fixed refresh rate, identical wallpaper (or document AMOLED black vs wallpaper mode), and unplugged battery state.

### 3.1 App Startup (Cold & Warm)
```bash
# Cold start (repeat 5 times, record median TotalTime & WaitTime)
adb shell am force-stop com.dotlauncher.app
adb shell am start -W -n com.dotlauncher.app/com.example.MainActivity

# Warm start (switch to another app, then return to launcher; repeat 5 times)
adb shell am start -W -n com.dotlauncher.app/com.example.MainActivity
```

### 3.2 App Drawer Opening Time
```bash
adb shell dumpsys gfxinfo com.dotlauncher.app reset
# Swipe up from Home to open App Drawer
adb shell dumpsys gfxinfo com.dotlauncher.app
```
For exact time-to-first-drawer-frame, record a short Perfetto trace via Android Studio Profiler during 5 consecutive swipe-up transitions.

### 3.3 Application Memory Usage
```bash
# Baseline on Home immediately after cold start
adb shell dumpsys meminfo com.dotlauncher.app

# Open App Drawer, scroll through all installed apps, return Home, wait 10s
adb shell dumpsys meminfo com.dotlauncher.app
```
Record `TOTAL PSS`, `Native Heap`, `Dalvik Heap`, and `Graphics`.

### 3.4 Icon Cache Memory Usage
1. Scroll completely through the App Drawer so visible icons populate `AppIconCache` (`LinkedHashMap` with 8 MB byte budget).
2. Open **Settings → Architecture & Telemetry** and record `Apps: <N> // Icons: <M> (<used> / 8.0 MB)`.
3. Verify cached bytes stay at or below `8.0 MB` and cross-check with `adb shell dumpsys meminfo com.dotlauncher.app`.

### 3.5 Idle CPU Activity & Zero Background Services
```bash
# Verify zero active services and zero held wake locks
adb shell dumpsys activity services com.dotlauncher.app
adb shell dumpsys power | grep -i dotlauncher

# Leave idle on Home for 5 minutes with no touches, then inspect CPU
adb shell dumpsys cpuinfo | grep -i dotlauncher
```
Also test 10 minutes screen-off to confirm `onStop()` detaches clock, battery, and `LauncherApps` listeners.

### 3.6 Janky Frames & Scrolling Smoothness
```bash
adb shell dumpsys gfxinfo com.dotlauncher.app reset
# Perform 10 continuous App Drawer flings + fast alphabet scroller drags
adb shell dumpsys gfxinfo com.dotlauncher.app framestats
```
Record `Total frames rendered`, `Janky frames` (count and %), and `50th / 90th / 95th / 99th percentile` frame times (target `< 16.6 ms` at 60 Hz or `< 8.3 ms` at 120 Hz).

### 3.7 Battery Consumption vs. Stock Launcher
Run two matched 12–24 hour sessions on the same device starting from 100% charge:
- **Session A:** Stock / default launcher (`<stock.launcher.package>`)
- **Session B:** Dot Launcher 1.2 (note AMOLED black vs system wallpaper mode)

Before unplugging each session:
```bash
adb shell dumpsys batterystats --reset
```
At the end of each session:
```bash
adb shell dumpsys batterystats --charged com.dotlauncher.app
adb shell dumpsys batterystats --charged <stock.launcher.package>
```
Compare estimated power use (mAh), foreground vs CPU time, wakeup/alarm/job counts, and screen-on time.

---

## 4. Actual Measured Results

| Metric | Device / Android Version | Dot Launcher 1.2.0 | Stock Launcher Baseline | Status |
|---|---|---|---|---|
| Cold / Warm Startup (`TotalTime`) | — | Not yet measured | Not yet measured | Pending physical device |
| App Drawer Open (90th/95th ms) | — | Not yet measured | Not yet measured | Pending physical device |
| Memory (`TOTAL PSS` idle / after scroll) | — | Not yet measured | Not yet measured | Pending physical device |
| Icon Cache Telemetry (`<used> / 8.0 MB`) | — | Not yet measured | N/A | Pending physical device |
| Idle CPU (5 min Home / 10 min screen-off) | — | Not yet measured | Not yet measured | Pending physical device |
| Janky Frames (% across 10 drawer flings) | — | Not yet measured | Not yet measured | Pending physical device |
| 12–24h Battery (`batterystats` mAh) | — | Not yet measured | Not yet measured | Pending physical device |
