package com.example.data.iconpack

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.core.content.res.ResourcesCompat

/**
 * Discovers installed Android icon packs and resolves themed icons via `appfilter.xml`.
 */
interface IconPackProvider {
    fun discoverInstalledIconPacks(): List<IconPackInfo>
    fun isIconPackInstalled(packageName: String): Boolean
    fun loadIconDrawable(
        iconPackPackage: String,
        appPackageName: String,
        appActivityName: String
    ): Drawable?

    fun invalidatePackCache(packageName: String? = null)
}

class AndroidIconPackManager(
    context: Context
) : IconPackProvider {

    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager

    // Keep only the single active icon pack parsed in memory to bound RAM usage.
    private val cacheLock = Any()
    private var cachedPackPackage: String? = null
    private var cachedIndex: AppFilterIndex? = null

    override fun discoverInstalledIconPacks(): List<IconPackInfo> {
        val discovered = LinkedHashMap<String, IconPackInfo>()
        THEME_INTENT_ACTIONS.forEach { action ->
            val intent = Intent(action)
            val resolved = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.queryIntentActivities(
                        intent,
                        PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                }
            }.getOrDefault(emptyList())

            resolved.forEach { resolveInfo ->
                val pkg = resolveInfo.activityInfo?.packageName ?: return@forEach
                if (pkg == appContext.packageName || discovered.containsKey(pkg)) return@forEach
                val label = runCatching {
                    val appInfo = packageManager.getApplicationInfo(pkg, 0)
                    packageManager.getApplicationLabel(appInfo).toString().trim()
                }.getOrNull().takeIf { !it.isNullOrBlank() } ?: pkg
                discovered[pkg] = IconPackInfo(packageName = pkg, label = label)
            }
        }
        return discovered.values.sortedBy { it.label.lowercase() }
    }

    override fun isIconPackInstalled(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return runCatching {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            appInfo.enabled
        }.getOrDefault(false)
    }

    override fun loadIconDrawable(
        iconPackPackage: String,
        appPackageName: String,
        appActivityName: String
    ): Drawable? {
        if (iconPackPackage.isBlank()) return null
        val packResources = runCatching {
            packageManager.getResourcesForApplication(iconPackPackage)
        }.getOrNull() ?: return null

        val index = getOrLoadIndex(iconPackPackage, packResources) ?: return null
        val drawableName = index.lookupDrawableName(appPackageName, appActivityName) ?: return null
        return resolvePackDrawable(packResources, iconPackPackage, drawableName)
    }

    override fun invalidatePackCache(packageName: String?) {
        synchronized(cacheLock) {
            if (packageName == null || cachedPackPackage == packageName) {
                cachedPackPackage = null
                cachedIndex = null
            }
        }
    }

    private fun getOrLoadIndex(
        iconPackPackage: String,
        packResources: Resources
    ): AppFilterIndex? {
        synchronized(cacheLock) {
            if (cachedPackPackage == iconPackPackage) {
                return cachedIndex
            }
        }

        val parsed = loadAppFilterIndex(iconPackPackage, packResources)
        synchronized(cacheLock) {
            cachedPackPackage = iconPackPackage
            cachedIndex = parsed
        }
        return parsed
    }

    @Suppress("DiscouragedApi")
    private fun loadAppFilterIndex(
        iconPackPackage: String,
        packResources: Resources
    ): AppFilterIndex? {
        // 1. Standard XML resource: res/xml/appfilter.xml
        val xmlResId = runCatching {
            packResources.getIdentifier("appfilter", "xml", iconPackPackage)
        }.getOrDefault(0)
        if (xmlResId != 0) {
            val result = runCatching {
                packResources.getXml(xmlResId).use { parser ->
                    AppFilterParser.parseFromPullParser(parser)
                }
            }.getOrNull()
            if (result is AppFilterParseResult.Success) {
                return result.index
            }
        }

        // 2. Standard asset fallback: assets/appfilter.xml
        val assetResult = runCatching {
            packResources.assets.open("appfilter.xml").use { input ->
                AppFilterParser.parse(input)
            }
        }.getOrNull()
        return (assetResult as? AppFilterParseResult.Success)?.index
    }

    @Suppress("DiscouragedApi")
    private fun resolvePackDrawable(
        packResources: Resources,
        iconPackPackage: String,
        drawableName: String
    ): Drawable? {
        val cleanName = drawableName.substringBeforeLast('.')
        if (cleanName.isBlank()) return null

        val drawableId = runCatching {
            packResources.getIdentifier(cleanName, "drawable", iconPackPackage)
        }.getOrDefault(0)
        val resId = if (drawableId != 0) {
            drawableId
        } else {
            runCatching {
                packResources.getIdentifier(cleanName, "mipmap", iconPackPackage)
            }.getOrDefault(0)
        }
        if (resId == 0) return null

        return runCatching {
            ResourcesCompat.getDrawable(packResources, resId, null)
        }.getOrNull()
    }

    companion object {
        val THEME_INTENT_ACTIONS = listOf(
            "org.adw.launcher.THEMES",
            "org.adw.launcher.icons.ACTION_PICK_ICON",
            "com.novalauncher.THEME",
            "com.teslacoilsw.launcher.THEME",
            "com.anddoes.launcher.THEME",
            "com.gau.go.launcherex.theme"
        )
    }
}
