package com.example.data.iconpack

import androidx.compose.runtime.Immutable

/**
 * Discovered standard Android launcher icon pack (Nova/ADW theme conventions).
 */
@Immutable
data class IconPackInfo(
    val packageName: String,
    val label: String
)

/**
 * Parsed lookup index from an icon pack's `appfilter.xml`.
 *
 * Supports exact `packageName/activityName` matches as well as package-level fallbacks
 * when an app updates its launcher activity name.
 */
data class AppFilterIndex(
    val componentMap: Map<String, String>,
    val packageFallbackMap: Map<String, String>
) {
    fun lookupDrawableName(packageName: String, activityName: String): String? {
        val exact = componentMap["$packageName/$activityName"]
        if (!exact.isNullOrBlank()) return exact

        if (activityName.startsWith("$packageName.")) {
            val shortActivity = activityName.removePrefix(packageName)
            val shortMatch = componentMap["$packageName/$shortActivity"]
            if (!shortMatch.isNullOrBlank()) return shortMatch
        } else if (activityName.startsWith(".")) {
            val expandedMatch = componentMap["$packageName/$packageName$activityName"]
            if (!expandedMatch.isNullOrBlank()) return expandedMatch
        }

        return packageFallbackMap[packageName]?.takeIf { it.isNotBlank() }
    }

    companion object {
        val EMPTY = AppFilterIndex(emptyMap(), emptyMap())
    }
}

sealed interface AppFilterParseResult {
    data class Success(val index: AppFilterIndex) : AppFilterParseResult
    data class Failure(val reason: String) : AppFilterParseResult
}
