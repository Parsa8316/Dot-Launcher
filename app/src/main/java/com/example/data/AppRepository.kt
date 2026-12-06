package com.example.data

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.provider.AlarmClock
import android.provider.Settings
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.example.data.iconpack.AndroidIconPackManager
import com.example.data.iconpack.IconPackInfo
import com.example.data.iconpack.IconPackProvider
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.LauncherTelemetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

interface AppRepository {
    suspend fun loadInstalledApps(): List<AppInfo>
    fun getCachedIcon(componentKey: String): ImageBitmap?
    suspend fun loadAppIcon(app: AppInfo): ImageBitmap?
    fun cachedIconCount(): Int
    fun iconCacheBytes(): Long
    fun iconCacheBudgetBytes(): Long
    fun trimIconCache(fraction: Float)
    fun clearIconCache()
    fun invalidatePackageIcon(packageName: String)
    fun launchApp(app: AppInfo): Result<Unit>
    suspend fun loadAppShortcuts(packageName: String): List<AppShortcutItem>
    fun launchShortcut(shortcut: AppShortcutItem): Result<Unit>
    fun openAppInfo(packageName: String): Result<Unit>
    fun requestUninstall(packageName: String): Result<Unit>
    fun openWallpaperPicker(): Result<Unit>
    fun openClockApp(): Result<Unit>
    fun openNotificationSettings(): Result<Unit>
    fun createDefaultLauncherIntent(): Intent
    fun openHomeSettings(): Result<Unit>
    fun isDefaultLauncher(): Boolean
    fun registerPackageChangeCallback(onPackagesChanged: () -> Unit): () -> Unit
    fun registerPackageEventCallback(
        onPackageRemoved: (String) -> Unit,
        onPackagesChanged: () -> Unit
    ): () -> Unit = registerPackageChangeCallback(onPackagesChanged)
    fun setSelectedIconPack(packageName: String?) = Unit
    fun getSelectedIconPack(): String? = null
    fun discoverIconPacks(): List<IconPackInfo> = emptyList()
    fun isIconPackInstalled(packageName: String): Boolean = false
    fun release()
}

