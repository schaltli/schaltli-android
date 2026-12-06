package com.schaltli.android.data

/**
 * The time a Clock shows - the designer's lib/clock-time.ts, case for case
 * (schaltli-designer docs/2026-12-06-clock.md, device contract «The
 * clock»): the `schaltli/clock` payload parsed (RFC 3339 with offset), a
 * clock set from it and run on from a monotonic moment, the fields and texts
 * a clock's primitives read, the hands' angles. Tested over the designer's
 * vectors (ClockTimeTest). The app never takes the phone's own clock: a car
 * radio's is often wrong after power-up (decision 8).
 */
object ClockTime {

    data class Parsed(val utc: Long, val offset: Int)

    data class Fields(val year: Int, val month: Int, val day: Int, val weekday: Int, val hour: Int, val minute: Int, val second: Int)

    /** A language's names and date patterns, as the device project carries them (`dateNames`). Days Sunday first. */
    data class Names(
        val dayShort: List<String>,
        val dayShortUpper: List<String>,
        val dayLong: List<String>,
        val monthShort: List<String>,
        val monthShortUpper: List<String>,
        val monthLong: List<String>,
        val shortPattern: String,
        val mediumPattern: String,
        val longPattern: String,
    )

    data class Angles(val hour: Double, val minute: Double, val second: Double)

    private val RFC3339 = Regex("""^(\d{4})-(\d{2})-(\d{2})[Tt ](\d{2}):(\d{2}):(\d{2})(?:\.\d+)?(?:([Zz])|([+-])(\d{2}):(\d{2}))$""")
    private val DAYS = intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)

    private fun isLeap(y: Long) = (y % 4 == 0L && y % 100 != 0L) || y % 400 == 0L

    private fun daysFromCivil(year: Long, m: Long, d: Long): Long {
        val y = year - if (m <= 2) 1 else 0
        val era = Math.floorDiv(y, 400L)
        val yoe = y - era * 400
        val doy = Math.floorDiv(153 * (m + if (m > 2) -3 else 9) + 2, 5L) + d - 1
        val doe = yoe * 365 + Math.floorDiv(yoe, 4L) - Math.floorDiv(yoe, 100L) + doy
        return era * 146097 + doe - 719468
    }

    /** A `schaltli/clock` payload, or null when it is not one. Fractions dropped, a leap second reads as :59. */
    fun parse(payload: String): Parsed? {
        val m = RFC3339.matchEntire(payload.trim { it == ' ' || it == '\t' || it == '\r' || it == '\n' }) ?: return null
        val g = m.groupValues
        val y = g[1].toLong()
        val mo = g[2].toInt()
        val d = g[3].toInt()
        val h = g[4].toInt()
        val mi = g[5].toInt()
        val s = g[6].toInt()
        if (mo < 1 || mo > 12 || h > 23 || mi > 59 || s > 60) return null
        val dim = if (mo == 2 && isLeap(y)) 29 else DAYS[mo - 1]
        if (d < 1 || d > dim) return null
        var offset = 0
        if (g[7].isEmpty()) {
            val oh = g[9].toInt()
            val om = g[10].toInt()
            if (oh > 23 || om > 59) return null
            offset = (if (g[8] == "-") -1 else 1) * (oh * 3600 + om * 60)
        }
        val local = daysFromCivil(y, mo.toLong(), d.toLong()) * 86400 + h * 3600 + mi * 60 + minOf(s, 59)
        return Parsed(local - offset, offset)
    }

    /** The fields of local seconds since 1970. */
    fun fields(local: Long): Fields {
        val days = Math.floorDiv(local, 86400L)
        val secs = local - days * 86400
        val z = days + 719468
        val era = Math.floorDiv(z, 146097L)
        val doe = z - era * 146097
        val yoe = Math.floorDiv(doe - Math.floorDiv(doe, 1460L) + Math.floorDiv(doe, 36524L) - Math.floorDiv(doe, 146096L), 365L)
        val doy = doe - (365 * yoe + Math.floorDiv(yoe, 4L) - Math.floorDiv(yoe, 100L))
        val mp = Math.floorDiv(5 * doy + 2, 153L)
        val day = (doy - Math.floorDiv(153 * mp + 2, 5L) + 1).toInt()
        val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val year = (yoe + era * 400 + if (month <= 2) 1 else 0).toInt()
        return Fields(
            year, month, day,
            weekday = (((days % 7) + 11) % 7).toInt(),
            hour = (secs / 3600).toInt(),
            minute = ((secs % 3600) / 60).toInt(),
            second = (secs % 60).toInt(),
        )
    }

    private fun two(n: Int) = if (n < 10) "0$n" else n.toString()
    private val TOKEN = Regex("""\{([A-Za-z]+)\}""")

    /**
     * `pattern` with its tokens replaced: {HH} {mm} {ss} {d} {dd} {MM} {yyyy}
     * {wd} {WD} {wdU} {mon} {MON} {monU} {short} {medium} {long}; anything
     * else stays as written.
     */
    fun format(pattern: String, f: Fields, n: Names): String =
        TOKEN.replace(pattern) { m ->
            when (m.groupValues[1]) {
                "HH" -> two(f.hour)
                "mm" -> two(f.minute)
                "ss" -> two(f.second)
                "d" -> f.day.toString()
                "dd" -> two(f.day)
                "MM" -> two(f.month)
                "yyyy" -> f.year.toString()
                "wd" -> n.dayShort.getOrElse(f.weekday) { "" }
                "WD" -> n.dayLong.getOrElse(f.weekday) { "" }
                "wdU" -> n.dayShortUpper.getOrElse(f.weekday) { "" }
                "mon" -> n.monthShort.getOrElse(f.month - 1) { "" }
                "MON" -> n.monthLong.getOrElse(f.month - 1) { "" }
                "monU" -> n.monthShortUpper.getOrElse(f.month - 1) { "" }
                "short" -> format(n.shortPattern, f, n)
                "medium" -> format(n.mediumPattern, f, n)
                "long" -> format(n.longPattern, f, n)
                else -> m.value
            }
        }

    /** With seconds the hour and minute hands move every second; without, the minute hand once a minute, the seconds hand at 0. */
    fun angles(f: Fields, withSeconds: Boolean): Angles {
        val s = if (withSeconds) f.second else 0
        return Angles(
            hour = (((f.hour % 12) * 3600 + f.minute * 60 + s) * 360).toDouble() / 43200.0,
            minute = ((f.minute * 60 + s) * 360).toDouble() / 3600.0,
            second = s * 6.0,
        )
    }

    /** A clock set from a message at a monotonic moment (ms) and run on from it. Never set = no time. */
    class Clock {
        @Volatile private var localMs = 0L
        @Volatile private var atMs = 0L
        @Volatile var has = false
            private set

        fun set(p: Parsed, monoMs: Long) {
            localMs = (p.utc + p.offset) * 1000
            atMs = monoMs
            has = true
        }

        fun clear() {
            has = false
        }

        /** Local seconds now; null without a time. */
        fun now(monoMs: Long): Long? = if (!has) null else Math.floorDiv(localMs + (monoMs - atMs), 1000L)
    }
}
