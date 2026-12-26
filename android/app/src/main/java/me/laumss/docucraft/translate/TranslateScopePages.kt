package me.laumss.docucraft.translate

import org.json.JSONArray
import java.util.BitSet

data class Chapter(val title: String, val level: Int, val firstBlock: Int, val lastBlock: Int, val target: String = "")

class TranslateScopePages(val chapters: List<Chapter>) {
    constructor(data: JSONArray) : this(List(data.length()) { index ->
        val o = data.getJSONObject(index)
        Chapter(o.optString("title"), o.optInt("level",1), o.optInt("firstBlock",-1), o.optInt("lastBlock",-1), o.optString("target"))
    })
    private val expanded = chapters.indices.filterTo(mutableSetOf()) { chapters[it].level < 2 }
    fun expanded(index: Int) = index in expanded
    fun parent(index: Int) = index + 1 < chapters.size && chapters[index+1].level > chapters[index].level
    fun toggle(index: Int) {
        if (!expanded.add(index)) expanded.remove(index)
    }
    fun visible(): List<Int> {
        var hiddenBelow = Int.MAX_VALUE
        return chapters.indices.filter { i ->
            if (chapters[i].level > hiddenBelow) false else {
                hiddenBelow = if (expanded(i)) Int.MAX_VALUE else chapters[i].level
                true
            }
        }
    }
    fun page(index: Int, size: Int) = visible().drop(index * size).take(size)

    // Index and full-export positions may differ (preface, missing anchors, reading order).
    internal fun selection(indices: Set<Int>): Scope.Sections {
        val targets = indices.map { chapters[it].target }.toSet()
        return Scope.Sections(indices, if ("" in targets) emptySet() else targets)
    }

    internal fun resolve(scope: Scope.Sections): Set<Int> =
        if (scope.targets.isEmpty()) scope.indices.filterTo(linkedSetOf()) { it in chapters.indices }
        else chapters.indices.filterTo(linkedSetOf()) { chapters[it].target in scope.targets }

    // The core includes descendants in firstBlock..lastBlock. Never rely on a single section id.
    fun blocks(selected: Set<Int>, count: Int): List<Int> {
        val bits = BitSet(count)
        for (index in selected) {
            val chapter = chapters[index]
            val first = chapter.firstBlock.coerceAtLeast(0)
            val last = chapter.lastBlock.coerceAtMost(count-1)
            if (first <= last) bits.set(first,last+1)
        }
        return (0 until count).filter { bits[it] }
    }
}
