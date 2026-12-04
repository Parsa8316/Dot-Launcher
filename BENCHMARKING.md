# Dot Launcher 1.1 — Performance & Battery Benchmarking Guide

Dot Launcher 1.1 is engineered with zero background services, zero wake locks, zero network permissions, lifecycle-bound clock/battery/`LauncherApps` listeners, separated telemetry state, and an 8 MB byte-budgeted icon LRU cache.

Because actual battery and rendering impact depend on device hardware, display brightness, refresh rate, wallpaper choice, and usage habits, **do not claim lower battery consumption without running real comparative measurements**. Use the reproducible procedures below on a physical Android 15 device.

## Prerequisites
- Physical Android 15 device with USB Debugging (or Wireless ADB) enabled.
- Signed Release build of Dot Launcher (`com.dotlauncher.app`, `versionName = 1.1.0`) installed and set as the default Home app.
- For battery tests, lock manual display brightness (e.g., 50%), keep the same refresh rate, and disable charging (`adb shell dumpsys battery unplug` or use Wireless ADB unplugged).

---

## 1. Verify Zero Background Services & Wake Locks
```bash
adb shell dumpsys activity services com.dotlauncher.app
adb shell dumpsys power | grep -i dotlauncher
```
Expected: zero active services and zero held wake locks while idle on Home or in the background.

---

## 2. Measure Application Memory Usage
Capture memory before and after interacting with the launcher:
```bash
# Baseline immediately after opening Home
adb shell dumpsys meminfo com.dotlauncher.app

# Open App Drawer, scroll through all installed apps, return Home, wait 10s, then re-measure
adb shell dumpsys meminfo com.dotlauncher.app
```
Record `TOTAL PSS`, `Native Heap`, `Dalvik Heap`, `Graphics`, and `GL mtrack`.

---

## 3. Measure Icon Cache Memory Usage
Dot Launcher enforces an 8 MB byte-aware `LruCache` budget for decoded app icons (`AppIconCache`).
1. Open the App Drawer and slowly scroll from top to bottom so installed app icons populate the cache.
2. Open **Settings → Architecture & Telemetry** to inspect the on-demand readout:
   `APPS: <N> // ICONS: <M> (<used> / 8.0 MB)`
3. Cross-check against system memory accounting:
```bash
adb shell dumpsys meminfo com.dotlauncher.app
```
Confirm icon cache bytes remain at or below `8.0 MB` and that switching between Home and Drawer does not grow `TOTAL PSS` unboundedly.

---

## 4. Measure Launcher Startup Time (Cold & Warm)
Force-stop the process to test cold start, then repeat without force-stopping for warm start:
```bash
# Cold start
adb shell am force-stop com.dotlauncher.app
adb shell am start -W -n com.dotlauncher.app/com.example.MainActivity

# Warm start (press another app, then return to launcher)
adb shell am start -W -n com.dotlauncher.app/com.example.MainActivity
```
Record `TotalTime` and `WaitTime` across 5 runs and compute the median.

---

## 5. Measure App Drawer Opening Time
Reset frame statistics on Home, swipe up to open the App Drawer, then dump frame timing:
```bash
adb shell dumpsys gfxinfo com.dotlauncher.app reset
# Perform swipe-up gesture to open App Drawer
adb shell dumpsys gfxinfo com.dotlauncher.app
```
Inspect the first frames following the swipe (e.g., 90th/95th percentile frame times and `Total frames rendered`) or record a short Perfetto trace via Android Studio Profiler to measure exact time-to-first-drawer-frame.

---

## 6. Measure Scrolling Performance & Janky Frames
Reset stats, open the App Drawer, perform 10 continuous scroll flings + A–Z fast-scroller drags, then inspect frame percentiles and jank:
```bash
adb shell dumpsys gfxinfo com.dotlauncher.app reset
# Perform 10x App Drawer scrolls & A-Z fast-scroll interactions
adb shell dumpsys gfxinfo com.dotlauncher.app framestats
```
Record:
- `Total frames rendered`
- `Janky frames` count and percentage
- `50th / 90th / 95th / 99th percentile` frame durations (target `< 16.6ms` at 60 Hz or `< 8.3ms` at 120 Hz)

---

## 7. Measure Idle CPU Activity on Home
Leave the device sitting idle on the Home screen for 5 minutes (no touches), then capture CPU usage:
```bash
adb shell dumpsys cpuinfo | grep -i dotlauncher
# Or inspect overall CPU breakdown
adb shell dumpsys cpuinfo
```
Also inspect while screen is off for 10 minutes to verify `onStop()` unregisters clock, battery, and `LauncherApps` callbacks cleanly with no background CPU wakeups.

---

## 8. Measure Battery Consumption & Compare Against Default Launcher
Run two equivalent 12–24 hour controlled sessions on the same device:
- **Session A**: Stock / default launcher (e.g., Nothing Launcher / Pixel Launcher)
- **Session B**: Dot Launcher 1.1 (record whether Pure AMOLED `#000000` or System Wallpaper mode was used)

Before each session (at full charge, then unplug):
```bash
adb shell dumpsys batterystats --reset
```
Use the phone under matched conditions (same manual brightness, refresh rate, Wi-Fi/cellular state, and similar Home/Drawer interaction frequency). At the end of the session, export per-app power stats:
```bash
adb shell dumpsys batterystats --charged com.dotlauncher.app
```
And for the baseline stock launcher (replace `<default.launcher.package>` with the stock launcher package name):
```bash
adb shell dumpsys batterystats --charged <default.launcher.package>
```
Compare:
- Estimated power use (mAh)
- Foreground time vs CPU user/system time
- Wakeup / alarm / job counts
- Total screen-on time and battery drop percentage

> Note: Automated Macrobenchmark and Baseline Profile modules are intentionally deferred from Dot Launcher 1.1 to keep build configuration lean and can be added in a future release.
