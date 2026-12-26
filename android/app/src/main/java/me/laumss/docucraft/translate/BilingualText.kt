package me.laumss.docucraft.translate

import org.json.JSONArray
import org.json.JSONObject

/** Decodes the small inline language emitted by core/parser/bilingual_inline.cpp. */
object BilingualText {
    private const val syntax = "\\*`[]$"
    private fun unescape(s: String, allowed: String = syntax) = buildString {
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i+1 < s.length && s[i+1] in allowed) i++
            append(s[i++])
        }
    }
    private fun close(s: String, start: Int, token: String): Int {
        var i = start
        var depth = 0
        while (i < s.length) {
            if (s[i] == '\n') return -1
            if (s.startsWith(token,i)) {
                if (depth == 0) return i
                depth--
            } else if (token == ")" && s[i] == '(') depth++
            if (s[i] == '\\') i++
            i++
        }
        return -1
    }
    private fun mathEnd(s: String, i: Int): Int {
        val token = when {
            s.startsWith("\\(",i) -> "\\)"
            s.startsWith("$$",i) -> "$$"
            s[i] == '$' -> "$"
            else -> return -1
        }
        val end = close(s,i+token.length,token)
        return if (end > i+token.length) end+token.length else -1
    }
    private fun labelEnd(s: String, start: Int): Int {
        var i = start
        while (i < s.length) {
            if (s.startsWith("](",i)) return i
            val math = mathEnd(s,i)
            val code = if (s[i] == '`') close(s,i+1,"`") else -1
            i = when {
                math > i -> math
                code > i -> code+1
                s[i] == '\\' -> i+2
                s[i] == '\n' -> return -1
                else -> i+1
            }
        }
        return -1
    }

    fun plain(s: String, links: Boolean = true): String = buildString {
        var i = 0
        while (i < s.length) {
            val end = mathEnd(s,i)
            if (end > i) {
                append(s,i,end)
                i = end
                continue
            }
            if (s[i] == '\\' && i+1 < s.length && s[i+1] in syntax) {
                append(s[i+1])
                i += 2
                continue
            }
            if (links && s[i] == '[') {
                val mid = labelEnd(s,i+1)
                val target = if (mid > i+1) close(s,mid+2,")") else -1
                if (target > mid+2) {
                    append(plain(s.substring(i+1,mid),false))
                    append('（').append(unescape(s.substring(mid+2,target),"\\()")).append('）')
                    i = target + 1
                    continue
                }
            }
            if (s[i] == '*' || s[i] == '`') {
                val token = if (s.startsWith("**",i)) "**" else s[i].toString()
                val start = i + token.length
                val finish = close(s,start,token)
                if (finish > start) {
                    append(unescape(s.substring(start,finish)))
                    i = finish + token.length
                } else {
                    append(token)
                    i = start
                }
            } else append(s[i++])
        }
    }

    fun format(book: JSONObject): String = buildString {
        val title = book.optString("title").trim()
        if (title.isNotEmpty()) append(title).append("\n\n")
        fun rows(array: JSONArray?) {
            if (array == null) return
            for (i in 0 until array.length()) {
                val row = array.getJSONArray(i)
                append((0 until row.length()).joinToString(" | ") { plain(row.optString(it)).replace('\n',' ') })
                append('\n')
            }
        }
        val blocks = book.getJSONArray("blocks")
        val src = StringBuilder()
        val dst = StringBuilder()
        fun flush() {
            if (src.isNotBlank()) append(src).append('\n')
            if (dst.isNotBlank() && src.toString() != dst.toString()) append(dst).append('\n')
            if (src.isNotBlank() || dst.isNotBlank()) append('\n')
            src.clear()
            dst.clear()
        }
        var join = false
        for (i in 0 until blocks.length()) {
            val b = blocks.getJSONObject(i)
            if (!join && !b.optBoolean("inlineWithPrevious")) flush()
            join = b.optBoolean("inlineWithNext")
            when (b.optString("kind")) {
                "image" -> if (b.optBoolean("formula")) {
                    val formula = b.optString("formulaText").ifBlank { "[公式]" }
                    src.append(formula)
                    dst.append(formula)
                }
                "pagebreak" -> Unit
                "hr" -> append("———\n\n")
                "math", "code" -> append(b.optString("text").trimEnd()).append("\n\n")
                "table" -> {
                    rows(b.optJSONArray("rows"))
                    if (b.has("rowsDst")) {
                        append('\n')
                        rows(b.optJSONArray("rowsDst"))
                    }
                    append('\n')
                }
                else -> {
                    val marker = b.optString("marker")
                    val source = b.optString("src", b.optString("text"))
                    src.append(marker).append(plain(source))
                    dst.append(marker).append(plain(b.optString("dst").ifEmpty { source }))
                }
            }
        }
        flush()
    }.trimEnd() + "\n"

    fun sample() = JSONObject("""{"title":"海岸 · Coast","blocks":[
        {"kind":"heading","src":"**潮汐**","dst":"**Tides**"},
        {"kind":"paragraph","src":"海面反射月光。","dst":"The sea reflects the moonlight."},
        {"kind":"list","marker":"• ","src":"日落","dst":"Sunset"},
        {"kind":"table","rows":[["日期","高度"],["3/5","2 m"]],"rowsDst":[["Date","Height"],["3/5","2 m"]]},
        {"kind":"code","text":"h = a * t"},{"kind":"image","formula":true,"formulaText":"v = d/t"}]}""")

    fun preview() = format(sample())
}
