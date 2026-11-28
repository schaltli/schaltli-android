package com.schaltli.android.settings

import java.util.concurrent.ConcurrentHashMap

/**
 * Where the device settings are and what they show, for the test interface
 * (test/AppTestInterface.kt, /api/debug): the page open, and every tappable
 * or telling item on it with its place in window pixels - what a board's
 * `hil-ui` describes (designer hil/device-settings-ui.js). HIL taps by name
 * then, never by a coordinate worked out for one phone.
 */
object SettingsUi {
    data class Item(val label: String, val detail: String, val tone: String, val x: Int, val y: Int, val w: Int, val h: Int)

    @Volatile
    var page: String? = null
        private set

    private val items = ConcurrentHashMap<String, ConcurrentHashMap<String, Item>>()

    /** The fingers on the test pattern, as it draws them. */
    @Volatile
    var fingers: List<Pair<Int, Int>> = emptyList()

    fun enter(name: String) {
        page = name
    }

    fun leave(name: String) {
        items.remove(name)
        if (page == name) page = null
        if (name == "test-pattern") fingers = emptyList()
    }

    fun place(onPage: String, item: Item) {
        items.getOrPut(onPage) { ConcurrentHashMap() }[item.label] = item
    }

    /** An item gone from its page (a message cleared, a button relabelled). */
    fun remove(onPage: String, label: String) {
        items[onPage]?.remove(label)
    }

    fun report(): Map<String, Any?> {
        val open = page
        return mapOf(
            "page" to open,
            "items" to (open?.let { items[it]?.values?.sortedBy { i -> i.y } } ?: emptyList()).map {
                mapOf("label" to it.label, "detail" to it.detail, "tone" to it.tone, "x" to it.x, "y" to it.y, "w" to it.w, "h" to it.h)
            },
            "fingers" to fingers.map { listOf(it.first, it.second) },
        )
    }
}
