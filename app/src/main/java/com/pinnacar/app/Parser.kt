package com.pinnacar.app

import java.net.URLDecoder
import java.util.Locale
import java.util.regex.Pattern

data class ParsedPin(
    val lat: Double,
    val lon: Double,
    val label: String,
    val hasCoordinates: Boolean
)

/**
 * Offline map-link / coordinate parser (GeoShare-style URL formats; original code).
 * Order: geo → Google → Apple → Yandex → Waze → OSM/OsmAnd → HERE → Magic Earth →
 * Mapy.com → 2GIS → Plus Codes → DMS → raw pairs → place-name fallback.
 */
object Parser {
    private val ARABIC_INDIC = mapOf(
        '٠' to '0', '١' to '1', '٢' to '2', '٣' to '3', '٤' to '4',
        '٥' to '5', '٦' to '6', '٧' to '7', '٨' to '8', '٩' to '9',
        '٫' to '.', '،' to ','
    )

    private val GEO_PATTERN = Pattern.compile(
        """(?i)^geo:(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)(?:\?(.*))?$"""
    )
    private val GOOGLE_3D4D = Pattern.compile("""!3d(-?\d+(?:\.\d+)?)!4d(-?\d+(?:\.\d+)?)""")
    private val AT_LAT_LON = Pattern.compile("""@(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)""")
    private val RAW_PAIR = Pattern.compile(
        """(-?\d+\.\d{3,})\s*[,]\s*(-?\d+\.\d{3,})"""
    )
    private val QUERY_PARAM = Pattern.compile(
        """(?:^|[?&#])(q|daddr|destination|ll|lat|lon|lng|mlat|mlon|pin|x|y|map|to|rtext|pt)=([^&#]*)"""
    )
    // Yandex whatshere[point]=lon,lat
    private val YANDEX_POINT = Pattern.compile(
        """(?i)whatshere(?:%5B|\[)point(?:%5D|])=(-?\d+(?:\.\d+)?)(?:%2C|,)(-?\d+(?:\.\d+)?)"""
    )
    // OSM / OsmAnd fragment map=z/lat/lon or z/lat/lon
    private val MAP_FRAGMENT = Pattern.compile(
        """(?i)(?:map=)?(\d+(?:\.\d+)?)/(-?\d+(?:\.\d+)?)/(-?\d+(?:\.\d+)?)"""
    )
    // Waze to=ll.lat,lon
    private val WAZE_TO_LL = Pattern.compile(
        """(?i)(?:^|[?&])to=ll\.(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)"""
    )
    // 2GIS /geo/lon,lat
    private val TWO_GIS_GEO = Pattern.compile(
        """(?i)(?:2gis\.[^/\s]+)/geo/(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)"""
    )
    // HERE map=lat,lon,zoom
    private val HERE_MAP = Pattern.compile(
        """(?i)(?:^|[?&])map=(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?),"""
    )
    // DMS e.g. 41°24'12.2"N 2°10'26.5"E or 31°57′N 35°56′E
    private val DMS = Pattern.compile(
        """(?ix)
        ([NS])?\s*(-?\d{1,3})\s*[°\u00B0]\s*
        (?:(\d{1,2})\s*['\u2032\u2019]\s*)?
        (?:(\d{1,2}(?:\.\d+)?)\s*(?:"|\u2033|\u201D)?\s*)?
        ([NS])?
        [\s,]+
        ([EW])?\s*(-?\d{1,3})\s*[°\u00B0]\s*
        (?:(\d{1,2})\s*['\u2032\u2019]\s*)?
        (?:(\d{1,2}(?:\.\d+)?)\s*(?:"|\u2033|\u201D)?\s*)?
        ([EW])?
        """
    )
    // Decimal degrees with hemisphere: 50.21972° N, 0.68453° W
    private val DEG_HEMI = Pattern.compile(
        """(?ix)
        (-?\d+(?:\.\d+)?)\s*[°\u00B0]?\s*([NS])
        [\s,]+
        (-?\d+(?:\.\d+)?)\s*[°\u00B0]?\s*([EW])
        """
    )

