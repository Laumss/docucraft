package me.laumss.docucraft.translate

import org.json.JSONArray
import java.util.BitSet

data class Chapter(val title: String, val level: Int, val firstBlock: Int, val lastBlock: Int)

class TranslateScopePages(val chapters: List<Chapter>) {
    constructor(data: JSONArray) : this(List(data.length()) { index ->
        val o = data.getJSONObject(index)
        Chapter(o.optString("title"), o.optInt("level",1), o.getInt("firstBlock"), o.getInt("lastBlock"))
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
