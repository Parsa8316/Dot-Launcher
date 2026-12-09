# Dot Launcher

A minimalist, battery-conscious Android home launcher inspired by Nothing Launcher, built with Kotlin, Jetpack Compose, Material 3, Room, and DataStore.

**Application ID:** `com.dotlauncher.app`  
**Current Version:** `2.0.0` (`versionCode = 7`)  
**SDK Support:** `minSdk = 24`, `targetSdk = 36`

---

## Core Features (v2.0.0)

- **Multi-Page Home Workspace & Folders:** Create, rename, reorder, and delete Home pages (while preserving at least one page), organize apps into scrollable Home folders with transactional safe deletion, and customize column density.
- **Customizable Home Gestures:** Independently configure **Swipe Up**, **Swipe Down**, and **Double Tap** on empty Home space across 9 actions (`Open App Drawer`, `Quick Search`, `Open Notifications`, `Return Home`, `Open Settings`, `Customize Home`, `Manage Pages`, `Launch Specific App`, or `None`), including an interactive searchable app picker for `Launch Specific App` and automatic pruning if a targeted app is uninstalled.
- **Improved App Drawer:** Instant pre-normalized search matching both app labels and package names, Back-clears-search-first navigation, alphabetical section headers in both Grid and List modes, accurate A–Z fast-index rail jumping, query-aware empty-search reset, and a privacy-first user-managed **Favorites** strip (up to 12 apps, zero Usage Access permission).
- **Flexible Persistent Dock:** Configure **3 to 6 Dock slots** (default 5) with responsive `BoxWithConstraints` icon sizing, inline edit-mode reorder/remove controls, and DataStore + Backup persistence.
- **Native Android App Widgets:** Place, bind, configure, resize, and remove standard Android App Widgets via lifecycle-scoped `AppWidgetHost` (`onStart()` / `onStop()`), with `PendingWidgetBindRequest` survival across Activity recreation, real container-measured `updateAppWidgetSize()` updates, and deterministic `deleteAppWidgetId()` cleanup.
- **Standard Icon Pack Support:** Discover and apply Nova/ADW/Apex/Go-compatible icon packs (`appfilter.xml`) while keeping colorful icons as the default, with optional Monochrome Icons and atomic generation-gated icon cache invalidation.
- **Optional Privacy-First Notification Dots:** Disabled by default (`notificationDotsEnabled = false`). When explicitly enabled with Android Notification Access, tracks only `(packageName, notificationKey)` counts in memory—never reading, storing, or logging notification text, titles, or payloads. Disabling immediately clears internal memory maps and ignores incoming events.
- **Local Backup & Restore (SAF, Schema v2 + v1 Backward Compatibility):** Zero-permission JSON export/import via Android Storage Access Framework supporting both v2.0 backups (gestures, dock slots, drawer favorites) and v1.5.x (`schemaVersion = 1`) backups, with strict pre-mutation validation, durable Room-backed rollback journal (`restore_journal`), gated startup recovery (`StartupRecoveryOverlay`), and safe widget rebind placeholders.
- **Theming, Accessibility & Localization:** Pure AMOLED `#000000` default dark surface, Light/Dark/System themes, curated accent palettes + Material You Dynamic Color, Compose semantics (`heading`, `selected`, `Role.Switch`/`Role.Tab`/`Role.Button`), `>= 48dp` touch targets, and verified 1:1 English & Persian (`fa`, RTL) string parity.

---

## Battery, Privacy & Performance Principles

- Zero network permissions (`INTERNET` and `ACCESS_NETWORK_STATE` explicitly stripped).
- Zero broad storage permissions (`READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` not requested).
- Zero Usage Access, Accessibility Service, Device Admin, or hidden API usage.
- Zero `WorkManager` background jobs, wake locks, or polling loops.
- `HorizontalPager(beyondViewportPageCount = 0)` keeps offscreen Home pages uncomposed.
- Single-lock 8 MB byte-budgeted `AppIconCache` with monotonic global `cacheGeneration` and `onTrimMemory()` handling.
- Dedicated `:benchmark` Macrobenchmark & Baseline Profile module (`StartupBenchmark`, `LauncherInteractionBenchmark`, `BaselineProfileGenerator`) paired with `androidx.profileinstaller` in `:app`.

> **Benchmark Transparency:** All JVM/Robolectric tests, Android Lint, Debug/Release APK builds, and `:benchmark:assembleBenchmark` compilation are verified in CI/local builds. Physical-device startup, frame-time, memory, Baseline Profile generation, and 12–24h battery measurements remain **Pending physical device** testing. See [`BENCHMARKING.md`](BENCHMARKING.md) for reproducible Macrobenchmark and ADB procedures.

---

## Documentation

- [`ARCHITECTURE_V2_0.md`](ARCHITECTURE_V2_0.md) — Current v2.0.0 architecture, gesture/drawer/dock/widget subsystems, backup schema v2 + v1 compatibility, v1.5.2 recovery guarantees, `:benchmark` module, and hardened CI workflow.
- [`ARCHITECTURE_V1_5.md`](ARCHITECTURE_V1_5.md) — Historical v1.5.2 subsystem and recovery reference.
- [`BENCHMARKING.md`](BENCHMARKING.md) — Implemented optimizations, honest feature power trade-offs, automated verification suites, Macrobenchmark/Baseline Profile commands, and physical-device measurement templates.
- [`CHANGELOG.md`](CHANGELOG.md) — Version history from v1.1 through v2.0.0.

---

## Build & Verification Commands

```bash
# Run full unit & Robolectric regression tests
./gradlew clean :app:testDebugUnitTest

# Run Android Lint
./gradlew :app:lint

# Build Debug APK, unsigned R8-minified Release APK, and Macrobenchmark APK
./gradlew :app:assembleDebug :app:assembleRelease :benchmark:assembleBenchmark
```