class AndroidAppRepository private constructor(
    context: Context,
    private val iconCache: AppIconCache,
    private val customIconDecoder: ((AppInfo) -> CachedIconEntry?)?,
    private val iconPackProvider: IconPackProvider,
    @Suppress("UNUSED_PARAMETER") privateTag: Boolean
) : AppRepository {

    constructor(
        context: Context,
        iconCache: AppIconCache = AppIconCache(LauncherTelemetry.DEFAULT_ICON_CACHE_BUDGET_BYTES),
        iconPackProvider: IconPackProvider = AndroidIconPackManager(context)
    ) : this(context, iconCache, null, iconPackProvider, false)

    internal constructor(
        context: Context,
        iconCache: AppIconCache,
        iconDecoder: (AppInfo) -> CachedIconEntry?
    ) : this(context, iconCache, iconDecoder, AndroidIconPackManager(context), true)

    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager
    private val launcherApps: LauncherApps? =
        appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
    private val myUserHandle: UserHandle = Process.myUserHandle()

    private data class InFlightIconKey(
        val packageName: String,
        val componentKey: String,
        val packageRevision: Int,
        val cacheGeneration: Long
    )

    // Dedicated IO supervisor scope for deduplicated icon decodes so one scrolled-away item
    // cancelling its await() does not abort a concurrent decode shared with another visible slot.
    private val iconLoaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightIconLoads = ConcurrentHashMap<InFlightIconKey, Deferred<ImageBitmap?>>()

    // Tracks lastUpdateTime per package so resuming from background catches updates that
    // occurred while LauncherApps.Callback was unregistered.
    private val lastSeenUpdateTimes = ConcurrentHashMap<String, Long>()

    // Active third-party icon pack package (null = system default original app icons).
    private val activeIconPackRef = AtomicReference<String?>(null)

    override suspend fun loadInstalledApps(): List<AppInfo> = withContext(Dispatchers.IO) {
        val selfPackage = appContext.packageName
        val discovered = mutableListOf<AppInfo>()
        val seenPackages = HashSet<String>()
        var launcherAppsFailure: Throwable? = null

        val activities = try {
            launcherApps?.getActivityList(null, myUserHandle).orEmpty()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            launcherAppsFailure = t
            emptyList()
        }

        if (activities.isNotEmpty()) {
            for (info in activities) {
                val component = info.componentName
                val pkg = component.packageName
                if (pkg == selfPackage) continue
                seenPackages.add(pkg)

                val updateTime = readPackageLastUpdateTime(pkg)
                checkPackageUpdateRevision(pkg, updateTime)

                val label = info.label?.toString()?.trim().orEmpty().ifEmpty { pkg }
                val appFlags = info.applicationInfo.flags
                val isSystem = (appFlags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (appFlags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

                discovered.add(
                    AppInfo(
                        packageName = pkg,
                        activityName = component.className,
                        label = label,
                        normalizedLabel = normalizeSearchText(label),
                        sectionLetter = computeSectionLetter(label),
                        isSystemApp = isSystem,
                        iconRevision = iconCache.getRevision(pkg)
                    )
                )
            }
        } else {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.queryIntentActivities(
                        intent,
                        PackageManager.ResolveInfoFlags.of(0L)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.queryIntentActivities(intent, 0)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (pmError: Throwable) {
                if (launcherAppsFailure != null) {
                    pmError.addSuppressed(launcherAppsFailure)
                }
                throw pmError
            }

            if (resolveInfos.isEmpty() && launcherAppsFailure != null) {
                throw launcherAppsFailure
            }

            for (resolveInfo in resolveInfos) {
                val activityInfo = resolveInfo.activityInfo ?: continue
                val pkg = activityInfo.packageName
                if (pkg == selfPackage) continue
                seenPackages.add(pkg)

                val updateTime = readPackageLastUpdateTime(pkg)
                checkPackageUpdateRevision(pkg, updateTime)

                val label = resolveInfo.loadLabel(packageManager).toString().trim()
                    .ifEmpty { pkg }
                val appFlags = activityInfo.applicationInfo?.flags ?: 0
                val isSystem = (appFlags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (appFlags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

                discovered.add(
                    AppInfo(
                        packageName = pkg,
                        activityName = activityInfo.name,
                        label = label,
                        normalizedLabel = normalizeSearchText(label),
                        sectionLetter = computeSectionLetter(label),
                        isSystemApp = isSystem,
                        iconRevision = iconCache.getRevision(pkg)
                    )
                )
            }
        }

        // Evict cached icons for any packages that were uninstalled while in background
        val removedPackages = lastSeenUpdateTimes.keys.filter { it !in seenPackages }
        for (removed in removedPackages) {
            lastSeenUpdateTimes.remove(removed)
            invalidatePackageIcon(removed)
        }

        sortAppsLocaleAware(discovered.distinctBy { it.componentKey })
    }

    private fun readPackageLastUpdateTime(packageName: String): Long {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                ).lastUpdateTime
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).lastUpdateTime
            }
        }.getOrDefault(0L)
    }

    private fun checkPackageUpdateRevision(packageName: String, currentUpdateTime: Long) {
        if (currentUpdateTime <= 0L) return
        val previous = lastSeenUpdateTimes.put(packageName, currentUpdateTime)
        if (previous != null && previous != currentUpdateTime) {
            invalidatePackageIcon(packageName)
        }
    }

    override fun getCachedIcon(componentKey: String): ImageBitmap? = iconCache.get(componentKey)

    override suspend fun loadAppIcon(app: AppInfo): ImageBitmap? {
        val token = iconCache.getToken(app.packageName)
        if (token.packageRevision != app.iconRevision) {
            return null
        }

        iconCache.getIfTokenMatches(app.packageName, token, app.componentKey)
            ?.let { return it }

        val loadKey = InFlightIconKey(
            packageName = app.packageName,
            componentKey = app.componentKey,
            packageRevision = token.packageRevision,
            cacheGeneration = token.cacheGeneration
        )
        val selfRef = AtomicReference<Deferred<ImageBitmap?>?>(null)
        var created = false
        val deferred = inFlightIconLoads.computeIfAbsent(loadKey) {
            created = true
            iconLoaderScope.async(start = CoroutineStart.LAZY) {
                try {
                    iconCache.getIfTokenMatches(
                        app.packageName,
                        token,
                        app.componentKey
                    )?.let { return@async it }

                    if (iconCache.getToken(app.packageName) != token) {
                        return@async null
                    }

                    val decoded = if (customIconDecoder != null) {
                        customIconDecoder.invoke(app)
                    } else {
                        decodeIconEntry(app)
                    } ?: return@async null

                    // Ensure we abort immediately if this decode was cancelled while blocked in IO
                    currentCoroutineContext().ensureActive()

                    val inserted = iconCache.putIfTokenMatches(
                        packageName = app.packageName,
                        expectedToken = token,
                        componentKey = app.componentKey,
                        entry = decoded
                    )
                    if (inserted) decoded.bitmap else null
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                } finally {
                    selfRef.get()?.let { self ->
                        inFlightIconLoads.remove(loadKey, self)
                    }
                }
            }
        }

        if (created) {
            selfRef.set(deferred)
            deferred.invokeOnCompletion {
                inFlightIconLoads.remove(loadKey, deferred)
            }
            deferred.start()
        }

        return try {
            val bitmap = deferred.await()
            if (bitmap != null && iconCache.getToken(app.packageName) == token) {
                bitmap
            } else {
                null
            }
        } catch (ce: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeIconEntry(app: AppInfo): CachedIconEntry? {
        val activePack = activeIconPackRef.get()
        if (!activePack.isNullOrBlank()) {
            val packDrawable = runCatching {
                iconPackProvider.loadIconDrawable(activePack, app.packageName, app.activityName)
            }.getOrNull()
            if (packDrawable != null) {
                packDrawable.toScaledCachedEntry(MAX_ICON_PX)?.let { return it }
            }
        }

        val drawable = runCatching {
            val component = ComponentName(app.packageName, app.activityName)
            val activityInfo = launcherApps?.resolveActivity(
                Intent(Intent.ACTION_MAIN).setComponent(component),
                myUserHandle
            )
            activityInfo?.getBadgedIcon(0) ?: packageManager.getActivityIcon(component)
        }.getOrNull() ?: runCatching {
            packageManager.getApplicationIcon(app.packageName)
        }.getOrNull() ?: return null

        return drawable.toScaledCachedEntry(MAX_ICON_PX)
    }

    override fun setSelectedIconPack(packageName: String?) {
        val normalized = packageName?.trim()?.takeIf { it.isNotEmpty() }
        val previous = activeIconPackRef.getAndSet(normalized)
        if (previous != normalized) {
            iconPackProvider.invalidatePackCache()
            // Atomically advance global cache generation and cancel obsolete in-flight decodes
            clearIconCache()
        }
    }

    override fun getSelectedIconPack(): String? = activeIconPackRef.get()

    override fun discoverIconPacks(): List<IconPackInfo> =
        iconPackProvider.discoverInstalledIconPacks()

    override fun isIconPackInstalled(packageName: String): Boolean =
        iconPackProvider.isIconPackInstalled(packageName)

    override fun cachedIconCount(): Int = iconCache.entryCount()

    override fun iconCacheBytes(): Long = iconCache.sizeBytes()

    override fun iconCacheBudgetBytes(): Long = iconCache.maxBudgetBytes

    override fun trimIconCache(fraction: Float) {
        val normalized = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
        if (normalized <= 0f) {
            clearIconCache()
        } else {
            iconCache.trimToFraction(normalized)
        }
    }

    override fun clearIconCache() {
        // Atomically clear entries and advance global generation BEFORE cancelling older in-flight loads
        val newGeneration = iconCache.clear()
        cancelInFlightOlderThanGeneration(newGeneration)
    }

    override fun invalidatePackageIcon(packageName: String) {
        // Atomically evict old entries and bump package revision BEFORE cancelling obsolete in-flight loads
        val newRevision = iconCache.invalidatePackage(packageName)
        cancelObsoleteInFlightForPackage(packageName, newRevision)
    }

    private fun cancelInFlightOlderThanGeneration(minValidGeneration: Long) {
        for ((key, deferred) in inFlightIconLoads) {
            if (key.cacheGeneration < minValidGeneration) {
                if (inFlightIconLoads.remove(key, deferred)) {
                    deferred.cancel()
                }
            }
        }
    }

    private fun cancelObsoleteInFlightForPackage(packageName: String, minValidRevision: Int) {
        for ((key, deferred) in inFlightIconLoads) {
            if (key.packageName == packageName && key.packageRevision < minValidRevision) {
                if (inFlightIconLoads.remove(key, deferred)) {
                    deferred.cancel()
                }
            }
        }
    }

    private fun cancelAllInFlightLoads() {
        for ((key, deferred) in inFlightIconLoads) {
            if (inFlightIconLoads.remove(key, deferred)) {
                deferred.cancel()
            }
        }
    }

    internal fun inFlightLoadCount(): Int = inFlightIconLoads.size

    override fun launchApp(app: AppInfo): Result<Unit> = runCatching {
        val component = ComponentName(app.packageName, app.activityName)
        if (launcherApps != null) {
            try {
                launcherApps.startMainActivity(component, myUserHandle, null, null)
                return@runCatching
            } catch (_: SecurityException) {
                // Fall through to standard activity launch intent
            } catch (_: Exception) {
                // Fall through to standard activity launch intent
            }
        }

        val explicitIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setComponent(component)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        try {
            appContext.startActivity(explicitIntent)
        } catch (_: Exception) {
            val fallback = packageManager.getLaunchIntentForPackage(app.packageName)
                ?: error("No launch intent for ${app.packageName}")
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(fallback)
        }
    }

    override suspend fun loadAppShortcuts(packageName: String): List<AppShortcutItem> =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return@withContext emptyList()
            val service = launcherApps ?: return@withContext emptyList()
            if (!service.hasShortcutHostPermission()) return@withContext emptyList()

            try {
                val query = LauncherApps.ShortcutQuery().apply {
                    setPackage(packageName)
                    setQueryFlags(
                        LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                            LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                    )
                }
                val shortcuts = service.getShortcuts(query, myUserHandle).orEmpty()
                shortcuts
                    .filter { it.isEnabled }
                    .sortedBy { it.rank }
                    .take(MAX_SHORTCUTS_PER_APP)
                    .map { info ->
                        val iconDrawable = runCatching {
                            service.getShortcutIconDrawable(info, 0)
                        }.getOrNull()
                        AppShortcutItem(
                            id = info.id,
                            packageName = info.`package`,
                            shortLabel = info.shortLabel?.toString().orEmpty()
                                .ifEmpty { info.longLabel?.toString().orEmpty() },
                            longLabel = info.longLabel?.toString(),
                            icon = iconDrawable?.toScaledCachedEntry(72)?.bitmap
                        )
                    }
                    .filter { it.shortLabel.isNotBlank() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
        }

    override fun launchShortcut(shortcut: AppShortcutItem): Result<Unit> = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
            error("Shortcuts require API 25+")
        }
        val service = launcherApps ?: error("LauncherApps unavailable")
        service.startShortcut(shortcut.packageName, shortcut.id, null, null, myUserHandle)
    }

    override fun openAppInfo(packageName: String): Result<Unit> = runCatching {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    override fun requestUninstall(packageName: String): Result<Unit> = runCatching {
        val intent = Intent(Intent.ACTION_DELETE).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    override fun openWallpaperPicker(): Result<Unit> = runCatching {
        val intent = Intent(Intent.ACTION_SET_WALLPAPER)
        val chooser = Intent.createChooser(intent, null).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(chooser)
    }

    override fun openClockApp(): Result<Unit> = runCatching {
        val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    override fun openNotificationSettings(): Result<Unit> = runCatching {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS)
        } else {
            Intent(Settings.ACTION_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            appContext.startActivity(intent)
        } catch (_: Exception) {
            val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(fallback)
        }
    }

    override fun createDefaultLauncherIntent(): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = appContext.getSystemService(Context.ROLE_SERVICE) as? RoleManager
            if (roleManager != null &&
                roleManager.isRoleAvailable(RoleManager.ROLE_HOME) &&
                !roleManager.isRoleHeld(RoleManager.ROLE_HOME)
            ) {
                return roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME)
            }
        }
        return Intent(Settings.ACTION_HOME_SETTINGS)
    }

    override fun openHomeSettings(): Result<Unit> = runCatching {
        val intent = Intent(Settings.ACTION_HOME_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    override fun isDefaultLauncher(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = appContext.getSystemService(Context.ROLE_SERVICE) as? RoleManager
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return roleManager.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
        }
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.resolveActivity(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return resolved?.activityInfo?.packageName == appContext.packageName
    }

    override fun registerPackageChangeCallback(onPackagesChanged: () -> Unit): () -> Unit {
        return registerPackageEventCallback(
            onPackageRemoved = {},
            onPackagesChanged = onPackagesChanged
        )
    }

    override fun registerPackageEventCallback(
        onPackageRemoved: (String) -> Unit,
        onPackagesChanged: () -> Unit
    ): () -> Unit {
        val service = launcherApps ?: return {}
        val callback = object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String?, user: UserHandle?) {
                if (packageName != null) {
                    lastSeenUpdateTimes.remove(packageName)
                    if (packageName == activeIconPackRef.get()) {
                        activeIconPackRef.compareAndSet(packageName, null)
                        iconPackProvider.invalidatePackCache(packageName)
                        clearIconCache()
                    } else {
                        invalidatePackageIcon(packageName)
                    }
                    onPackageRemoved(packageName)
                }
                onPackagesChanged()
            }

            override fun onPackageAdded(packageName: String?, user: UserHandle?) {
                if (packageName != null) {
                    if (packageName == activeIconPackRef.get()) {
                        iconPackProvider.invalidatePackCache(packageName)
                        clearIconCache()
                    } else {
                        invalidatePackageIcon(packageName)
                    }
                }
                onPackagesChanged()
            }

            override fun onPackageChanged(packageName: String?, user: UserHandle?) {
                if (packageName != null) {
                    if (packageName == activeIconPackRef.get()) {
                        iconPackProvider.invalidatePackCache(packageName)
                        clearIconCache()
                    } else {
                        invalidatePackageIcon(packageName)
                    }
                }
                onPackagesChanged()
            }

            override fun onPackagesAvailable(
                packageNames: Array<out String>?,
                user: UserHandle?,
                replacing: Boolean
            ) {
                packageNames?.forEach { pkg ->
                    if (pkg == activeIconPackRef.get()) {
                        iconPackProvider.invalidatePackCache(pkg)
                        clearIconCache()
                    } else {
                        invalidatePackageIcon(pkg)
                    }
                }
                onPackagesChanged()
            }

            override fun onPackagesUnavailable(
                packageNames: Array<out String>?,
                user: UserHandle?,
                replacing: Boolean
            ) {
                packageNames?.forEach { pkg ->
                    if (pkg == activeIconPackRef.get()) {
                        activeIconPackRef.compareAndSet(pkg, null)
                        iconPackProvider.invalidatePackCache(pkg)
                        clearIconCache()
                    } else {
                        invalidatePackageIcon(pkg)
                    }
                }
                onPackagesChanged()
            }
        }

        return try {
            service.registerCallback(callback)
            val unregister: () -> Unit = {
                runCatching { service.unregisterCallback(callback) }
            }
            unregister
        } catch (_: Exception) {
            {}
        }
    }

    override fun release() {
        cancelAllInFlightLoads()
        iconLoaderScope.cancel()
    }

    private fun Drawable.toScaledCachedEntry(maxPx: Int): CachedIconEntry? {
        return try {
            if (this is BitmapDrawable && bitmap != null && !bitmap.isRecycled) {
                val src = bitmap
                if (src.width <= 0 || src.height <= 0) return null
                val finalBitmap = if (src.width <= maxPx && src.height <= maxPx) {
                    // Copy safely only if hardware-backed; otherwise reuse immutable bitmap directly
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        src.config == Bitmap.Config.HARDWARE
                    ) {
                        src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                    } else {
                        src
                    }
                } else {
                    val scale = minOf(maxPx.toFloat() / src.width, maxPx.toFloat() / src.height)
                    val w = (src.width * scale).toInt().coerceAtLeast(1)
                    val h = (src.height * scale).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(src, w, h, true)
                }
                val bytes = finalBitmap.allocationByteCount.coerceAtLeast(
                    finalBitmap.width * finalBitmap.height * 4
                )
                return CachedIconEntry(finalBitmap.asImageBitmap(), bytes)
            }

            val rawW = intrinsicWidth.takeIf { it > 0 } ?: maxPx
            val rawH = intrinsicHeight.takeIf { it > 0 } ?: maxPx
            val scale = minOf(1f, minOf(maxPx.toFloat() / rawW, maxPx.toFloat() / rawH))
            val width = (rawW * scale).toInt().coerceIn(1, maxPx)
            val height = (rawH * scale).toInt().coerceIn(1, maxPx)

            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            // Preserve aspect ratio cleanly without distorting non-square drawables
            setBounds(0, 0, canvas.width, canvas.height)
            draw(canvas)

            val bytes = bitmap.allocationByteCount.coerceAtLeast(width * height * 4)
            CachedIconEntry(bitmap.asImageBitmap(), bytes)
        } catch (_: OutOfMemoryError) {
            iconCache.trimToFraction(0.5f)
            null
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val MAX_ICON_PX = 144
        private const val MAX_SHORTCUTS_PER_APP = 4

        /**
         * Computes a Unicode-aware alphabetical section character.
         * - Latin letters (including accented Latin like É, Ü) group under base A–Z.
         * - Non-Latin alphabetic letters (Persian, Arabic, Cyrillic, Greek, CJK, etc.)
         *   preserve their script letter for native alphabetical grouping.
         * - Digits (ASCII & Unicode such as ۰–۹) and symbols group under '#'.
         */
        fun computeSectionLetter(label: String): Char {
            val trimmed = label.trim()
            val first = trimmed.firstOrNull() ?: return '#'
            if (!Character.isLetter(first)) return '#'

            // Normalize Persian/Arabic Alef variants so آ / أ / إ group naturally with ا
            if (first == 'آ' || first == 'أ' || first == 'إ' || first == 'ٱ') {
                return 'ا'
            }
            if (first == 'ي') return 'ی'
            if (first == 'ك') return 'ک'

            // Fold accented Latin characters (e.g. É -> E, ü -> U) while preserving non-Latin scripts
            if (Character.UnicodeScript.of(first.code) == Character.UnicodeScript.LATIN) {
                val decomposed = Normalizer.normalize(first.toString(), Normalizer.Form.NFD)
                val base = decomposed.firstOrNull { Character.isLetter(it) } ?: first
                return base.uppercaseChar()
            }

            return first.uppercaseChar()
        }

        /**
         * Normalizes text for case-insensitive and Persian/Arabic keyboard-tolerant search.
         */
        fun normalizeSearchText(text: String, locale: Locale = Locale.getDefault()): String {
            return text.trim()
                .lowercase(locale)
                .replace('ي', 'ی')
                .replace('ك', 'ک')
                .replace('آ', 'ا')
                .replace('أ', 'ا')
                .replace('إ', 'ا')
        }

        /**
         * Sorts apps using a locale-aware Collator with '#' (digits/symbols) placed last.
         */
        fun sortAppsLocaleAware(
            apps: List<AppInfo>,
            locale: Locale = Locale.getDefault()
        ): List<AppInfo> {
            val collator = Collator.getInstance(locale).apply {
                strength = Collator.PRIMARY
            }
            return apps.sortedWith { a, b ->
                val aHash = if (a.sectionLetter == '#') 1 else 0
                val bHash = if (b.sectionLetter == '#') 1 else 0
                if (aHash != bHash) return@sortedWith aHash - bHash

                val labelCmp = collator.compare(a.label, b.label)
                if (labelCmp != 0) return@sortedWith labelCmp

                a.packageName.compareTo(b.packageName)
            }
        }
    }
}
