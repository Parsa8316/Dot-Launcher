package com.example.data.iconpack

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.io.StringReader

/**
 * Resilient parser for standard Android icon pack `appfilter.xml` files.
 *
 * Supports entries like:
 * `<item component="ComponentInfo{com.whatsapp/com.whatsapp.Main}" drawable="whatsapp" />`
 * as well as package-only component entries (`ComponentInfo{com.whatsapp}`).
 */
object AppFilterParser {

    private const val MAX_ENTRIES = 25_000
    private val COMPONENT_INFO_REGEX = Regex("""^ComponentInfo\{([^/}]+)(?:/([^}]+))?\}$""")

    fun parse(xmlContent: String): AppFilterParseResult {
        if (xmlContent.isBlank()) {
            return AppFilterParseResult.Failure("Empty appfilter.xml")
        }
        return runCatching {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = false
            }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xmlContent))
            parseFromPullParser(parser)
        }.getOrElse { error ->
            AppFilterParseResult.Failure(error.message ?: "Malformed appfilter.xml")
        }
    }

    fun parse(inputStream: InputStream): AppFilterParseResult {
        return runCatching {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = false
            }
            val parser = factory.newPullParser()
            parser.setInput(inputStream, "UTF-8")
            parseFromPullParser(parser)
        }.getOrElse { error ->
            AppFilterParseResult.Failure(error.message ?: "Malformed appfilter.xml")
        }
    }

    fun parseFromPullParser(parser: XmlPullParser): AppFilterParseResult {
        val componentMap = LinkedHashMap<String, String>()
        val packageFallbackMap = LinkedHashMap<String, String>()
        var parsedCount = 0

        return runCatching {
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT && parsedCount < MAX_ENTRIES) {
                if (eventType == XmlPullParser.START_TAG && parser.name == "item") {
                    val componentRaw = parser.getAttributeValue(null, "component")?.trim()
                    val drawableRaw = parser.getAttributeValue(null, "drawable")?.trim()
                    if (!componentRaw.isNullOrEmpty() && !drawableRaw.isNullOrEmpty()) {
                        val match = COMPONENT_INFO_REGEX.matchEntire(componentRaw)
                        if (match != null) {
                            val pkg = match.groupValues[1].trim()
                            val cls = match.groupValues[2].trim()
                            if (pkg.isNotEmpty()) {
                                parsedCount++
                                if (cls.isNotEmpty()) {
                                    val expandedCls = if (cls.startsWith(".")) "$pkg$cls" else cls
                                    componentMap["$pkg/$expandedCls"] = drawableRaw
                                    componentMap["$pkg/$cls"] = drawableRaw
                                }
                                packageFallbackMap.putIfAbsent(pkg, drawableRaw)
                            }
                        }
                    }
                }
                eventType = parser.next()
            }
            AppFilterParseResult.Success(
                AppFilterIndex(
                    componentMap = componentMap,
                    packageFallbackMap = packageFallbackMap
                )
            )
        }.getOrElse { error ->
            AppFilterParseResult.Failure(error.message ?: "Malformed appfilter.xml")
        }
    }
}
