package com.cybertkr.suboverlay.core.player

/**
 * Parses the spoken (TalkBack) time phrases Netflix exposes, for example
 * "16 minutes 8 seconds of 24 minutes 36 seconds" or
 * "Time remaining 8 minutes 27 seconds". Also accepts clock notation
 * ("16:08 of 24:36", "08:27"). English phrases only; other locales fall back
 * to clock notation or return null.
 */
object SpokenTime {
    private val UNIT = Regex("""(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\b""", RegexOption.IGNORE_CASE)
    private val CLOCK = Regex("""\b(\d{1,2}):(\d{2})(?::(\d{2}))?\b""")

    /** Duration in ms of one phrase such as "8 minutes 27 seconds" or "1:02:03". */
    fun durationMs(phrase: String): Long? {
        CLOCK.find(phrase)?.let { m ->
            val a = m.groupValues[1].toLong(); val b = m.groupValues[2].toLong()
            val c = m.groupValues[3].takeIf { it.isNotEmpty() }?.toLong()
            return if (c == null) (a * 60 + b) * 1000 else ((a * 60 + b) * 60 + c) * 1000
        }
        var total = 0L; var found = false
        for (m in UNIT.findAll(phrase)) {
            val n = m.groupValues[1].toLong()
            val u = m.groupValues[2].lowercase()
            total += n * when {
                u.startsWith("h") -> 3_600_000L
                u.startsWith("m") -> 60_000L
                else -> 1_000L
            }
            found = true
        }
        return if (found) total else null
    }

    /** Splits "X of Y" into (positionMs, durationMs). */
    fun positionOf(phrase: String): Pair<Long, Long>? {
        val parts = phrase.split(Regex("""\s+of\s+""", RegexOption.IGNORE_CASE))
        if (parts.size != 2) return null
        val pos = durationMs(parts[0]) ?: return null
        val total = durationMs(parts[1]) ?: return null
        if (total <= 0 || pos < 0 || pos > total) return null
        return pos to total
    }
}
