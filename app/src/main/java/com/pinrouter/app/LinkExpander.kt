package com.pinrouter.app

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Follows short map links and re-parses every hop.
 * Network I/O — call off the main thread.
 */
object LinkExpander {
    private const val MAX_HOPS = 5
    private const val TIMEOUT_MS = 4_000
    private const val MAX_BODY = 256 * 1024

    private val SHORT_HOST_SUFFIXES = listOf(
        "maps.app.goo.gl",
        "goo.gl",
        "google.com",
        "maps.apple.com",
        "yandex.com",
        "yandex.ru",
        "yandex.com.tr",
        "waze.com",
        "plus.codes",
        "osmand.net",
        "openstreetmap.org",
        "osm.org",
        "here.com",
        "magicearth.com",
        "mapy.cz",
        "mapy.com",
        "2gis.ru",
        "2gis.com",
        "ge0.me",
        "omaps.app",
        "comaps.at"
    )

    fun needsExpansion(text: String): Boolean {
        val url = extractHttpUrl(text) ?: return false
        val host = hostOf(url)?.lowercase(Locale.US) ?: return false
        return isAllowedHost(host) && (
            host.contains("goo.gl") ||
                host.startsWith("maps.app.") ||
                host.contains("yandex.") && url.contains("/-/") ||
                host.contains("waze.com") && (url.contains("/ul/") || url.contains("?h=")) ||
                host == "plus.codes" ||
                host.contains("ge0.me") ||
                host.contains("2gis.")
            )
    }

    fun expandAndParse(raw: String, preferredLabel: String? = null): ParsedPin {
        val direct = Parser.parse(raw, preferredLabel)
        if (direct.hasCoordinates) return direct

        val startUrl = extractHttpUrl(Parser.normalize(raw)) ?: return direct
        var current = Parser.unwrapContinue(startUrl)
        val visited = linkedSetOf<String>()

        repeat(MAX_HOPS) {
            if (!visited.add(current)) return@repeat
            val hopPin = Parser.parse(current, preferredLabel)
            if (hopPin.hasCoordinates) return hopPin

            val result = fetch(current) ?: return direct
            val next = result.redirectUrl
            if (next != null) {
                val unwrapped = Parser.unwrapContinue(next)
                val nextPin = Parser.parse(unwrapped, preferredLabel)
                if (nextPin.hasCoordinates) return nextPin
                current = unwrapped
            } else {
                val htmlPin = Parser.parseHtmlSnippet(result.body, preferredLabel)
                if (htmlPin != null) return htmlPin
                val bodyPin = Parser.parse(result.body, preferredLabel)
                if (bodyPin.hasCoordinates) return bodyPin
                return direct
            }
        }

        val finalFetch = fetch(current)
        if (finalFetch != null) {
            val htmlPin = Parser.parseHtmlSnippet(finalFetch.body, preferredLabel)
            if (htmlPin != null) return htmlPin
            val bodyPin = Parser.parse(finalFetch.body, preferredLabel)
            if (bodyPin.hasCoordinates) return bodyPin
            if (finalFetch.redirectUrl != null) {
                val p = Parser.parse(finalFetch.redirectUrl, preferredLabel)
                if (p.hasCoordinates) return p
            }
        }
        return direct
    }

    private data class FetchResult(val redirectUrl: String?, val body: String)

    private fun fetch(urlString: String): FetchResult? {
        if (!urlString.startsWith("https://", ignoreCase = true)) return null
        val host = hostOf(urlString) ?: return null
        if (!isAllowedHost(host)) return null

        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "PinRouter/1.0")
            }
            val code = connection.responseCode
            val location = connection.getHeaderField("Location")
            if (code in 300..399 && !location.isNullOrBlank()) {
                val absolute = resolveUrl(urlString, location)
                if (absolute.startsWith("https://", ignoreCase = true) &&
                    isAllowedHost(hostOf(absolute) ?: "")
                ) {
                    return FetchResult(absolute, "")
                }
                return null
            }
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { readLimited(it) } ?: ""
            FetchResult(null, body)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun readLimited(stream: java.io.InputStream): String {
        val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
        val sb = StringBuilder()
        val buf = CharArray(4096)
        var total = 0
        while (total < MAX_BODY) {
            val n = reader.read(buf, 0, minOf(buf.size, MAX_BODY - total))
            if (n < 0) break
            sb.append(buf, 0, n)
            total += n
        }
        return sb.toString()
    }

    /** Visible for unit tests — host allow-list for short-link expansion. */
    fun isAllowedHost(host: String): Boolean {
        val h = host.lowercase(Locale.US)
        return SHORT_HOST_SUFFIXES.any { suffix ->
            h == suffix || h.endsWith(".$suffix")
        }
    }

    fun extractHttpUrl(text: String): String? {
        val m = Regex("""https?://[^\s<>"')\]]+""", RegexOption.IGNORE_CASE).find(text)
            ?: return null
        return m.value.trimEnd('.', ',', ';', ')', ']')
    }

    private fun hostOf(url: String): String? = try {
        URL(url).host
    } catch (_: Exception) {
        null
    }

    private fun resolveUrl(base: String, location: String): String {
        return try {
            URL(URL(base), location).toString()
        } catch (_: Exception) {
            location
        }
    }
}
