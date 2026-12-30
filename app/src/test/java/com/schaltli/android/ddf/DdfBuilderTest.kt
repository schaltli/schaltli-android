package com.schaltli.android.ddf

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * What this phone tells the designer about itself.
 *
 * These assertions used to live in the designer, against the checked-in
 * `public/ddf/android-phone.ddf.zip` (`e2e/android-export.spec.ts`'s "Android
 * DDF" block). Since 2026-09-21 there is no such file: the app builds its own
 * from the screen it actually has and announces it, so the claims belong
 * where the claims are made.
 */
class DdfBuilderTest {

    private fun entries(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                out[entry.name] = zis.readBytes()
            }
        }
        return out
    }

    private fun build(width: Int = 412, height: Int = 915, hasBattery: Boolean = true) =
        DdfBuilder.build("android-a1b2c3d4", "Pixel 7", width, height, ByteArray(64) { it.toByte() }, hasBattery)

    @Test
    fun `lists its battery's topics, and none where the system reports no battery`() {
        val topics = JSONObject(String(entries(build().bytes)["device.json"]!!)).getJSONArray("deviceTopics")
        assertEquals(
            listOf("device/battery numeric", "device/charging boolean"),
            (0 until topics.length()).map { topics.getJSONObject(it).run { "${getString("topic")} ${getString("type")}" } },
        )
        assertFalse(JSONObject(String(entries(build(hasBattery = false).bytes)["device.json"]!!)).has("deviceTopics"))
    }

    @Test
    fun `declares the screen this phone actually has`() {
        val manifest = JSONObject(String(entries(build().bytes)["device.json"]!!))
        val screen = manifest.getJSONObject("screen")
        assertEquals(412, screen.getInt("width"))
        assertEquals(915, screen.getInt("height"))
        assertEquals("24bit", screen.getString("colorDepth"))

        // A phone can be mounted any way up, so a project may be drawn for
        // any of the four - the same mechanism every device uses
        // (ProjectSettings.rotation in the designer, gated on this list).
        // The designer swaps width and height for a quarter turn, and the
        // app puts the activity the way the project it holds was drawn.
        // Without this the designer offers no rotation at all, which is how
        // a phone came to have no landscape at the same time as turning
        // itself sideways whenever it was tipped over.
        val rotations = screen.getJSONArray("allowedRotations")
        assertEquals(
            listOf(90, 180, 270),
            (0 until rotations.length()).map { rotations.getInt(it) },
        )

        // The whole point of building this at runtime: a different phone says
        // something different. A checked-in file could only ever say one.
        val other = JSONObject(String(entries(build(360, 800).bytes)["device.json"]!!))
        assertEquals(360, other.getJSONObject("screen").getInt("width"))
    }

    @Test
    fun `says its screen in millimetres from its dp`() {
        // 160 dp to the inch: 412 dp is 65.41 mm, 915 dp is 145.26 mm. The
        // designer turns its text styles' and size steps' millimetres into
        // this phone's units with them (docs/2026-09-30-size-scale.md there).
        val screen = JSONObject(String(entries(build().bytes)["device.json"]!!)).getJSONObject("screen")
        assertEquals(65.41, screen.getDouble("widthMm"), 0.005)
        assertEquals(145.26, screen.getDouble("heightMm"), 0.005)
    }

    @Test
    fun `says it draws a close button on an open popup, and how big`() {
        val screen = JSONObject(String(entries(build().bytes)["device.json"]!!)).getJSONObject("screen")
        assertEquals(18, screen.getInt("popupCloseRadius"))
    }

    @Test
    fun `offers Roboto as the Standard typography, in sizes up to Display`() {
        val manifest = JSONObject(String(entries(build().bytes)["device.json"]!!))
        val fonts = manifest.getJSONArray("fonts")
        val list = (0 until fonts.length()).map { fonts.getJSONObject(it) }
        assertTrue(list.all { it.getString("family") == "Roboto" && it.getString("weight") == "regular" })
        // The ids the designer already knows stay: projects bind to them.
        assertTrue(list.any { it.getString("id") == "font-roboto-16" })
        // Display is about 44 dp of line height; the largest face reaches it.
        val largest = list.maxOf { it.getInt("ascent") + it.getInt("descent") }
        assertTrue("largest line height $largest", largest >= 44)

        val typography = manifest.getJSONArray("typography")
        assertEquals(1, typography.length())
        val standard = typography.getJSONObject(0)
        assertEquals("Standard", standard.getString("name"))
        val styles = standard.getJSONObject("styles")
        for (style in listOf("caption", "label", "title", "display")) {
            assertEquals("Roboto", styles.getString(style))
        }
    }

    @Test
    fun `carries whatever name the phone is known by`() {
        // DeviceIdentity picks that name - the vendor's marketing string
        // where there is one, the owner's own name for the device, or maker
        // and model - and the builder simply carries it. What matters here
        // is that it survives into the manifest intact, spaces and all: it
        // is what the designer's device picker shows.
        val manifest = JSONObject(
            String(
                entries(
                    DdfBuilder.build("android-a1b2c3d4", "HUAWEI P20 Pro", 360, 679, ByteArray(4), hasBattery = true).bytes,
                )["device.json"]!!,
            ),
        )
        assertEquals("HUAWEI P20 Pro", manifest.getJSONObject("device").getString("name"))
    }

    @Test
    fun `is identified by this phone and named after it`() {
        val device = JSONObject(String(entries(build().bytes)["device.json"]!!)).getJSONObject("device")
        assertEquals("android-a1b2c3d4", device.getString("id"))
        assertEquals("Pixel 7", device.getString("name"))
        // The designer reads this to know a phone from a board - a deploy
        // dialog offers a project to boards only.
        assertEquals("android", device.getString("platform"))
    }

    @Test
    fun `declares the same controls and the screen menu the Waveshare does`() {
        val manifest = JSONObject(String(entries(build().bytes)["device.json"]!!))
        val types = manifest.getJSONArray("supportedObjectTypes")
        val list = (0 until types.length()).map { types.getString(it) }

        // Both are gated on this list alone: the toolbar disables a tool the
        // device does not list, and the deploy dialog refuses a project
        // placing one.
        assertTrue("gauge missing", list.contains("gauge"))
        assertTrue("button-group missing", list.contains("button-group"))
        assertTrue("toggle-button missing", list.contains("toggle-button"))
        assertTrue("camera missing", list.contains("camera"))
        assertTrue("clock missing", list.contains("clock"))
        assertTrue("slider missing", list.contains("slider"))
        assertTrue("dial missing", list.contains("dial"))
        // The energy diagram since 1.7 (the designer's device contract §2.8).
        assertTrue("energy-diagram missing", list.contains("energy-diagram"))
        assertTrue("text-field missing", list.contains("text-field"))
        assertTrue("time-field missing", list.contains("time-field"))

        // No device action: the screen menu (showScreenMenu) went with the
        // screen graph (§2.10), and the designer offers none for the phone.
        assertFalse(manifest.has("deviceActions"))

        // Every target declares which system generation it speaks, and the
        // deploy dialog compares majors before uploading anything.
        assertEquals("1.9", manifest.getString("systemGeneration"))

        // Local topics (§2.9) are a feature, not a generation: the designer
        // sends a project with them only to a device that lists it.
        val features = manifest.getJSONArray("supportedFeatures")
        assertEquals(13, features.length())
        assertEquals("local-topics", features.getString(0))
        // And it draws box, line and fixed icon itself (2026-10-13): the
        // Android bundle carries no baked background since.
        assertEquals("static-objects", features.getString(1))
        // And the screen graph (§2.10): the designer sends a project with a
        // screen off the main row only to an app that lists it.
        assertEquals("screen-graph", features.getString(2))
        // And scaled values (§2.11): scaled topics and write formats.
        assertEquals("scaled-values", features.getString(3))
        // And values in button messages (the designer's ha-alarm): {topic:…},
        // Only when, Then clear, and a text field for digits.
        assertEquals("button-values", features.getString(4))
        // And a dial's or gauge's seconds as h:mm:ss (§2.12).
        assertEquals("duration-display", features.getString(5))
        // And a card's clip (§2.1 `clip`): what a free area holds cut to its
        // round corners (the designer's docs/2026-11-03-card-clip.md).
        assertEquals("clip", features.getString(6))
        // And a guarded control (§2.14): a cover pushed up before it changes
        // (the designer's docs/2026-11-15-guard.md).
        assertEquals("guard", features.getString(7))
        // And styled gauges and bars (§2.15): a baked face, the needle drawn
        // and swung here (the designer's docs/2026-11-23-instrument-styles.md).
        assertEquals("instrument-styles", features.getString(8))
        // And the Clock (§2.17): the time from schaltli/clock (the designer's
        // docs/2026-12-06-clock.md).
        assertEquals("clock", features.getString(9))
        // And its own name, the commands to it, and dimming (the designer's
        // docs/2026-12-02-device-name-and-commands.md).
        assertEquals("device-name", features.getString(10))
        assertEquals("device-commands", features.getString(11))
        assertEquals("dimming", features.getString(12))
    }

    @Test
    fun `draws a phone around the screen it declares`() {
        val svg = String(entries(build().bytes)["adornment.svg"]!!)
        // The designer finds the canvas by this rect, so its numbers have to
        // be the screen's own.
        assertTrue(svg.contains("""id="screen" x="16" y="60" width="412" height="915""""))
        // Body = screen plus the margins, or the screen hangs out of the phone.
        assertTrue(svg.contains("""width="444" height="1035""""))
    }

    @Test
    fun `hashes what it serves, and the same phone twice gives the same bytes`() {
        val first = build()
        val second = build()
        // Deterministic: fixed entry order and fixed timestamps, so the
        // designer's cached copy is not invalidated by the clock.
        assertEquals(first.hash, second.hash)
        assertTrue(first.bytes.contentEquals(second.bytes))

        // sha256, first 16 hex characters, lowercase - what the device
        // contract's ddfHash is, and what the designer checks the download
        // against.
        assertEquals(16, first.hash.length)
        assertTrue(first.hash.all { it.isDigit() || it in 'a'..'f' })

        // A different screen is a different device description.
        assertNotEquals(first.hash, build(360, 800).hash)
    }

    @Test
    fun `carries the font the designer will offer`() {
        val names = entries(build().bytes).keys
        assertTrue(names.contains("fonts/Roboto.ttf"))
        assertTrue(names.contains("device.json"))
        assertTrue(names.contains("adornment.svg"))
    }
}
