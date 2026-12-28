package me.laumss.docucraft.ui.convert

import android.content.Context
import android.widget.LinearLayout

internal abstract class ScopeGrid(ctx: Context) : LinearLayout(ctx) {
    abstract fun bind(pages: List<Int>, selection: Set<Int>, click: (Int) -> Unit)
}

internal fun parsePageRange(value: String, count: Int): Set<Int>? {
    if (value.isBlank()) return emptySet()
    val result = sortedSetOf<Int>()
    for (part in value.split(',', '，', '、')) {
        val ends = part.split('-', '–', '－')
        if (ends.size > 2) return null
        val start = ends.first().trim().toIntOrNull() ?: return null
        val end = ends.last().trim().toIntOrNull() ?: return null
        if (start !in 1..count || end !in start..count) return null
        result.addAll(start-1 until end)
    }
    return result
}
