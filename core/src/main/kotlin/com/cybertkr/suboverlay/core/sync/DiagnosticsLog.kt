package com.cybertkr.suboverlay.core.sync

/**
 * Bounded in-memory log of synchronization events. Holds positions, states and
 * detection sources only, never titles or subtitle text. Nothing is written to
 * disk or sent anywhere; the user can copy it from the app on request.
 */
class DiagnosticsLog(private val capacity: Int = 300, private val sink: ((String) -> Unit)? = null) {
    data class Entry(val timeMs: Long, val event: String, val detail: String)

    private val entries = ArrayDeque<Entry>()

    @Synchronized
    fun add(timeMs: Long, event: String, detail: String = "") {
        if (entries.size >= capacity) entries.removeFirst()
        val e = Entry(timeMs, event, detail)
        entries.addLast(e)
        sink?.invoke(format(e))
    }

    @Synchronized
    fun entries(): List<Entry> = entries.toList()

    @Synchronized
    fun clear() = entries.clear()

    fun dump(): String = entries().joinToString("\n") { format(it) }

    private fun format(e: Entry): String =
        "${e.timeMs} ${e.event}" + if (e.detail.isEmpty()) "" else " ${e.detail}"
}
