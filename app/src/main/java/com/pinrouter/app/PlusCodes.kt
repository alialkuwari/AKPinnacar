package com.pinrouter.app

import java.util.Locale

/**
 * Decode full (global) Open Location Codes / Plus Codes.
 *
 * Algorithm from Google's Open Location Code (Apache-2.0):
 * https://github.com/google/open-location-code
 * Local/short codes are not resolved offline.
 */
object PlusCodes {
    private const val ALPHABET = "23456789CFGHJMPQRVWX"
    private const val SEPARATOR = '+'
    private const val SEPARATOR_POSITION = 8
    private const val ENCODING_BASE = 20
    private const val PAIR_CODE_LENGTH = 10
    private const val MAX_DIGIT_COUNT = 15
    private const val GRID_COLUMNS = 4
    private const val GRID_ROWS = 5
    private const val LAT_INTEGER_MULTIPLIER = 8000L * 3125L
    private const val LNG_INTEGER_MULTIPLIER = 8000L * 1024L
    private val LAT_MSP_VALUE = LAT_INTEGER_MULTIPLIER * ENCODING_BASE * ENCODING_BASE
    private val LNG_MSP_VALUE = LNG_INTEGER_MULTIPLIER * ENCODING_BASE * ENCODING_BASE

    private val GLOBAL = Regex(
        """(?i)\b([23456789C][23456789CFGHJMPQRV][23456789CFGHJMPQRVWX]{6})\+([23456789CFGHJMPQRVWX]{2,7})\b"""
    )

    fun findInText(text: String): Pair<Double, Double>? {
        val normalized = text.uppercase(Locale.US).replace("%2B", "+")
        val m = GLOBAL.find(normalized) ?: return null
        return decodeFull(m.groupValues[1] + "+" + m.groupValues[2])
    }

    fun decode(raw: String): Pair<Double, Double>? {
        val code = raw.trim().uppercase(Locale.US).replace("%2B", "+")
        return findInText(code) ?: run {
            if (code.indexOf(SEPARATOR) == SEPARATOR_POSITION) decodeFull(code) else null
        }
    }

    private fun decodeFull(code: String): Pair<Double, Double>? {
        if (code.indexOf(SEPARATOR) != SEPARATOR_POSITION) return null
        val clean = code.replace("+", "").replace("0", "")
        if (clean.isEmpty() || clean.any { ALPHABET.indexOf(it) < 0 }) return null

        var latVal = -90L * LAT_INTEGER_MULTIPLIER
        var lngVal = -180L * LNG_INTEGER_MULTIPLIER
        var latPlaceVal = LAT_MSP_VALUE
        var lngPlaceVal = LNG_MSP_VALUE

        var i = 0
        while (i < minOf(clean.length, PAIR_CODE_LENGTH)) {
            latPlaceVal /= ENCODING_BASE
            lngPlaceVal /= ENCODING_BASE
            val latDigit = ALPHABET.indexOf(clean[i])
            val lngDigit = ALPHABET.indexOf(clean[i + 1])
            if (latDigit < 0 || lngDigit < 0) return null
            latVal += latDigit * latPlaceVal
            lngVal += lngDigit * lngPlaceVal
            i += 2
        }
        while (i < minOf(clean.length, MAX_DIGIT_COUNT)) {
            latPlaceVal /= GRID_ROWS
            lngPlaceVal /= GRID_COLUMNS
            val digit = ALPHABET.indexOf(clean[i])
            if (digit < 0) return null
            val row = digit / GRID_COLUMNS
            val col = digit % GRID_COLUMNS
            latVal += row * latPlaceVal
            lngVal += col * lngPlaceVal
            i++
        }

        val south = latVal.toDouble() / LAT_INTEGER_MULTIPLIER
        val west = lngVal.toDouble() / LNG_INTEGER_MULTIPLIER
        val north = (latVal + latPlaceVal).toDouble() / LAT_INTEGER_MULTIPLIER
        val east = (lngVal + lngPlaceVal).toDouble() / LNG_INTEGER_MULTIPLIER
        return ((south + north) / 2.0) to ((west + east) / 2.0)
    }
}
