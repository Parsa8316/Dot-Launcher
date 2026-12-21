# Dot Launcher

A minimalist, battery-conscious Android home launcher inspired by Nothing Launcher, built with Kotlin, Jetpack Compose, Material 3, Room, and DataStore.

**Application ID:** `com.dotlauncher.app`  
**Current Version:** `2.0.2` (`versionCode = 9`)  
**SDK Support:** `minSdk = 24`, `targetSdk = 36`

---

## Core Features (v2.0.2)

- **Multi-Page Home Workspace & Folders:** Create, rename, reorder, and delete Home pages (while preserving at least one page), organize apps into scrollable Home folders with transactional safe deletion, and customize column density.
- **Customizable Home Gestures:** Independently configure **Swipe Up**, **Swipe Down**, and **Double Tap** on empty Home space across 9 actions (`Open App Drawer`, `Quick Search`, `Notification settings`, `Return Home`, `Open Settings`, `Customize Home`, `Manage Pages`, `Launch Specific App`, or `None`), using conflict-free gesture isolation (`HomeGestureCoordinator` + `NestedScrollConnection`) that never steals touches from app tiles, folders, widgets, the Dock, scrollable grids, horizontal page swiping, or Home Edit Mode. (`Notification settings` opens Android's system notification settings screen without requiring Accessibility Service or hidden APIs; it does not expand the system notification shade directly.)
- **Improved App Drawer:** Instant pre-normalized search matching both app labels and package names, Back-clears-search-first navigation, alphabetical section headers in both Grid and List modes, accurate A–Z fast-index rail jumping, query-aware empty-search reset, and a privacy-first user-managed **Favorites** strip (up to 12 apps, zero Usage Access permission).
- **Flexible Persistent Dock & Overflow Management:** Configure **3 to 6 Dock slots** (default 5) with responsive `BoxWithConstraints` icon sizing, non-destructive slot reduction that preserves all pinned apps in exact order, accessible **Dock Overflow** management (`DockOverflowDialog`, Edit Mode, Home Customize, and Settings) to launch, promote/reorder, move back to Home, or remove overflow apps, and crash-safe two-phase Home-to-Dock transfers with idempotent startup reconciliation.
- **Native Android App Widgets:** Place, bind, configure, resize, and remove standard Android App Widgets via lifecycle-scoped `AppWidgetHost` (`onStart()` / `onStop()`), unified Activity Result API (`widgetBindPermissionLauncher` & `widgetConfigureLauncher`), real Activity state saving (`stateNotNeeded` removed from `MainActivity`), strict `PendingWidgetBindRequest` Bundle validation with orphaned widget ID cleanup, real container-measured `updateAppWidgetSize()` updates, and deterministic `deleteAppWidgetId()` cleanup.
- **Standard Icon Pack Support:** Discover and apply Nova/ADW/Apex/Go-compatible icon packs (`appfilter.xml`) while keeping colorful icons as the default, with optional Monochrome Icons and atomic generation-gated icon cache invalidation.
- **Notification Listener Omitted in Default Sideloadable Builds:** Default GitHub Debug and Release APKs intentionally omit `DotNotificationListenerService` and `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE` (and hide Notification Dots settings) to avoid triggering sensitive-permission installation blocks on sideloaded builds. The privacy-first listener code and manifest overlay are preserved separately under `app/src/notificationDots/` for a potential future official store distribution.
- **Local Backup & Restore (SAF, Schema v2 + v1 Backward Compatibility):** Zero-permission JSON export/import via Android Storage Access Framework supporting both v2.0 backups (gestures, dock slots, drawer favorites) and v1.5.x (`schemaVersion = 1`) backups, with strict pre-mutation validation, durable Room-backed rollback journal (`restore_journal`), gated startup recovery (`StartupRecoveryOverlay`), and safe widget rebind placeholders.
- **Theming, Accessibility & Localization:** Pure AMOLED `#000000` default dark surface, Light/Dark/System themes, curated accent palettes + Material You Dynamic Color, Compose semantics (`heading`, `selected`, `Role.Switch`/`Role.Tab`/`Role.Button`), `>= 48dp` touch targets, and verified 1:1 English & Persian (`fa`, RTL) string parity.

---

## Battery, Privacy & Performance Principles

- Zero network permissions (`INTERNET` and `ACCESS_NETWORK_STATE` explicitly stripped).
- Zero broad storage permissions (`READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` not requested).
- Zero Usage Access, Accessibility Service, Notification Listener Service (in default sideloadable builds), SMS permissions, Device Admin, or hidden API usage.
- Zero `WorkManager` background jobs, wake locks, or polling loops.
- `HorizontalPager(beyondViewportPageCount = 0)` keeps offscreen Home pages uncomposed.
- Single-lock 8 MB byte-budgeted `AppIconCache` with monotonic global `cacheGeneration` and `onTrimMemory()` handling.
- Dedicated `:benchmark` Macrobenchmark & Baseline Profile module (`StartupBenchmark`, `LauncherInteractionBenchmark`, `BaselineProfileGenerator`) paired with `androidx.profileinstaller` in `:app` and a `benchmark`-only `<profileable android:shell="true" />` manifest (`debug` and `release` manifests remain clean).

> **Benchmark & Validation Transparency:** All JVM/Robolectric/Compose tests, Android Lint, Debug/Release/Benchmark APK builds, `:benchmark:assembleBenchmark`, and merged manifest audits are verified locally and in CI. No custom `app/src/main/baseline-prof.txt` has been fabricated; real Baseline Profile generation, physical-device Macrobenchmarks, real OS process death, third-party widget providers, and 12–24h battery measurements remain **Pending physical device** validation. See [`BENCHMARKING.md`](BENCHMARKING.md) for exact commands and procedures.

---

## Documentation

- [`ARCHITECTURE_V2_0.md`](ARCHITECTURE_V2_0.md) — Current v2.0.2 architecture, v2.0.1/v2.0.2 hardening fixes (widget Activity Result/state restoration, conflict-free Home gestures, Dock overflow & crash-safe transfer reconciliation), backup schema v2 + v1 compatibility, v1.5.2 recovery guarantees, `:benchmark` module, and hardened CI workflow.
- [`ARCHITECTURE_V1_5.md`](ARCHITECTURE_V1_5.md) — Historical v1.5.2 subsystem and recovery reference.
- [`BENCHMARKING.md`](BENCHMARKING.md) — Implemented optimizations, honest feature power trade-offs, automated verification suites, `benchmark`-only `profileable` configuration, Macrobenchmark/Baseline Profile commands, and physical-device measurement templates.
- [`CHANGELOG.md`](CHANGELOG.md) — Version history from v1.1 through v2.0.2.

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

---

## GitHub Actions Artifacts & Release Signing

### Artifacts
- **`DotLauncher-debug`** (`DotLauncher-debug.apk`) — Signed debug build uploaded on branch pushes, pull requests, and manual runs.
- **`DotLauncher-release-unsigned`** (`DotLauncher-release-unsigned.apk`) — Unsigned release build for CI/local verification only; **not** an installable release and never attached to GitHub Releases.
- **`DotLauncher-release-signed`** (`DotLauncher-release-signed.apk`) — Signed, `zipalign`ed, and `apksigner`-verified release APK built and published **only** when a version tag matching `v*` (for example `v2.0.2`) is pushed.

### Required Repository Secrets for Tag Releases (`v*`)
Push a version tag (e.g., `git tag v2.0.2 && git push origin v2.0.2`) after configuring these four GitHub repository secrets:
- `KEYSTORE_BASE64` — Base64-encoded release keystore (`.jks` / `.p12`)
- `KEYSTORE_PASSWORD` — Keystore password
- `KEY_ALIAS` — Release signing key alias
- `KEY_PASSWORD` — Private key password

If any of the four secrets is missing on a version tag push, the `release` job fails explicitly instead of publishing an unsigned build.

### Debug APK Signature Consistency
Gradle's default `debug` signing config reads `~/.android/debug.keystore`. Because GitHub-hosted runners are ephemeral:
- Optionally configure the `DEBUG_KEYSTORE_BASE64` GitHub secret (standard Android debug keystore credentials: `android` / `androiddebugkey` / `android`) to keep CI Debug APK signatures stable across workflow runs.
- If `DEBUG_KEYSTORE_BASE64` is not configured, each CI run generates a fresh ephemeral debug keystore, so Debug APKs from different workflow runs cannot update an earlier CI Debug APK in place without uninstalling first.

### Signing Identity & Update Compatibility
- **CI Debug APK (`DotLauncher-debug.apk`)** and **Production Release APK (`DotLauncher-release-signed.apk`)** use **different** signing keys.
- Production signing keys must remain **stable across every future release** for `com.dotlauncher.app` so Android permits seamless in-place updates.
- Installing a Release APK over a Debug APK (or over a Release APK signed with a different key) fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE` — this is expected Android signature protection.
- **Back up your layout before switching signing keys or uninstalling:** Open **Settings → Backup & Restore → Export Backup** to save a local SAF JSON backup before uninstalling the existing installation.

### Installation, Updating & Verification
- **First-time install:** Download `DotLauncher-release-signed.apk` from the GitHub Release page for the desired version tag and install it directly on Android 7.0+ (`minSdk = 24`, `targetSdk = 36`).
- **Updating an existing Production Release install:** Install the newer `DotLauncher-release-signed.apk` signed with the same production keystore. Your workspace, dock, folders, gestures, and preferences are preserved in place.
- **Replacing a Debug install with Production Release:**
  1. In the existing Debug build, export a backup via **Settings → Backup & Restore → Export Backup**.
  2. Uninstall the Debug app (`com.dotlauncher.app`).
  3. Install `DotLauncher-release-signed.apk`.
  4. Restore your saved JSON backup via **Settings → Backup & Restore → Import Backup** (widgets will display safe rebind placeholders for re-binding).
- **Verify APK alignment, signature, and metadata locally (Android SDK build-tools):**
  ```bash
  zipalign -c -p 4 DotLauncher-release-signed.apk
  apksigner verify --verbose --print-certs DotLauncher-release-signed.apk
  aapt2 dump badging DotLauncher-release-signed.apk | grep -E "^(package:|minSdkVersion:|sdkVersion:|targetSdkVersion:)"
  ```
  Confirm `package: name='com.dotlauncher.app'`, expected `versionCode`/`versionName`, `minSdkVersion:'24'` (or `sdkVersion:'24'` on older build-tools), `targetSdkVersion:'36'`, and that the signing certificate SHA-256 digest matches the published release fingerprint.

> **Installation note:** Never install `DotLauncher-release-unsigned.apk` as a production build — it is an intermediate CI artifact only. Default builds omit `NotificationListenerService` and `AccessibilityService` to minimize requested permissions. Always keep Android's built-in app verification enabled.


