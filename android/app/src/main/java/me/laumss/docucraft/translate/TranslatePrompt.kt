package me.laumss.docucraft.translate

import org.json.JSONArray
import org.json.JSONObject

/** Shared language choices, system instructions and response parsing for bilingual translation. */
internal object TranslatePrompt {

    data class Target(val code: String, val label: String, val englishName: String)

    /** Language codes shared with Notipal and Lexi. */
    val targets = listOf(
        Target("zh", "简体中文", "Simplified Chinese"),
        Target("zh-Hant", "繁體中文", "Traditional Chinese"),
        Target("en", "English", "English"),
        Target("ja", "日本語", "Japanese"),
        Target("ko", "한국어", "Korean"),
        Target("fr", "Français", "French"),
        Target("de", "Deutsch", "German"),
        Target("es", "Español", "Spanish"),
        Target("ru", "Русский", "Russian"),
    )

    fun target(code: String): Target = targets.firstOrNull { it.code == code } ?: targets.first()

    /** Default to Simplified Chinese for a Chinese UI and English otherwise. */
    fun defaultTarget(zhUi: Boolean): String = if (zhUi) "zh" else "en"

    /** [fenced]: reply in a ```json block. Web AIs render bare JSON as Markdown; a code block keeps the text verbatim. */
    fun systemPrompt(code: String, fenced: Boolean = false): String {
        val lang = target(code).englishName
        val output = if (fenced) "- Reply with the JSON in a single ```json code block and nothing outside it."
            else "- Output the JSON only: no explanations, no notes, no markdown code fences."
        val shape = if (fenced) "a JSON object" else "only a JSON object"
        return """
You are a professional translation engine. Translate every item of the JSON the user sends into $lang.
Input: {"target":"$code","items":[{"id":1,"text":"..."}, ...]}
Output: $shape of the same shape, {"items":[{"id":1,"text":"<translation>"}, ...]}, with exactly the same ids in the same order, one output item for each input item. Never merge, split, drop or add items.
Rules:
- Keep the line breaks inside each item.
- Preserve **bold**, *italic*, `inline code`, [text](url), backslash escapes and math delimiters. Translate labels, never targets or formulas.
- Keep code, inline code, URLs, e-mail addresses, numbers, formulas, citation marks such as [12] and placeholders unchanged.
- Keep proper names that have no established translation.
- Items are paragraphs, headings, list items or table cells, sometimes fragments; translate each one as it stands.
- Text that is already in $lang is returned unchanged.
$output
""".trim()
    }

    fun batchJson(code: String, items: List<Pair<Int, String>>): String {
        val arr = JSONArray()
        items.forEach { (id, text) -> arr.put(JSONObject().put("id", id).put("text", text)) }
        return JSONObject().put("target", code).put("items", arr).toString()
    }

    /** Map response IDs to translations, tolerating code fences and surrounding text. */
    fun parseReply(reply: String): Map<Int, String>? {
        var text = reply.trim()
        if (text.startsWith("```")) {
            text = text.substringAfter('\n', "").substringBeforeLast("```").trim()
        }
        val array: JSONArray = try {
            val objStart = text.indexOf('{')
            val arrStart = text.indexOf('[')
            if (arrStart >= 0 && (objStart < 0 || arrStart < objStart)) {
                JSONArray(text.substring(arrStart, text.lastIndexOf(']') + 1))
            } else {
                if (objStart < 0) return null
                val obj = JSONObject(text.substring(objStart, text.lastIndexOf('}') + 1))
                obj.optJSONArray("items") ?: return null
            }
        } catch (_: Exception) {
            salvage(text) ?: return null
        }
        return collect(array)
    }

    /** One complete `{"id":…,"text":"…"}` item: the key order models write, the text a JSON string literal. */
    private val ITEM = Regex("""\{\s*"id"\s*:\s*("?)(\d+)\1\s*,\s*"text"\s*:\s*("(?:[^"\\]|\\.)*")\s*\}""")

    /**
     * The complete items of a reply that is not valid JSON, mostly one cut off at the web chat's length limit;
     * null when there are none. The caller sends the missing items again.
     */
    private fun salvage(text: String): JSONArray? {
        val items = JSONArray()
        for (match in ITEM.findAll(text)) {
            val translation = try { JSONArray("[${match.groupValues[3]}]").getString(0) } catch (_: Exception) { continue }
            items.put(JSONObject().put("id", match.groupValues[2]).put("text", translation))
        }
        return items.takeIf { it.length() > 0 }
    }

    private fun collect(array: JSONArray): Map<Int, String> {
        val out = HashMap<Int, String>()
        val conflicting = mutableSetOf<Int>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            // A fractional or overflowing id must not be coerced to a different paragraph.
            val id = item.opt("id")?.toString()?.trim()?.toIntOrNull() ?: continue
            if (id < 1 || id in conflicting) continue
            val translation = item.opt("text") as? String ?: continue
            if (translation.isBlank()) continue
            val previous = out[id]
            if (previous == null) out[id] = translation
            else if (previous != translation) {
                // Omit ambiguous translations so the caller retries only those paragraphs.
                out.remove(id)
                conflicting.add(id)
            }
        }
        return out
    }
}
