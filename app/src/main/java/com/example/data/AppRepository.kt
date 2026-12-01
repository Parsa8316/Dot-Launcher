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
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

interface AppRepository {
    suspend fun loadInstalledApps(): List<AppInfo>
    fun getCachedIcon(componentKey: String): ImageBitmap?
    suspend fun loadAppIcon(app: AppInfo): ImageBitmap?
    fun cachedIconCount(): Int
    fun clearIconCache()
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
}

class AndroidAppRepository(
    context: Context
) : AppRepository {

    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager
    private val launcherApps: LauncherApps? =
        appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
    private val myUserHandle: UserHandle = Process.myUserHandle()

    // Memory-bounded icon cache: scaled to MAX_ICON_PX so even 160 icons stay under ~10 MB RAM
    private val iconCache = object : LruCache<String, ImageBitmap>(MAX_CACHED_ICONS) {}

    override suspend fun loadInstalledApps(): List<AppInfo> = withContext(Dispatchers.IO) {
        val selfPackage = appContext.packageName
        val discovered = mutableListOf<AppInfo>()

        val activities = runCatching {
            launcherApps?.getActivityList(null, myUserHandle).orEmpty()
        }.getOrDefault(emptyList())

        if (activities.isNotEmpty()) {
            for (info in activities) {
                val component = info.componentName
                if (component.packageName == selfPackage) continue
                val label = info.label?.toString()?.trim().orEmpty().ifEmpty { component.packageName }
                val isSystem = (info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (info.applicationInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                discovered.add(
                    AppInfo(
                        packageName = component.packageName,
                        activityName = component.className,
                        label = label,
                        normalizedLabel = label.lowercase(Locale.getDefault()),
                        sectionLetter = computeSectionLetter(label),
                        isSystemApp = isSystem
                    )
                )
            }
        } else {
            // Fallback for environments where LauncherApps returns empty (e.g., Robolectric or restricted profiles)
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(intent, 0)
            }

            for (resolveInfo in resolveInfos) {
                val activityInfo = resolveInfo.activityInfo ?: continue
                if (activityInfo.packageName == selfPackage) continue
                val label = resolveInfo.loadLabel(packageManager).toString().trim()
                    .ifEmpty { activityInfo.packageName }
                val appFlags = activityInfo.applicationInfo?.flags ?: 0
                val isSystem = (appFlags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (appFlags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                discovered.add(
                    AppInfo(
                        packageName = activityInfo.packageName,
                        activityName = activityInfo.name,
                        label = label,
                        normalizedLabel = label.lowercase(Locale.getDefault()),
                        sectionLetter = computeSectionLetter(label),
                        isSystemApp = isSystem
                    )
                )
            }
        }

        discovered
            .distinctBy { it.componentKey }
            .sortedWith(
                compareBy<AppInfo> { if (it.sectionLetter == '#') 1 else 0 }
                    .thenBy { it.normalizedLabel }
                    .thenBy { it.packageName }
            )
    }

    override fun getCachedIcon(componentKey: String): ImageBitmap? = iconCache.get(componentKey)

    override suspend fun loadAppIcon(app: AppInfo): ImageBitmap? {
        iconCache.get(app.componentKey)?.let { return it }

        return withContext(Dispatchers.IO) {
            iconCache.get(app.componentKey)?.let { return@withContext it }

            val drawable = runCatching {
                val component = ComponentName(app.packageName, app.activityName)
                val activityInfo = launcherApps?.resolveActivity(
                    Intent(Intent.ACTION_MAIN).setComponent(component),
                    myUserHandle
                )
                activityInfo?.getBadgedIcon(0) ?: packageManager.getActivityIcon(component)
            }.getOrNull() ?: runCatching {
                packageManager.getApplicationIcon(app.packageName)
            }.getOrNull()

            val bitmap = drawable?.toScaledImageBitmap(MAX_ICON_PX)
            if (bitmap != null) {
                iconCache.put(app.componentKey, bitmap)
            }
            bitmap
        }
    }

    override fun cachedIconCount(): Int = iconCache.size()

    override fun clearIconCache() {
        iconCache.evictAll()
    }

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

            runCatching {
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
                            icon = iconDrawable?.toScaledImageBitmap(72)
                        )
                    }
                    .filter { it.shortLabel.isNotBlank() }
            }.getOrDefault(emptyList())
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
        val service = launcherApps ?: return {}
        val callback = object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String?, user: UserHandle?) {
                if (packageName != null) evictPackageIcons(packageName)
                onPackagesChanged()
            }

            override fun onPackageAdded(packageName: String?, user: UserHandle?) {
                onPackagesChanged()
            }

            override fun onPackageChanged(packageName: String?, user: UserHandle?) {
                if (packageName != null) evictPackageIcons(packageName)
                onPackagesChanged()
            }

            override fun onPackagesAvailable(
                packageNames: Array<out String>?,
                user: UserHandle?,
                replacing: Boolean
            ) {
                onPackagesChanged()
            }

            override fun onPackagesUnavailable(
                packageNames: Array<out String>?,
                user: UserHandle?,
                replacing: Boolean
            ) {
                packageNames?.forEach { evictPackageIcons(it) }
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

    private fun evictPackageIcons(packageName: String) {
        val prefix = "$packageName/"
        val snapshotKeys = iconCache.snapshot().keys
        for (key in snapshotKeys) {
            if (key.startsWith(prefix)) {
                iconCache.remove(key)
            }
        }
    }

    private fun Drawable.toScaledImageBitmap(maxPx: Int): ImageBitmap? = runCatching {
        if (this is BitmapDrawable && bitmap != null && !bitmap.isRecycled) {
            val src = bitmap
            if (src.width <= maxPx && src.height <= maxPx) {
                return@runCatching src.asImageBitmap()
            }
            val scale = minOf(maxPx.toFloat() / src.width, maxPx.toFloat() / src.height)
            val w = (src.width * scale).toInt().coerceAtLeast(1)
            val h = (src.height * scale).toInt().coerceAtLeast(1)
            return@runCatching Bitmap.createScaledBitmap(src, w, h, true).asImageBitmap()
        }

        val width = intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(maxPx) ?: maxPx
        val height = intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(maxPx) ?: maxPx
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        setBounds(0, 0, canvas.width, canvas.height)
        draw(canvas)
        bitmap.asImageBitmap()
    }.getOrNull()

    companion object {
        private const val MAX_CACHED_ICONS = 160
        private const val MAX_ICON_PX = 128
        private const val MAX_SHORTCUTS_PER_APP = 4

        fun computeSectionLetter(label: String): Char {
            val first = label.trim().firstOrNull()?.uppercaseChar() ?: return '#'
            return if (first in 'A'..'Z') first else '#'
        }
    }
}
