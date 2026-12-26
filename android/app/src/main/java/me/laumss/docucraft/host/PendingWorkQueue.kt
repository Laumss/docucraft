package me.laumss.docucraft.host

import java.util.ArrayDeque

/** Callers serialize access; validity is evaluated when work is dispatched. */
internal class PendingWorkQueue<T> {
    private data class Entry<T>(val value: T, val isCurrent: () -> Boolean)
    private val entries = ArrayDeque<Entry<T>>()

    fun add(value: T, highPriority: Boolean, isCurrent: () -> Boolean = { true }) {
        val entry = Entry(value, isCurrent)
        if (highPriority) entries.addFirst(entry) else entries.addLast(entry)
    }

    fun poll(): T? {
        while (true) {
            val entry = entries.pollFirst() ?: return null
            if (entry.isCurrent()) return entry.value
        }
    }

    fun clear() = entries.clear()
}
