package me.laumss.docucraft.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Per-preset fine-tune snapshot for reflow/bilingual typography. */
data class LayoutSnapshot(
    val marginH: Float = 10.2f,
    val marginV: Float = 4.0f,
    val lineHeight: Float = 1.8f,
    val verticalSpacing: Float = 1.8f,
    val paragraph: Float = 1.0f,
    val indent: Int = 2,
    val stroke: Float = 0.0f,
    val contrast: Float = 0.1f,
    val picture: Float = 0.0f,
    val sans: String = "",
    val kai: String = "",
    val vertical: Boolean = false,
    val split: Boolean = false,
    val reverse: Boolean = false,
    val spreadGap: Int = 0,
    val spreadLeftOnTop: Boolean = false,
    val noteEnabled: Boolean = false,
    val noteSide: String = "auto",
    val notePercent: Int = 42,
    val noteGap: Int = 0,
) {
    internal fun json() = JSONObject().apply {
        put("marginH", marginH.toDouble())
        put("marginV", marginV.toDouble())
        put("lineHeight", lineHeight.toDouble())
        put("verticalSpacing", verticalSpacing.toDouble())
        put("paragraph", paragraph.toDouble())
        put("indent", indent)
        put("stroke", stroke.toDouble())
        put("contrast", contrast.toDouble())
        put("picture", picture.toDouble())
        put("sans", sans)
        put("kai", kai)
        put("vertical", vertical)
        put("spreadGap", this@LayoutSnapshot.spreadGap)
        put("spreadLeftOnTop", this@LayoutSnapshot.spreadLeftOnTop)
        put("noteEnabled", this@LayoutSnapshot.noteEnabled)
        put("noteSide", this@LayoutSnapshot.noteSide)
        put("notePercent", this@LayoutSnapshot.notePercent)
        put("noteGap", this@LayoutSnapshot.noteGap)
        put("split", split)
        put("reverse", reverse)
    }

    companion object {
        internal fun read(json: JSONObject, fallback: LayoutSnapshot = LayoutSnapshot()) = LayoutSnapshot(
            marginH = json.optDouble("marginH", fallback.marginH.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.marginH,
            marginV = json.optDouble("marginV", fallback.marginV.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.marginV,
            lineHeight = json.optDouble("lineHeight", fallback.lineHeight.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.lineHeight,
            verticalSpacing = json.optDouble("verticalSpacing", fallback.verticalSpacing.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.verticalSpacing,
            paragraph = json.optDouble("paragraph", fallback.paragraph.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.paragraph,
            indent = json.optInt("indent", fallback.indent),
            stroke = json.optDouble("stroke", fallback.stroke.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.stroke,
            contrast = json.optDouble("contrast", fallback.contrast.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.contrast,
            picture = json.optDouble("picture", fallback.picture.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.picture,
            sans = json.optString("sans", fallback.sans),
            kai = json.optString("kai", fallback.kai),
            vertical = json.optBoolean("vertical", fallback.vertical),
            spreadGap = json.optInt("spreadGap", fallback.spreadGap).coerceIn(-20, 20),
            spreadLeftOnTop = json.optBoolean("spreadLeftOnTop", fallback.spreadLeftOnTop),
            noteEnabled = json.optBoolean("noteEnabled", fallback.noteEnabled),
            noteSide = json.optString("noteSide", fallback.noteSide).takeIf { it in noteSides } ?: "auto",
            notePercent = json.optInt("notePercent", fallback.notePercent).takeIf { it in noteSizes } ?: 42,
            noteGap = json.optInt("noteGap", fallback.noteGap).takeIf { it in noteGaps } ?: 0,
            split = json.optBoolean("split", fallback.split),
            reverse = json.optBoolean("reverse", fallback.reverse),
        )
    }
}

/** A user-saved custom reflow layout preset. */
data class CustomLayoutStyle(
    val id: String,
    val name: String,
    val base: LayoutSnapshot,
    val current: LayoutSnapshot = base,
    val desc: String = "",
    val bilingualColumns: Boolean = false,
) {
    internal fun json() = JSONObject().apply {
        put("id", id)
        put("name", name)
        if (desc.isNotBlank()) put("desc", desc)
        if (bilingualColumns) put("bilingualColumns", true)
        put("base", base.json())
        put("current", current.json())
    }

    companion object {
        internal fun read(json: JSONObject): CustomLayoutStyle? {
            val id = json.optString("id").ifBlank { return null }
            val name = json.optString("name").ifBlank { return null }
            val desc = json.optString("desc", "")
            val base = LayoutSnapshot.read(json.optJSONObject("base") ?: JSONObject())
            val current = json.optJSONObject("current")?.let { LayoutSnapshot.read(it, base) } ?: base
            return CustomLayoutStyle(id, name, base, current, desc, json.optBoolean("bilingualColumns", false))
        }
    }
}

/** A user-saved custom PDF raster preset. */
data class CustomPdfStyle(
    val id: String,
    val name: String,
    val base: PdfSnapshot,
    val current: PdfSnapshot = base,
    val desc: String = "",
    val slot: Int = -1,
) {
    internal fun json() = JSONObject().apply {
        put("id", id)
        put("name", name)
        if (slot >= 0) put("slot", slot)
        if (desc.isNotBlank()) put("desc", desc)
        put("base", base.json())
        put("current", current.json())
    }

    companion object {
        internal fun read(json: JSONObject): CustomPdfStyle? {
            val id = json.optString("id").ifBlank { return null }
            val name = json.optString("name").ifBlank { return null }
            val desc = json.optString("desc", "")
            val base = PdfSnapshot.read(json.optJSONObject("base") ?: JSONObject())
            val current = json.optJSONObject("current")?.let { PdfSnapshot.read(it, base) } ?: base
            return CustomPdfStyle(id, name, base, current, desc, json.optInt("slot", -1))
        }
    }
}

/** Per-preset fine-tune snapshot for PDF raster processing. */
data class PdfSnapshot(
    val weight: Int = 0,
    val ink: Int = 0,
    val fill: Int = 0,
    val picture: Int = 0,
    val scanClarity: Int = 0,
    val scanClean: Int = 0,
    val watermark: Int = 0,
    val white: Boolean = false,
    val columns: Boolean = false,
    val marginH: Float = 13.4f,
    val marginV: Float = 12.0f,
    val spacing: String = "",
    val landscape: Boolean = false,
    val split: Boolean = false,
    val header: Int = 0,
    val footer: Int = 0,
    val spreadGap: Int = 0,
    val spreadLeftOnTop: Boolean = false,
) {
    internal fun json() = JSONObject().apply {
        put("weight", weight)
        put("ink", ink)
        put("fill", fill)
        put("picture", picture)
        put("scanClarity", scanClarity)
        put("scanClean", scanClean)
        put("watermark", watermark)
        put("white", white)
        put("columns", columns)
        put("marginH", marginH.toDouble())
        put("marginV", marginV.toDouble())
        put("spacing", spacing)
        put("landscape", landscape)
        put("spreadGap", this@PdfSnapshot.spreadGap)
        put("spreadLeftOnTop", this@PdfSnapshot.spreadLeftOnTop)
        put("split", split)
        put("header", header)
        put("footer", footer)
    }

    companion object {
        internal fun read(json: JSONObject, fallback: PdfSnapshot = PdfSnapshot()) = PdfSnapshot(
            weight = json.optInt("weight", fallback.weight),
            ink = json.optInt("ink", fallback.ink),
            fill = json.optInt("fill", fallback.fill),
            picture = json.optInt("picture", fallback.picture),
            scanClarity = json.optInt("scanClarity", fallback.scanClarity).coerceIn(0, 10),
            scanClean = json.optInt("scanClean", fallback.scanClean).coerceIn(0, 10),
            watermark = json.optInt("watermark", fallback.watermark),
            white = json.optBoolean("white", fallback.white),
            columns = json.optBoolean("columns", fallback.columns),
            marginH = json.optDouble("marginH", fallback.marginH.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.marginH,
            marginV = json.optDouble("marginV", fallback.marginV.toDouble()).toFloat().takeIf { it.isFinite() } ?: fallback.marginV,
            spacing = json.optString("spacing", fallback.spacing),
            landscape = json.optBoolean("landscape", fallback.landscape),
            spreadGap = json.optInt("spreadGap", fallback.spreadGap).coerceIn(-20, 20),
            spreadLeftOnTop = json.optBoolean("spreadLeftOnTop", fallback.spreadLeftOnTop),
            split = json.optBoolean("split", fallback.split),
            header = json.optInt("header", fallback.header),
            footer = json.optInt("footer", fallback.footer),
        )
    }
}

// Only this schema is read. Source history and pairing use separate keys in the same store.
data class ConvertPrefs(
    val preset: String = "publish",
    val vertical: Boolean = false,
    val fontSize: Int = 44,
    val fontPath: String = "",
    val sans: String = "",
    val kai: String = "",
    val resolution: Int = 1,
    val quality: Int = 90,
    val landscape: Boolean = false,
    val textLandscape: Boolean = false,
    val marginH: Float = 10.2f,
    val marginV: Float = 4.0f,
    val lineHeight: Float = 1.8f,
    val verticalSpacing: Float = 1.2f,
    val paragraph: Float = 1.0f,
    val indent: Int = 2,
    val white: Boolean = false,
    val bookmarks: Boolean = true,
    val split: Boolean = false,
    val reverse: Boolean = false,
    val ruling: String = "none",
    val footer: Boolean = false,
    val background: String = "",
    val backgroundName: String = "",
    val zhConvert: String = "none",
    val contrast: Float = 0.1f,
    val picture: Float = 0.0f,
    val stroke: Float = 0.0f,
    val presetOverrides: Map<String, LayoutSnapshot> = emptyMap(),
    val customStyles: List<CustomLayoutStyle> = emptyList(),
    val spreadGap: Int = 0,
    val spreadLeftOnTop: Boolean = false,
    val noteEnabled: Boolean = false,
    val noteSide: String = "auto",
    val notePercent: Int = 42,
    val noteGap: Int = 0,
) {
    internal fun json() = JSONObject().apply {
        put("preset", this@ConvertPrefs.preset)
        put("vertical", this@ConvertPrefs.vertical)
        put("fontSize", this@ConvertPrefs.fontSize)
        put("fontPath", this@ConvertPrefs.fontPath)
        put("sans", this@ConvertPrefs.sans)
        put("kai", this@ConvertPrefs.kai)
        put("resolution", this@ConvertPrefs.resolution)
        put("quality", this@ConvertPrefs.quality)
        put("landscape", this@ConvertPrefs.landscape)
        put("textLandscape", this@ConvertPrefs.textLandscape)
        put("marginH", this@ConvertPrefs.marginH.toDouble())
        put("marginV", this@ConvertPrefs.marginV.toDouble())
        put("lineHeight", this@ConvertPrefs.lineHeight.toDouble())
        put("verticalSpacing", this@ConvertPrefs.verticalSpacing.toDouble())
        put("paragraph", this@ConvertPrefs.paragraph.toDouble())
        put("indent", this@ConvertPrefs.indent)
        put("white", this@ConvertPrefs.white)
        put("bookmarks", this@ConvertPrefs.bookmarks)
        put("spreadGap", this@ConvertPrefs.spreadGap)
        put("spreadLeftOnTop", this@ConvertPrefs.spreadLeftOnTop)
        put("noteEnabled", this@ConvertPrefs.noteEnabled)
        put("noteSide", this@ConvertPrefs.noteSide)
        put("notePercent", this@ConvertPrefs.notePercent)
        put("noteGap", this@ConvertPrefs.noteGap)
        put("split", this@ConvertPrefs.split)
        put("reverse", this@ConvertPrefs.reverse)
        put("ruling", this@ConvertPrefs.ruling)
        put("footer", this@ConvertPrefs.footer)
        put("background", this@ConvertPrefs.background)
        put("backgroundName", this@ConvertPrefs.backgroundName)
        put("zhConvert", this@ConvertPrefs.zhConvert)
        put("contrast", this@ConvertPrefs.contrast.toDouble())
        put("picture", this@ConvertPrefs.picture.toDouble())
        put("stroke", this@ConvertPrefs.stroke.toDouble())
        if (presetOverrides.isNotEmpty()) {
            put("presetOverrides", JSONObject().apply {
                for ((key, value) in presetOverrides) put(key, value.json())
            })
        }
        if (customStyles.isNotEmpty()) {
            put("customStyles", JSONArray().apply {
                for (style in customStyles) put(style.json())
            })
        }
    }

    internal fun read(json: JSONObject): ConvertPrefs {
        val overrides = linkedMapOf<String, LayoutSnapshot>()
        json.optJSONObject("presetOverrides")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                obj.optJSONObject(key)?.let { overrides[key] = LayoutSnapshot.read(it) }
            }
        }
        val styles = mutableListOf<CustomLayoutStyle>()
        json.optJSONArray("customStyles")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(CustomLayoutStyle::read)?.let(styles::add)
            }
        }
        return copy(
            preset = json.optString("preset", preset),
            vertical = json.optBoolean("vertical", vertical),
            fontSize = json.optInt("fontSize", fontSize).coerceIn(28, 110),
            fontPath = json.optString("fontPath", fontPath),
            sans = json.optString("sans", sans),
            kai = json.optString("kai", kai),
            resolution = json.optInt("resolution", resolution),
            quality = json.optInt("quality", quality),
            landscape = json.optBoolean("landscape", landscape),
            textLandscape = json.optBoolean("textLandscape", textLandscape),
            marginH = json.optDouble("marginH", marginH.toDouble()).toFloat().takeIf { it.isFinite() } ?: marginH,
            marginV = json.optDouble("marginV", marginV.toDouble()).toFloat().takeIf { it.isFinite() } ?: marginV,
            lineHeight = json.optDouble("lineHeight", lineHeight.toDouble()).toFloat().takeIf { it.isFinite() } ?: lineHeight,
            verticalSpacing = json.optDouble("verticalSpacing", verticalSpacing.toDouble()).toFloat().takeIf { it.isFinite() } ?: verticalSpacing,
            paragraph = json.optDouble("paragraph", paragraph.toDouble()).toFloat().takeIf { it.isFinite() } ?: paragraph,
            indent = json.optInt("indent", indent),
            white = json.optBoolean("white", white),
            bookmarks = json.optBoolean("bookmarks", bookmarks),
            spreadGap = json.optInt("spreadGap", spreadGap).coerceIn(-20, 20),
            spreadLeftOnTop = json.optBoolean("spreadLeftOnTop", spreadLeftOnTop),
            noteEnabled = json.optBoolean("noteEnabled", noteEnabled),
            noteSide = json.optString("noteSide", noteSide).takeIf { it in noteSides } ?: "auto",
            notePercent = json.optInt("notePercent", notePercent).takeIf { it in noteSizes } ?: 42,
            noteGap = json.optInt("noteGap", noteGap).takeIf { it in noteGaps } ?: 0,
            split = json.optBoolean("split", split),
            reverse = json.optBoolean("reverse", reverse),
            ruling = json.optString("ruling", ruling),
            footer = json.optBoolean("footer", footer),
            background = json.optString("background", background),
            backgroundName = json.optString("backgroundName", backgroundName),
            zhConvert = json.optString("zhConvert", zhConvert),
            contrast = json.optDouble("contrast", contrast.toDouble()).toFloat().takeIf { it.isFinite() } ?: contrast,
            picture = json.optDouble("picture", picture.toDouble()).toFloat().takeIf { it.isFinite() } ?: picture,
            stroke = json.optDouble("stroke", stroke.toDouble()).toFloat().takeIf { it.isFinite() } ?: stroke,
            presetOverrides = overrides,
            customStyles = styles,
        )
    }
}

data class PdfPrefs(
    /** A [PdfPreset] key. */
    val preset: String = "clear",
    val weight: Int = 2,
    val ink: Int = 3,
    val fill: Int = 0,
    val picture: Int = 0,
    val scanClarity: Int = 6,
    val scanClean: Int = 5,
    val standardTrim: Boolean = false,
    val compactTrim: Boolean = true,
    val header: Int = 0,
    val footer: Int = 0,
    val white: Boolean = false,
    val columns: Boolean = false,
    val landscape: Boolean = false,
    val watermark: Int = 0,
    val spacing: String = "",
    val split: Boolean = false,
    val marginH: Float = 13.4f,
    val marginV: Float = 12.0f,
    val presetOverrides: Map<String, PdfSnapshot> = emptyMap(),
    val customStyles: List<CustomPdfStyle> = emptyList(),
    val spreadGap: Int = 0,
    val spreadLeftOnTop: Boolean = false,
) {
    val trim: Boolean get() = if (preset == PdfPreset.COMPACT.key) compactTrim else standardTrim

    fun withTrim(enabled: Boolean) = if (preset == PdfPreset.COMPACT.key)
        copy(compactTrim = enabled) else copy(standardTrim = enabled)

    internal fun json() = JSONObject().apply {
        put("preset", this@PdfPrefs.preset)
        put("weight", this@PdfPrefs.weight)
        put("ink", this@PdfPrefs.ink)
        put("fill", this@PdfPrefs.fill)
        put("picture", this@PdfPrefs.picture)
        put("scanClarity", this@PdfPrefs.scanClarity)
        put("scanClean", this@PdfPrefs.scanClean)
        put("autoTrim", standardTrim)
        put("compactAutoTrim", compactTrim)
        put("perPresetCuts", true)
        put("header", this@PdfPrefs.header)
        put("footer", this@PdfPrefs.footer)
        put("white", this@PdfPrefs.white)
        put("columns", this@PdfPrefs.columns)
        put("landscape", this@PdfPrefs.landscape)
        put("watermark", this@PdfPrefs.watermark)
        put("spacing", this@PdfPrefs.spacing)
        put("spreadGap", this@PdfPrefs.spreadGap)
        put("spreadLeftOnTop", this@PdfPrefs.spreadLeftOnTop)
        put("split", this@PdfPrefs.split)
        put("marginH", this@PdfPrefs.marginH.toDouble())
        put("marginV", this@PdfPrefs.marginV.toDouble())
        if (presetOverrides.isNotEmpty()) {
            put("presetOverrides", JSONObject().apply {
                for ((key, value) in presetOverrides) put(key, value.json())
            })
        }
        if (customStyles.isNotEmpty()) {
            put("customStyles", JSONArray().apply {
                for (style in customStyles) put(style.json())
            })
        }
    }

    internal fun read(json: JSONObject): PdfPrefs {
        val overrides = linkedMapOf<String, PdfSnapshot>()
        json.optJSONObject("presetOverrides")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                obj.optJSONObject(key)?.let { overrides[key] = PdfSnapshot.read(it) }
            }
        }
        val styles = mutableListOf<CustomPdfStyle>()
        json.optJSONArray("customStyles")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(CustomPdfStyle::read)?.let(styles::add)
            }
        }
        val key = json.optString("preset", preset)
        val defaultCut = PdfPreset.of(key).defaultCut
        val savedHeader = json.optInt("header", defaultCut)
        val savedFooter = json.optInt("footer", defaultCut)
        // Earlier versions wrote the global auto pair even when neither control was touched.
        val oldAuto = !json.optBoolean("perPresetCuts") && savedHeader == -1 && savedFooter == -1 &&
            styles.none { it.id == key }
        return copy(
            preset = key,
            weight = json.optInt("weight", weight),
            ink = json.optInt("ink", ink),
            fill = json.optInt("fill", fill),
            picture = json.optInt("picture", picture),
            scanClarity = json.optInt("scanClarity", scanClarity).coerceIn(0, 10),
            scanClean = json.optInt("scanClean", scanClean).coerceIn(0, 10),
            // Legacy "trim" was forced on by every preset, never an opt-in.
            standardTrim = json.optBoolean("autoTrim", standardTrim),
            compactTrim = json.optBoolean("compactAutoTrim", compactTrim),
            header = if (oldAuto) defaultCut else savedHeader,
            footer = if (oldAuto) defaultCut else savedFooter,
            white = json.optBoolean("white", white),
            columns = json.optBoolean("columns", columns),
            landscape = json.optBoolean("landscape", landscape),
            watermark = json.optInt("watermark", watermark),
            spacing = json.optString("spacing", spacing),
            spreadGap = json.optInt("spreadGap", spreadGap).coerceIn(-20, 20),
            spreadLeftOnTop = json.optBoolean("spreadLeftOnTop", spreadLeftOnTop),
            split = json.optBoolean("split", split),
            marginH = json.optDouble("marginH", marginH.toDouble()).toFloat().takeIf { it.isFinite() } ?: marginH,
            marginV = json.optDouble("marginV", marginV.toDouble()).toFloat().takeIf { it.isFinite() } ?: marginV,
            presetOverrides = overrides,
            customStyles = styles,
        )
    }
}

data class ComicPrefs(
    val tone: Int = 0,
    val dither: Int = 0,
    val quality: Int = 100,
    val spread: Int = 0,
    val split: Int = 0,
    val margin: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    /** Reading order. Joined or split spreads also carry it in [spread] and [split]. */
    val rtl: Boolean = true,
) {
    internal fun json() = JSONObject().apply {
        put("rtl", this@ComicPrefs.rtl)
        put("tone", this@ComicPrefs.tone)
        put("dither", this@ComicPrefs.dither)
        put("quality", this@ComicPrefs.quality)
        put("spread", this@ComicPrefs.spread)
        put("split", this@ComicPrefs.split)
        put("margin", this@ComicPrefs.margin)
        put("width", this@ComicPrefs.width)
        put("height", this@ComicPrefs.height)
    }

    internal fun read(json: JSONObject) = copy(
        tone = json.optInt("tone", tone),
        dither = json.optInt("dither", dither),
        quality = json.optInt("quality", quality),
        spread = json.optInt("spread", spread),
        split = json.optInt("split", split),
        margin = json.optInt("margin", margin),
        width = json.optInt("width", width),
        height = json.optInt("height", height),
    ).let { it.copy(rtl = json.optBoolean("rtl", it.impliedRtl ?: rtl)) }

    /** The order a saved spread setting implies (spread 1 = left to right, 2 = right to left; split the reverse). */
    private val impliedRtl: Boolean? get() = when {
        spread == 1 || split == 2 -> false
        spread == 2 || split == 1 -> true
        else -> null
    }
}

data class PrintPrefs(
    val paper: String = "A4",
    val copies: Int = 1,
    val perSheet: Int = 1,
    val reverse: Boolean = false,
    val noteBlank: Boolean = false,
    val duplex: String = "one-sided",
    val highQuality: Boolean = false,
    val noteLandscape: Boolean = false,
    val pdfLandscape: Boolean = false,
    val noteMarginMm: Int = 5,
    val pdfMarginMm: Int = 5,
    val black: Int = 0,
    val deepGray: Int = 0,
    val lightGray: Int = 0,
    val noteText: Int = 0,
    val noteLink: Int = 0,
    val pdfText: Int = 0,
    val opacity: Float = 0.35f,
    val author: String = "Supernote",
) {
    companion object {
        val papers = listOf("A4", "A5", "A6", "B4", "B5", "B4J", "B5J")
        val margins = listOf(0, 3, 5, 8, 10, 15, 20)
        val sides = listOf("one-sided", "two-sided-long-edge", "two-sided-short-edge")
        private fun margin(mm: Int) = margins.minBy { kotlin.math.abs(mm.toLong() - it) }
    }

    internal fun json() = JSONObject()
        .put("paper", paper)
        .put("copies", copies)
        .put("perSheet", perSheet)
        .put("reverse", reverse)
        .put("noteBlank", noteBlank)
        .put("duplex", duplex)
        .put("highQuality", highQuality)
        .put("noteLandscape", noteLandscape)
        .put("pdfLandscape", pdfLandscape)
        .put("noteMarginMm", noteMarginMm)
        .put("pdfMarginMm", pdfMarginMm)
        .put("black", black)
        .put("deepGray", deepGray)
        .put("lightGray", lightGray)
        .put("noteText", noteText)
        .put("noteLink", noteLink)
        .put("pdfText", pdfText)
        .put("opacity", opacity.toDouble())
        .put("author", author)

    internal fun read(json: JSONObject) = copy(
        paper = json.optString("paper", paper).takeIf { it in papers } ?: paper,
        copies = json.optInt("copies", copies).coerceIn(1, 99),
        perSheet = json.optInt("perSheet", perSheet).takeIf { it in setOf(1, 2, 4) } ?: perSheet,
        reverse = json.optBoolean("reverse", reverse),
        noteBlank = json.optBoolean("noteBlank", noteBlank),
        duplex = json.optString("duplex", duplex).takeIf { it in sides } ?: duplex,
        highQuality = json.optBoolean("highQuality", highQuality),
        noteLandscape = json.optBoolean("noteLandscape", noteLandscape),
        pdfLandscape = json.optBoolean("pdfLandscape", pdfLandscape),
        noteMarginMm = margin(json.optInt("noteMarginMm", noteMarginMm)),
        pdfMarginMm = margin(json.optInt("pdfMarginMm", pdfMarginMm)),
        black = json.optInt("black", black).coerceIn(0, 3),
        deepGray = json.optInt("deepGray", deepGray).coerceIn(0, 3),
        lightGray = json.optInt("lightGray", lightGray).coerceIn(0, 3),
        noteText = json.optInt("noteText", noteText).coerceIn(0, 3),
        noteLink = json.optInt("noteLink", noteLink).coerceIn(0, 3),
        pdfText = json.optInt("pdfText", pdfText).coerceIn(0, 3),
        opacity = json.optDouble("opacity", opacity.toDouble()).toFloat().takeIf { it.isFinite() } ?: opacity,
        author = json.optString("author", author),
    )
}

data class TranslatePrefs(
    val columns: Boolean = false,
    val target: String = "",
    val landscape: Boolean = false,
) {
    internal fun json() = JSONObject().apply {
        put("columns", this@TranslatePrefs.columns)
        put("target", this@TranslatePrefs.target)
        put("landscape", this@TranslatePrefs.landscape)
    }

    internal fun read(json: JSONObject) = copy(
        columns = json.optBoolean("columns", columns),
        target = json.optString("target", target),
        landscape = json.optBoolean("landscape", landscape),
    )
}

data class GeneralPrefs(
    val enableCompanion: Boolean = false,
    val pageImages: Boolean = false,
    val exportName: ExportName = ExportName.DATE_FIRST,
    val exportFolder: Boolean = false,
    val multiDocument: Boolean = false,
) {
    internal fun json() = JSONObject().apply {
        put("enableCompanion", this@GeneralPrefs.enableCompanion)
        put("pageImages", this@GeneralPrefs.pageImages)
        put("exportName", exportName.name)
        put("exportFolder", exportFolder)
        put("multiDocument", multiDocument)
    }

    internal fun read(json: JSONObject) = copy(
        enableCompanion = json.optBoolean("enableCompanion", enableCompanion),
        pageImages = json.optBoolean("pageImages", pageImages),
        exportName = ExportName.values().firstOrNull { it.name == json.optString("exportName") } ?: exportName,
        exportFolder = json.optBoolean("exportFolder", exportFolder),
        multiDocument = json.optBoolean("multiDocument", multiDocument),
    )
}

data class AppSettings(
    val convert: ConvertPrefs = ConvertPrefs(),
    val pdf: PdfPrefs = PdfPrefs(),
    val comic: ComicPrefs = ComicPrefs(),
    val print: PrintPrefs = PrintPrefs(),
    val translate: TranslatePrefs = TranslatePrefs(),
    val general: GeneralPrefs = GeneralPrefs(),
) {
    fun encode() = JSONObject()
        .put("convert", convert.json())
        .put("pdf", pdf.json())
        .put("comic", comic.json())
        .put("print", print.json())
        .put("translate", translate.json())
        .put("general", general.json())
        .toString()

    fun save(context: Context) {
        store(context).edit().putString("options", encode()).apply()
    }

    companion object {
        const val NAME = "docucraft_prefs_v2"
        fun store(context: Context) = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        fun load(context: Context) = decode(store(context).getString("options", null).orEmpty())
        fun decode(json: String): AppSettings {
            val obj = runCatching { JSONObject(json) }.getOrElse { return AppSettings() }
            return AppSettings(
                convert = ConvertPrefs().read(obj.optJSONObject("convert") ?: JSONObject()),
                pdf = PdfPrefs().read(obj.optJSONObject("pdf") ?: JSONObject()),
                comic = ComicPrefs().read(obj.optJSONObject("comic") ?: JSONObject()),
                print = PrintPrefs().read(obj.optJSONObject("print") ?: JSONObject()),
                translate = TranslatePrefs().read(obj.optJSONObject("translate") ?: JSONObject()),
                general = GeneralPrefs().read(obj.optJSONObject("general") ?: JSONObject()),
            )
        }
    }
}
