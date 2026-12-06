package com.schaltli.android.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The shared clock vectors against this app's [ClockTime]
 * (schaltli-designer docs/2026-12-06-clock.md).
 *
 * `clock-time-vectors.json` in the test resources is a byte-for-byte copy of
 * schaltli-designer's `lib/clock-time/vectors.json`. With the designer
 * checked out beside this repo, a copy that differs fails here - copy it
 * again, never edit it.
 */
class ClockTimeTest {

    private fun copyBytes(): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("clock-time-vectors.json")?.use { it.readBytes() }
            ?: error("clock-time-vectors.json is missing from the test resources")

    private val doc: JsonObject by lazy { Json.parseToJsonElement(String(copyBytes(), Charsets.UTF_8)).jsonObject }

    private fun designerVectors(): File? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir.parentFile ?: return null, "schaltli-designer/lib/clock-time/vectors.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        return null
    }

    private fun names(lang: String): ClockTime.Names {
        val n = doc["names"]!!.jsonObject[lang]!!.jsonObject
        fun list(k: String) = n[k]!!.jsonArray.map { it.jsonPrimitive.content }
        return ClockTime.Names(
            list("dayShort"), list("dayShortUpper"), list("dayLong"),
            list("monthShort"), list("monthShortUpper"), list("monthLong"),
            n["short"]!!.jsonPrimitive.content, n["medium"]!!.jsonPrimitive.content, n["long"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun theCopyIsTheDesigners() {
        val designer = designerVectors()
        assumeTrue("schaltli-designer not checked out beside this repo: the copy is not compared", designer != null)
        val strip = { b: ByteArray -> String(b, Charsets.UTF_8).replace("\r", "") }
        assertEquals("clock-time-vectors.json differs from the designer's - copy it again", strip(designer!!.readBytes()), strip(copyBytes()))
    }

    @Test
    fun everyPayloadParsesAsTheDesignerReadsIt() {
        val cases = doc["parse"]!!.jsonArray
        assertTrue(cases.size >= 20)
        for (c in cases.map { it.jsonObject }) {
            val p = ClockTime.parse(c["payload"]!!.jsonPrimitive.content)
            val name = c["name"]!!.jsonPrimitive.content
            if (c["utc"] is JsonNull) assertNull(name, p)
            else assertEquals(name, ClockTime.Parsed(c["utc"]!!.jsonPrimitive.long, c["offset"]!!.jsonPrimitive.int), p)
        }
    }

    @Test
    fun everyMomentHasTheDesignersFields() {
        for (c in doc["civil"]!!.jsonArray.map { it.jsonObject }) {
            val e = c["fields"]!!.jsonObject
            val want = ClockTime.Fields(
                e["year"]!!.jsonPrimitive.int, e["month"]!!.jsonPrimitive.int, e["day"]!!.jsonPrimitive.int,
                e["weekday"]!!.jsonPrimitive.int, e["hour"]!!.jsonPrimitive.int, e["minute"]!!.jsonPrimitive.int, e["second"]!!.jsonPrimitive.int,
            )
            assertEquals(c["name"]!!.jsonPrimitive.content, want, ClockTime.fields(c["local"]!!.jsonPrimitive.long))
        }
    }

    @Test
    fun everyPatternFormatsAsTheDesignerWritesIt() {
        for (c in doc["format"]!!.jsonArray.map { it.jsonObject }) {
            val text = ClockTime.format(
                c["pattern"]!!.jsonPrimitive.content,
                ClockTime.fields(c["local"]!!.jsonPrimitive.long),
                names(c["lang"]!!.jsonPrimitive.content),
            )
            assertEquals(c["name"]!!.jsonPrimitive.content, c["text"]!!.jsonPrimitive.content, text)
        }
    }

    @Test
    fun theClockRunsOnAsTheDesigners() {
        for (c in doc["runOn"]!!.jsonArray.map { it.jsonObject }) {
            val clock = ClockTime.Clock()
            clock.set(ClockTime.parse(c["payload"]!!.jsonPrimitive.content)!!, c["setAt"]!!.jsonPrimitive.long)
            assertEquals(c["name"]!!.jsonPrimitive.content, c["local"]!!.jsonPrimitive.long, clock.now(c["readAt"]!!.jsonPrimitive.long))
        }
        assertNull("a clock never set has no time", ClockTime.Clock().now(1234))
    }

    @Test
    fun theHandsStandWhereTheDesignerDrawsThem() {
        for (c in doc["angles"]!!.jsonArray.map { it.jsonObject }) {
            val a = ClockTime.angles(ClockTime.fields(c["local"]!!.jsonPrimitive.long), c["seconds"]!!.jsonPrimitive.boolean)
            val name = c["name"]!!.jsonPrimitive.content
            assertEquals(name, c["hour"]!!.jsonPrimitive.double, a.hour, 1e-9)
            assertEquals(name, c["minute"]!!.jsonPrimitive.double, a.minute, 1e-9)
            assertEquals(name, c["second"]!!.jsonPrimitive.double, a.second, 1e-9)
        }
    }
}