    fun normalize(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            sb.append(ARABIC_INDIC[ch] ?: ch)
        }
        return sb.toString().trim()
            .replace('\u00A0', ' ')
            .replace('′', '\'')
            .replace('″', '"')
            .replace('’', '\'')
            .replace('”', '"')
    }

    fun parse(raw: String, preferredLabel: String? = null): ParsedPin {
        val text = normalize(raw)

        sequenceOf(
            { parseGeo(text) },
            { parseGooglePatterns(text) },
            { parseApplePatterns(text) },
            { parseYandex(text) },
            { parseWaze(text) },
            { parseOsmFamily(text) },
            { parseHere(text) },
            { parseLatLonParams(text) }, // Magic Earth, generic lat=/lon=
            { parseMapy(text) },
            { parse2Gis(text) },
            { parsePlusCode(text) },
            { parseDms(text) },
            { parseRawPair(text) }
        ).forEach { attempt ->
            val ll = attempt() ?: return@forEach
            val pin = finalize(ll, preferredLabel, text) ?: return@forEach
            return pin
        }

        val place = preferredLabel?.takeIf { it.isNotBlank() }
            ?: extractPlaceName(text)
            ?: "Shared pin"
        return ParsedPin(0.0, 0.0, clipLabel(place), hasCoordinates = false)
    }

    fun parseHtmlSnippet(html: String, preferredLabel: String? = null): ParsedPin? {
        val og = Regex("""(?is)<meta[^>]+property=["']og:url["'][^>]+content=["']([^"']+)["']""")
            .find(html)?.groupValues?.get(1)
            ?: Regex("""(?is)<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:url["']""")
                .find(html)?.groupValues?.get(1)
        if (og != null) {
            val pin = parse(og, preferredLabel)
            if (pin.hasCoordinates) return pin
        }
        // Common JSON / HTML embeds (may false-match non-geo numbers — validate ranges)
        val latLonJson = Regex(
            """(?i)"(?:latitude|lat)"\s*:\s*(-?\d+(?:\.\d+)?)\s*,\s*"(?:longitude|lng|lon)"\s*:\s*(-?\d+(?:\.\d+)?)"""
        ).findAll(html)
        for (latLonJsonMatch in latLonJson) {
            val lat = latLonJsonMatch.groupValues[1].toDoubleOrNull()
            val lon = latLonJsonMatch.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null) {
                val pin = finalize(LatLon(lat, lon, null), preferredLabel, html)
                if (pin != null) return pin
            }
        }
        val pin = parse(html, preferredLabel)
        return if (pin.hasCoordinates) pin else null
    }

    private data class LatLon(val lat: Double, val lon: Double, val labelHint: String?)

    /** Null when lat/lon are out of range (HTML false positives must not crash). */
    private fun finalize(ll: LatLon, preferredLabel: String?, source: String): ParsedPin? {
        if (!isValid(ll.lat, ll.lon)) return null
        val label = preferredLabel?.takeIf { it.isNotBlank() }
            ?: ll.labelHint?.takeIf { it.isNotBlank() }
            ?: extractPlaceName(source)
            ?: "Shared pin"
        return ParsedPin(formatCoord(ll.lat), formatCoord(ll.lon), clipLabel(label), true)
    }

    private fun parseGeo(text: String): LatLon? {
        val m = GEO_PATTERN.matcher(text.trim())
        if (!m.find()) {
            val embedded = Pattern.compile(
                """(?i)geo:(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)(?:\?([^\s]*))?"""
            ).matcher(text)
            if (!embedded.find()) return null
            val lat = embedded.group(1)?.toDoubleOrNull() ?: return null
            val lon = embedded.group(2)?.toDoubleOrNull() ?: return null
            val q = embedded.group(3)?.let { queryValue(it, "q") }
            return LatLon(lat, lon, q)
        }
        val lat = m.group(1)?.toDoubleOrNull() ?: return null
        val lon = m.group(2)?.toDoubleOrNull() ?: return null
        val q = m.group(3)?.let { queryValue(it, "q") }
        return LatLon(lat, lon, q)
    }

    private fun parseGooglePatterns(text: String): LatLon? {
        GOOGLE_3D4D.matcher(text).let { m ->
            if (m.find()) {
                val lat = m.group(1)?.toDoubleOrNull()
                val lon = m.group(2)?.toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        AT_LAT_LON.matcher(text).let { m ->
            if (m.find()) {
                val lat = m.group(1)?.toDoubleOrNull()
                val lon = m.group(2)?.toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        return parseQueryCoords(text)
    }

    private fun parseApplePatterns(text: String): LatLon? = parseQueryCoords(text)

    /** Yandex: ll / whatshere[point] / pt / rtext use lon,lat order. */
    private fun parseYandex(text: String): LatLon? {
        if (!text.contains("yandex.", ignoreCase = true)) return null
        YANDEX_POINT.matcher(text).let { m ->
            if (m.find()) {
                val lon = m.group(1)?.toDoubleOrNull()
                val lat = m.group(2)?.toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        val ll = queryParam(text, "ll")
        if (ll != null) {
            val parts = ll.split(',')
            if (parts.size >= 2) {
                val lon = parts[0].toDoubleOrNull()
                val lat = parts[1].toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        val pt = queryParam(text, "pt")
        if (pt != null) {
            // pt=lon,lat~... take first
            val first = pt.split('~', ';').first()
            val parts = first.split(',')
            if (parts.size >= 2) {
                val lon = parts[0].toDoubleOrNull()
                val lat = parts[1].toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        val rtext = queryParam(text, "rtext")
        if (rtext != null) {
            // rtext=lat,lon~lat,lon — Yandex rtext is lat,lon
            val last = rtext.split('~').last()
            val parts = last.split(',')
            if (parts.size >= 2) {
                val lat = parts[0].toDoubleOrNull()
                val lon = parts[1].toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        return null
    }

    private fun parseWaze(text: String): LatLon? {
        if (!text.contains("waze.com", ignoreCase = true)) return null
        WAZE_TO_LL.matcher(text).let { m ->
            if (m.find()) {
                val lat = m.group(1)?.toDoubleOrNull()
                val lon = m.group(2)?.toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        val ll = queryParam(text, "ll")
        if (ll != null) {
            val parts = ll.split(',')
            if (parts.size >= 2) {
                val lat = parts[0].toDoubleOrNull()
                val lon = parts[1].toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        return null
    }

    private fun parseOsmFamily(text: String): LatLon? {
        val isOsm = text.contains("openstreetmap.org", true) || text.contains("osm.org", true)
        val isOsmAnd = text.contains("osmand.net", true)
        if (!isOsm && !isOsmAnd) return null

        val pin = queryParam(text, "pin") ?: queryParam(text, "finish")
        if (pin != null) {
            val parts = pin.split(',')
            if (parts.size >= 2) {
                val lat = parts[0].toDoubleOrNull()
                val lon = parts[1].toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        val mlat = queryParam(text, "mlat")?.toDoubleOrNull()
        val mlon = queryParam(text, "mlon")?.toDoubleOrNull()
        if (mlat != null && mlon != null) return LatLon(mlat, mlon, null)

        val lat = queryParam(text, "lat")?.toDoubleOrNull()
        val lon = queryParam(text, "lon")?.toDoubleOrNull()
            ?: queryParam(text, "lng")?.toDoubleOrNull()
        if (lat != null && lon != null) return LatLon(lat, lon, null)

        val hash = text.substringAfter('#', missingDelimiterValue = "")
        if (hash.isNotBlank()) {
            val m = MAP_FRAGMENT.matcher(hash)
            if (m.find()) {
                // map=z/lat/lon
                val a = m.group(2)?.toDoubleOrNull()
                val b = m.group(3)?.toDoubleOrNull()
                if (a != null && b != null) return LatLon(a, b, null)
            }
        }
        return null
    }

    private fun parseHere(text: String): LatLon? {
        if (!text.contains("here.com", ignoreCase = true)) return null
        HERE_MAP.matcher(text).let { m ->
            if (m.find()) {
                val lat = m.group(1)?.toDoubleOrNull()
                val lon = m.group(2)?.toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        // path …/latitude,longitude or …/lat,lon/
        val pathPair = Regex("""/(-?\d+\.\d+),(-?\d+\.\d+)(?:/|$|\?)""").find(text)
        if (pathPair != null) {
            val lat = pathPair.groupValues[1].toDoubleOrNull()
            val lon = pathPair.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null) return LatLon(lat, lon, null)
        }
        return parseLatLonParams(text)
    }

    private fun parseLatLonParams(text: String): LatLon? {
        val lat = queryParam(text, "lat")?.toDoubleOrNull()
        val lon = queryParam(text, "lon")?.toDoubleOrNull()
            ?: queryParam(text, "lng")?.toDoubleOrNull()
        if (lat != null && lon != null) return LatLon(lat, lon, queryParam(text, "q") ?: queryParam(text, "name"))
        return null
    }

    private fun parseMapy(text: String): LatLon? {
        if (!text.contains("mapy.", ignoreCase = true)) return null
        val y = queryParam(text, "y")?.toDoubleOrNull()
        val x = queryParam(text, "x")?.toDoubleOrNull()
        if (y != null && x != null) return LatLon(y, x, null)
        val id = queryParam(text, "id")
        if (id != null) {
            val parts = id.split(',')
            if (parts.size >= 2) {
                // id often lon,lat
                val lon = parts[0].toDoubleOrNull()
                val lat = parts[1].toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        return null
    }

    private fun parse2Gis(text: String): LatLon? {
        TWO_GIS_GEO.matcher(text).let { m ->
            if (m.find()) {
                val lon = m.group(1)?.toDoubleOrNull()
                val lat = m.group(2)?.toDoubleOrNull()
                if (lat != null && lon != null) return LatLon(lat, lon, null)
            }
        }
        return null
    }

    private fun parsePlusCode(text: String): LatLon? {
        val pair = PlusCodes.findInText(text) ?: return null
        return LatLon(pair.first, pair.second, null)
    }

    private fun parseDms(text: String): LatLon? {
        DEG_HEMI.matcher(text).let { m ->
            if (m.find()) {
                var lat = m.group(1)?.toDoubleOrNull() ?: return@let
                var lon = m.group(3)?.toDoubleOrNull() ?: return@let
                if (m.group(2).equals("S", true)) lat = -kotlin.math.abs(lat)
                if (m.group(2).equals("N", true)) lat = kotlin.math.abs(lat)
                if (m.group(4).equals("W", true)) lon = -kotlin.math.abs(lon)
                if (m.group(4).equals("E", true)) lon = kotlin.math.abs(lon)
                return LatLon(lat, lon, null)
            }
        }
        DMS.matcher(text).let { m ->
            if (!m.find()) return null
            val lat = dmsToDecimal(
                hemiBefore = m.group(1),
                deg = m.group(2),
                min = m.group(3),
                sec = m.group(4),
                hemiAfter = m.group(5),
                northSouth = true
            ) ?: return null
            val lon = dmsToDecimal(
                hemiBefore = m.group(6),
                deg = m.group(7),
                min = m.group(8),
                sec = m.group(9),
                hemiAfter = m.group(10),
                northSouth = false
            ) ?: return null
            return LatLon(lat, lon, null)
        }
        return null
    }

    private fun dmsToDecimal(
        hemiBefore: String?,
        deg: String?,
        min: String?,
        sec: String?,
        hemiAfter: String?,
        northSouth: Boolean
    ): Double? {
        val d = deg?.toDoubleOrNull() ?: return null
        val mi = min?.toDoubleOrNull() ?: 0.0
        val s = sec?.toDoubleOrNull() ?: 0.0
        var value = kotlin.math.abs(d) + mi / 60.0 + s / 3600.0
        if (d < 0) value = -value
        val hemi = (hemiAfter ?: hemiBefore)?.uppercase(Locale.US)
        when (hemi) {
            "S", "W" -> value = -kotlin.math.abs(value)
            "N", "E" -> value = kotlin.math.abs(value)
        }
        return value
    }

    private fun parseQueryCoords(text: String): LatLon? {
        val m = QUERY_PARAM.matcher(text)
        var best: LatLon? = null
        while (m.find()) {
            val name = m.group(1)?.lowercase(Locale.US) ?: continue
            val rawVal = decode(m.group(2) ?: continue)
            when (name) {
                "ll" -> {
                    // Apple / Google / Waze: lat,lon — Yandex handled separately
                    if (text.contains("yandex.", true)) continue
                    val parts = rawVal.split(',')
                    if (parts.size >= 2) {
                        val lat = parts[0].toDoubleOrNull()
                        val lon = parts[1].toDoubleOrNull()
                        if (lat != null && lon != null) best = LatLon(lat, lon, null)
                    }
                }
                "q", "daddr", "destination" -> {
                    val pair = RAW_PAIR.matcher(rawVal)
                    if (pair.find()) {
                        val lat = pair.group(1)?.toDoubleOrNull()
                        val lon = pair.group(2)?.toDoubleOrNull()
                        if (lat != null && lon != null) best = LatLon(lat, lon, null)
                    }
                }
            }
        }
        return best
    }

    private fun parseRawPair(text: String): LatLon? {
        val m = RAW_PAIR.matcher(text)
        if (!m.find()) return null
        val lat = m.group(1)?.toDoubleOrNull() ?: return null
        val lon = m.group(2)?.toDoubleOrNull() ?: return null
        return LatLon(lat, lon, null)
    }

    private fun extractPlaceName(text: String): String? {
        for (key in listOf("q", "daddr", "destination", "name")) {
            val rawVal = queryParam(text, key)?.trim() ?: continue
            if (rawVal.isNotBlank() && !RAW_PAIR.matcher(rawVal).find() && !looksLikeUrl(rawVal)) {
                return rawVal
            }
        }
        val geoQ = Pattern.compile("""(?i)geo:[^?]+\?q=([^&\s]+)""").matcher(text)
        if (geoQ.find()) {
            val q = decode(geoQ.group(1) ?: return null).trim()
            if (q.isNotBlank() && !RAW_PAIR.matcher(q).find()) return q
        }
        return null
    }

    private fun queryParam(text: String, key: String): String? {
        val m = Pattern.compile(
            """(?:^|[?&#])$key=([^&#]*)""",
            Pattern.CASE_INSENSITIVE
        ).matcher(text)
        return if (m.find()) decode(m.group(1) ?: return null) else null
    }

    private fun queryValue(query: String, key: String): String? {
        val m = Pattern.compile("""(?:^|&)$key=([^&]*)""", Pattern.CASE_INSENSITIVE)
            .matcher(query)
        return if (m.find()) decode(m.group(1) ?: return null) else null
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s.replace('+', ' '), "UTF-8")
    } catch (_: Exception) {
        s
    }

    private fun looksLikeUrl(s: String): Boolean =
        s.startsWith("http://", true) || s.startsWith("https://", true)

    fun isValid(lat: Double, lon: Double): Boolean =
        lat in -90.0..90.0 && lon in -180.0..180.0

    fun requireValid(lat: Double, lon: Double) {
        require(isValid(lat, lon)) { if (lat !in -90.0..90.0) "invalid lat" else "invalid lon" }
    }

    fun formatCoord(value: Double): Double =
        String.format(Locale.US, "%.6f", value).toDouble()

    fun formatCoordString(value: Double): String =
        String.format(Locale.US, "%.6f", value)

    fun clipLabel(label: String): String {
        val t = label.trim()
        return if (t.length <= 60) t else t.substring(0, 60)
    }

    fun unwrapContinue(url: String): String {
        val m = Pattern.compile("""[?&]continue=([^&]+)""", Pattern.CASE_INSENSITIVE)
            .matcher(url)
        if (!m.find()) return url
        return decode(m.group(1) ?: return url)
    }
}
