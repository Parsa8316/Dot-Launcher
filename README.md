# Dot Launcher

A minimalist, battery-conscious Android home launcher inspired by Nothing Launcher, built with Kotlin, Jetpack Compose, Material 3, Room, and DataStore.

**Application ID:** `com.dotlauncher.app`  
**Current Version:** `2.0.1` (`versionCode = 8`)  
**SDK Support:** `minSdk = 24`, `targetSdk = 36`

---

## Core Features (v2.0.1)

- **Multi-Page Home Workspace & Folders:** Create, rename, reorder, and delete Home pages (while preserving at least one page), organize apps into scrollable Home folders with transactional safe deletion, and customize column density.
- **Customizable Home Gestures:** Independently configure **Swipe Up**, **Swipe Down**, and **Double Tap** on empty Home space across 9 actions (`Open App Drawer`, `Quick Search`, `Notification settings`, `Return Home`, `Open Settings`, `Customize Home`, `Manage Pages`, `Launch Specific App`, or `None`), using conflict-free gesture isolation (`HomeGestureCoordinator` + `NestedScrollConnection`) that never steals touches from app tiles, folders, widgets, the Dock, scrollable grids, horizontal page swiping, or Home Edit Mode. (`Notification settings` opens Android's system notification settings screen without requiring Accessibility Service or hidden APIs; it does not expand the system notification shade directly.)
- **Improved App Drawer:** Instant pre-normalized search matching both app labels and package names, Back-clears-search-first navigation, alphabetical section headers in both Grid and List modes, accurate A–Z fast-index rail jumping, query-aware empty-search reset, and a privacy-first user-managed **Favorites** strip (up to 12 apps, zero Usage Access permission).
- **Flexible Persistent Dock & Overflow Management:** Configure **3 to 6 Dock slots** (default 5) with responsive `BoxWithConstraints` icon sizing, non-destructive slot reduction that preserves all pinned apps in exact order, accessible **Dock Overflow** management (`DockOverflowDialog`, Edit Mode, Home Customize, and Settings) to launch, promote/reorder, move back to Home, or remove overflow apps, and crash-safe two-phase Home-to-Dock transfers with idempotent startup reconciliation.
- **Native Android App Widgets:** Place, bind, configure, resize, and remove standard Android App Widgets via lifecycle-scoped `AppWidgetHost` (`onStart()` / `onStop()`), unified Activity Result API (`widgetBindPermissionLauncher` & `widgetConfigureLauncher`), real Activity state saving (`stateNotNeeded` removed from `MainActivity`), strict `PendingWidgetBindRequest` Bundle validation with orphaned widget ID cleanup, real container-measured `updateAppWidgetSize()` updates, and deterministic `deleteAppWidgetId()` cleanup.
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
- Dedicated `:benchmark` Macrobenchmark & Baseline Profile module (`StartupBenchmark`, `LauncherInteractionBenchmark`, `BaselineProfileGenerator`) paired with `androidx.profileinstaller` in `:app` and a `benchmark`-only `<profileable android:shell="true" />` manifest (`debug` and `release` manifests remain clean).

> **Benchmark & Validation Transparency:** All JVM/Robolectric/Compose tests, Android Lint, Debug/Release/Benchmark APK builds, `:benchmark:assembleBenchmark`, and merged manifest audits are verified locally and in CI. No custom `app/src/main/baseline-prof.txt` has been fabricated; real Baseline Profile generation, physical-device Macrobenchmarks, real OS process death, third-party widget providers, and 12–24h battery measurements remain **Pending physical device** validation. See [`BENCHMARKING.md`](BENCHMARKING.md) for exact commands and procedures.

---

## Documentation

- [`ARCHITECTURE_V2_0.md`](ARCHITECTURE_V2_0.md) — Current v2.0.1 architecture, v2.0.1 hardening fixes (widget Activity Result/state restoration, conflict-free Home gestures, Dock overflow & crash-safe transfer reconciliation), backup schema v2 + v1 compatibility, v1.5.2 recovery guarantees, `:benchmark` module, and hardened CI workflow.
- [`ARCHITECTURE_V1_5.md`](ARCHITECTURE_V1_5.md) — Historical v1.5.2 subsystem and recovery reference.
- [`BENCHMARKING.md`](BENCHMARKING.md) — Implemented optimizations, honest feature power trade-offs, automated verification suites, `benchmark`-only `profileable` configuration, Macrobenchmark/Baseline Profile commands, and physical-device measurement templates.
- [`CHANGELOG.md`](CHANGELOG.md) — Version history from v1.1 through v2.0.1.

---

## Build & Verification Commands

```bash
# Run full unit & Robolectric/Compose regression tests
./gradlew clean :app:testDebugUnitTest

# Run Android Lint
./gradlew :app:lint

# Build Debug, unsigned Release, Benchmark target APK, and Macrobenchmark test APK
./gradlew :app:assembleDebug :app:assembleRelease :app:assembleBenchmark :benchmark:assembleBenchmark
```
