package com.pinnacar.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ParserTest {

    @Test
    fun normalizeArabicDigits() {
        val raw = "٢٥٫٤١٢٣، ٥١٫١٩٨٧"
        val pin = Parser.parse(raw)
        assertTrue(pin.hasCoordinates)
        assertEquals(25.412300, pin.lat, 0.0001)
        assertEquals(51.198700, pin.lon, 0.0001)
    }

    @Test
    fun geoUri() {
        val pin = Parser.parse("geo:25.285400,51.531000?q=Mall")
        assertTrue(pin.hasCoordinates)
        assertEquals("Mall", pin.label)
    }

    @Test
    fun google3d4d() {
        val pin = Parser.parse("https://www.google.com/maps/place/x/@21,57!3d25.285400!4d51.531000")
        assertTrue(pin.hasCoordinates)
        assertEquals(25.285400, pin.lat, 0.0001)
    }

    @Test
    fun googleAtLatLon() {
        val pin = Parser.parse("https://google.com/maps/@25.285400,51.531000,17z")
        assertTrue(pin.hasCoordinates)
    }

    @Test
    fun googleQueryQ() {
        val pin = Parser.parse("https://maps.google.com/?q=25.285400,51.531000")
        assertTrue(pin.hasCoordinates)
    }

    @Test
    fun appleLl() {
        val pin = Parser.parse("https://maps.apple.com/?ll=25.285400,51.531000")
        assertTrue(pin.hasCoordinates)
    }

    @Test
    fun yandexLlIsLonLat() {
        val pin = Parser.parse("https://yandex.com/maps/?ll=51.531000%2C25.285400&z=17")
        assertTrue(pin.hasCoordinates)
        assertEquals(25.285400, pin.lat, 0.0001)
        assertEquals(51.531000, pin.lon, 0.0001)
    }

    @Test
    fun yandexWhatsHerePoint() {
        val pin = Parser.parse(
            "https://yandex.com/maps?whatshere%5Bpoint%5D=144.963157%2C-37.813845&whatshere%5Bzoom%5D=17"
        )
        assertTrue(pin.hasCoordinates)
        assertEquals(-37.813845, pin.lat, 0.0001)
        assertEquals(144.963157, pin.lon, 0.0001)
    }

    @Test
    fun yandexRtextLatLon() {
        val pin = Parser.parse(
            "https://yandex.com/maps?rtext=51.106893%2C6.569370~51.228358%2C6.502698&rtt=auto"
        )
        assertTrue(pin.hasCoordinates)
        assertEquals(51.228358, pin.lat, 0.0001)
        assertEquals(6.502698, pin.lon, 0.0001)
    }

    @Test
    fun wazeLl() {
        val pin = Parser.parse("https://waze.com/ul?ll=45.6906304,-120.810983&z=10")
        assertTrue(pin.hasCoordinates)
        assertEquals(45.690630, pin.lat, 0.0001)
    }

    @Test
    fun wazeToLl() {
        val pin = Parser.parse("https://www.waze.com/live-map/directions?to=ll.45.6906304,-120.810983")
        assertTrue(pin.hasCoordinates)
        assertEquals(-120.810983, pin.lon, 0.0001)
    }

    @Test
    fun osmLatLon() {
        val pin = Parser.parse("https://www.openstreetmap.org/?lat=51.49&lon=-0.13&zoom=16")
        assertTrue(pin.hasCoordinates)
        assertEquals(51.49, pin.lat, 0.001)
        assertEquals(-0.13, pin.lon, 0.001)
    }

    @Test
    fun osmHashMap() {
        val pin = Parser.parse("https://www.openstreetmap.org/#map=17/25.2854/51.5310")
        assertTrue(pin.hasCoordinates)
        assertEquals(25.2854, pin.lat, 0.0001)
        assertEquals(51.5310, pin.lon, 0.0001)
    }

    @Test
    fun osmAndPin() {
        val pin = Parser.parse("https://osmand.net/map?pin=52.51628,13.37771")
        assertTrue(pin.hasCoordinates)
        assertEquals(52.51628, pin.lat, 0.0001)
        assertEquals(13.37771, pin.lon, 0.0001)
    }

    @Test
    fun hereMapParam() {
        val pin = Parser.parse("https://share.here.com/l/xxx?map=52.5,13.4,16")
        assertTrue(pin.hasCoordinates)
        assertEquals(52.5, pin.lat, 0.01)
        assertEquals(13.4, pin.lon, 0.01)
    }

    @Test
    fun magicEarth() {
        val pin = Parser.parse(
            "https://magicearth.com/?show_on_map&lat=48.85649&lon=2.35216&name=Paris"
        )
        assertTrue(pin.hasCoordinates)
        assertEquals(48.85649, pin.lat, 0.0001)
        assertEquals("Paris", pin.label)
    }

    @Test
    fun mapyXy() {
        val pin = Parser.parse("https://en.mapy.cz/zakladni?x=14.42076&y=50.08788&z=16")
        assertTrue(pin.hasCoordinates)
        assertEquals(50.08788, pin.lat, 0.0001)
        assertEquals(14.42076, pin.lon, 0.0001)
    }

    @Test
    fun twoGisGeo() {
        val pin = Parser.parse("https://2gis.ru/geo/37.620393,55.753960")
        assertTrue(pin.hasCoordinates)
        assertEquals(55.753960, pin.lat, 0.0001)
        assertEquals(37.620393, pin.lon, 0.0001)
    }

    @Test
    fun plusCodeGlobal() {
        val pin = Parser.parse("https://plus.codes/8FJ3HVHW+96")
        assertTrue(pin.hasCoordinates)
        assertEquals(42.5784, pin.lat, 0.001)
        assertEquals(1.8956, pin.lon, 0.001)
    }

    @Test
    fun plusCodeInText() {
        val pin = Parser.parse("Meet at 8FJ3HVHW+96")
        assertTrue(pin.hasCoordinates)
    }

    @Test
    fun dmsTypographic() {
        val pin = Parser.parse("""41°24'12.2"N 2°10'26.5"E""")
        assertTrue(pin.hasCoordinates)
        assertEquals(41.403389, pin.lat, 0.001)
        assertEquals(2.174028, pin.lon, 0.001)
    }

    @Test
    fun dmsCompact() {
        val pin = Parser.parse("31°57′N 35°56′E")
        assertTrue(pin.hasCoordinates)
        assertEquals(31.95, pin.lat, 0.01)
        assertEquals(35.933, pin.lon, 0.01)
    }

    @Test
    fun decimalDegreesWithHemisphere() {
        val pin = Parser.parse("50.21972° N, 0.68453° W")
        assertTrue(pin.hasCoordinates)
        assertEquals(50.21972, pin.lat, 0.0001)
        assertEquals(-0.68453, pin.lon, 0.0001)
    }

    @Test
    fun rawPairMinimumDecimals() {
        val pin = Parser.parse("Meet at 25.2854, 51.5310 please")
        assertTrue(pin.hasCoordinates)
    }

    @Test
    fun fallbackPlaceName() {
        val pin = Parser.parse("https://maps.google.com/?q=Villaggio+Mall")
        assertFalse(pin.hasCoordinates)
        assertEquals("Villaggio Mall", pin.label)
    }

    @Test
    fun preferredLabelWins() {
        val pin = Parser.parse("https://maps.google.com/?q=Villaggio+Mall", "Custom")
        assertEquals("Custom", pin.label)
    }

    @Test
    fun invalidLatRejected() {
        assertThrows<IllegalArgumentException> {
            Parser.requireValid(91.0, 0.0)
        }
    }

    /** Maps HTML often embeds out-of-range numbers; must not throw (HU crash). */
    @Test
    fun htmlOutOfRangeLatDoesNotCrash() {
        val html = """
            <html><body>
            <script>{"lat":100.123456,"lon":51.531000}</script>
            100.123456, 51.531000
            </body></html>
        """.trimIndent()
        val pin = Parser.parse(html)
        assertFalse(pin.hasCoordinates)
        val snippet = Parser.parseHtmlSnippet(html)
        assertTrue(snippet == null || !snippet.hasCoordinates)
    }

    @Test
    fun htmlValidJsonLatAccepted() {
        val html = """{"latitude":25.285400,"longitude":51.531000}"""
        val pin = Parser.parseHtmlSnippet(html)
        assertTrue(pin != null && pin.hasCoordinates)
        assertEquals(25.285400, pin!!.lat, 0.000001)
        assertEquals(51.531000, pin.lon, 0.000001)
    }

    @Test
    fun clipLabel60() {
        val long = "a".repeat(80)
        assertEquals(60, Parser.clipLabel(long).length)
    }

    @Test
    fun unwrapContinue() {
        val u = Parser.unwrapContinue("https://google.com?continue=https%3A%2F%2Fmaps.google.com%2F%3Fq%3D1%2C2")
        assertTrue(u.contains("maps.google.com"))
    }

    /** WhatsApp native Google Maps share: short Plus Code in q= + sll= viewport coords. */
    @Test
    fun whatsAppMapsShortPlusCodeWithSll() {
        val url =
            "https://maps.google.com/maps?q=FF2W%2B3H7%2C%2BLusail%2C%2BQatar&sll=25.449716828589928,51.49610336869955"
        val pin = Parser.parse(url)
        assertTrue(pin.hasCoordinates, "expected coords from sll= (short Plus Code is not offline-resolved)")
        assertEquals(25.449717, pin.lat, 0.000001)
        assertEquals(51.496103, pin.lon, 0.000001)
    }

    /** Plain WhatsApp-style short Plus Code + locality — no offline coords; label falls back. */
    @Test
    fun shortPlusCodeWithLocalityNoCoords() {
        val pin = Parser.parse("FF2W+3H7, Lusail, Qatar")
        assertFalse(pin.hasCoordinates)
        assertEquals("Shared pin", pin.label)
    }
}
