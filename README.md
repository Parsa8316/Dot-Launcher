# Dot Launcher

A minimalist, battery-conscious Android home launcher inspired by Nothing Launcher, built with Kotlin, Jetpack Compose, Material 3, Room, and DataStore.

**Application ID:** `com.dotlauncher.app`  
**Current Version:** `1.5.2` (`versionCode = 6`)  
**SDK Support:** `minSdk = 24`, `targetSdk = 36`

---

## Core Features

- **Multi-Page Home Workspace & Folders:** Create, rename, reorder, and delete Home pages (while preserving at least one page), organize apps into Home folders, and reorder items with a global persistent Dock.
- **Native Android App Widgets:** Place, bind, configure, resize, and remove standard Android App Widgets via lifecycle-scoped `AppWidgetHost` (`onStart()` / `onStop()`), with deterministic `deleteAppWidgetId()` cleanup on cancel, error, or removal.
- **Standard Icon Pack Support:** Discover and apply Nova/ADW-compatible icon packs (`appfilter.xml`) while preserving original colorful app icons by default (with optional Monochrome Icons filter and atomic icon cache invalidation).
- **Optional Privacy-First Notification Dots:** Disabled by default (`notificationDotsEnabled = false`). When explicitly enabled with Android Notification Access, tracks only `(packageName, notificationKey)` counts in memory—never reading, storing, or logging notification text, titles, or payloads. When disabled, immediately clears all in-memory tracking state and ignores incoming callbacks.
- **Local Backup & Restore (SAF):** Zero-permission JSON export/import via Android Storage Access Framework with strict pre-mutation validation, a durable Room-backed rollback journal (`restore_journal`), automatic rollback/recovery on failure or process death, and safe widget rebind placeholders.
- **Theming & Localization:** Pure AMOLED `#000000` default dark surface, Light/Dark/System themes, curated accent palettes + Material You Dynamic Color, full English and Persian (`fa`, RTL) localization.

---

## Reliability & Privacy Highlights (v1.5.2)

- **Gated Startup Backup Recovery:** On launch, `LauncherViewModel` verifies `restore_journal` recovery before allowing initial seeding, legacy migration, or workspace/preference mutations. If recovery fails or a journal is corrupted/unsupported, startup enters a safe blocked state (`StartupRecoveryOverlay`) with localized English/Persian messaging and an idempotent Retry action—never silently overwriting unrecovered state.
- **Verified Coordinated Rollback & Journal Preservation:** Because Room and DataStore are separate storage engines without a shared cross-store ACID transaction, `LauncherBackupManager` uses a durable journal-based compensating transaction (`restore_journal`, `journalSchemaVersion = 1` with non-destructive v1.5.1 compatibility). During rollback, DataStore is restored and verified first; `restore_journal` is cleared inside Room's transaction **only** after both stores are verified intact. Partial rollback failures or corrupted/unsupported journals never delete or overwrite `restore_journal`, and obsolete `AppWidgetHost` IDs are released strictly after a fully verified restore.
- **Safe Transactional Folder Deletion:** Deleting a folder with app release (`releaseAppsToPage = true`) validates Home page capacity (`MAX_ITEMS_PER_PAGE = 32`) and duplicate rules *before* mutating the database. If the page cannot fit all released apps, the deletion aborts cleanly inside Room's transaction with zero data loss and displays a localized inline error banner while keeping the folder open.
- **Zero-Retention Disabled Notification State:** Disabling Notification Dots or revoking Notification Access immediately clears both published counts and internal `keysByPackage` memory maps and ignores incoming callbacks. Re-enabling synchronizes currently active notifications from an already-connected `DotNotificationListenerService` without restarting the service or polling.

---

## Battery & Performance Principles

- Zero network permissions (`INTERNET` and `ACCESS_NETWORK_STATE` removed).
- Zero broad storage permissions (`READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` not requested).
- Zero `WorkManager` background jobs, wake locks, or polling loops.
- `HorizontalPager(beyondViewportPageCount = 0)` keeps offscreen Home pages uncomposed.
- Single-lock 8 MB byte-budgeted `AppIconCache` with monotonic global `cacheGeneration` and `onTrimMemory()` handling.

> **Benchmark Transparency:** Physical-device startup, frame-time, memory, and 12–24h battery measurements are currently **Pending physical device** testing. See [`BENCHMARKING.md`](BENCHMARKING.md) for reproducible ADB benchmark commands and honest power trade-offs (including Notification Listener and third-party App Widget impact).

---

## Documentation

- [`ARCHITECTURE_V1_5.md`](ARCHITECTURE_V1_5.md) — Subsystem architecture, Room schema & migrations (`v1 -> v2 -> v3`), widget lifecycle, notification privacy model, and coordinated backup/restore guarantees.
- [`BENCHMARKING.md`](BENCHMARKING.md) — Implemented optimizations, honest feature power trade-offs, automated JVM verification suites, and reproducible physical-device benchmark procedures.

---

## Build & Verification Commands

```bash
# Run unit & Robolectric regression tests
./gradlew clean :app:testDebugUnitTest

# Run Android Lint
./gradlew :app:lint

# Build Debug APK and unsigned R8-minified Release APK
./gradlew :app:assembleDebug :app:assembleRelease
```
