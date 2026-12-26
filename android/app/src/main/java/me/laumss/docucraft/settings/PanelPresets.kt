package me.laumss.docucraft.settings

import me.laumss.docucraft.convert.Mode

/** Line height, paragraph spacing (em), side and top/bottom margins of a reflow preset. */
data class LayoutSeed(val line: Float, val paragraph: Float, val side: Float, val edge: Float)

/** Reflow presets for compact, book, wide and note layouts. */
val layoutPresets: Map<String, LayoutSeed> = linkedMapOf(
    "web" to LayoutSeed(1.4f, .5f, 11.4f, 4f),
    "publish" to LayoutSeed(1.8f, 1f, 10.2f, 4f),
    "fresh" to LayoutSeed(1.9f, 1.2f, 12.6f, 4f),
    "note" to LayoutSeed(1.55f, .4f, 10f, 7f),
)

/** Built-in reflow preset order shown in the right preset column. */
val builtinReflowPresets = listOf("web", "publish", "fresh", "vertical", "note", "spread")

internal const val BILINGUAL_COLUMNS = "bilingual_columns"

internal fun ConvertPrefs.isColumnStyle(key: String = preset) =
    customStyles.any { it.id == key && it.bilingualColumns }

/** The bilingual columns preset has its own edits and uses the book preset's horizontal defaults. */
internal fun AppSettings.layoutFor(mode: Mode): ConvertPrefs = when {
    mode != Mode.BILINGUAL_PDF -> convert
    translate.columns && !convert.isColumnStyle() -> convert.switchPreset(BILINGUAL_COLUMNS)
    convert.vertical -> convert.switchPreset("publish")
    else -> convert
}

internal fun AppSettings.selectLayout(mode: Mode, key: String) = copy(
    convert = convert.switchPreset(key),
    translate = if (mode == Mode.BILINGUAL_PDF)
        translate.copy(columns = key == BILINGUAL_COLUMNS || convert.isColumnStyle(key)) else translate,
)

const val MAX_CUSTOM_PRESETS = 5
val reflowCustomSlots get() = MAX_CUSTOM_PRESETS
val pdfCustomSlots get() = MAX_CUSTOM_PRESETS

/** Active preset id: custom style id, "vertical", "spread", or one of [layoutPresets]. */
fun ConvertPrefs.activePresetKey(): String = when {
    customStyles.any { it.id == preset } -> preset
    vertical -> "vertical"
    split -> "spread"
    preset == BILINGUAL_COLUMNS || preset in layoutPresets -> preset
    else -> "publish"
}

internal val noteSides = listOf("auto", "top", "bottom", "left", "right")
internal val noteSizes = listOf(25, 33, 42, 50)
internal val noteGaps = listOf(0, 1, 2, 4)
internal val ConvertPrefs.isNote get() = preset == "note" || noteEnabled

fun ConvertPrefs.snapshot(): LayoutSnapshot = LayoutSnapshot(
    marginH = marginH,
    marginV = marginV,
    lineHeight = lineHeight,
    verticalSpacing = verticalSpacing,
    paragraph = paragraph,
    indent = indent,
    stroke = stroke,
    contrast = contrast,
    picture = picture,
    sans = sans,
    kai = kai,
    vertical = vertical,
    spreadGap = spreadGap,
    spreadLeftOnTop = spreadLeftOnTop,
    noteEnabled = isNote,
    noteSide = noteSide,
    notePercent = notePercent,
    noteGap = noteGap,
    split = split,
    reverse = reverse,
)

fun ConvertPrefs.applySnapshot(s: LayoutSnapshot): ConvertPrefs = copy(
    marginH = s.marginH,
    marginV = s.marginV,
    lineHeight = s.lineHeight,
    verticalSpacing = s.verticalSpacing,
    paragraph = s.paragraph,
    indent = s.indent,
    stroke = s.stroke,
    contrast = s.contrast,
    picture = s.picture,
    sans = s.sans,
    kai = s.kai,
    vertical = s.vertical,
    spreadGap = s.spreadGap,
    spreadLeftOnTop = s.spreadLeftOnTop,
    noteEnabled = s.noteEnabled,
    noteSide = s.noteSide,
    notePercent = s.notePercent,
    noteGap = s.noteGap,
    split = s.split,
    reverse = s.reverse,
)

/** Factory snapshot for a built-in reflow preset key. */
fun factoryReflowSnapshot(key: String): LayoutSnapshot = when (key) {
    BILINGUAL_COLUMNS -> factoryReflowSnapshot("publish")
    "vertical" -> {
        val seed = layoutPresets.getValue("publish")
        LayoutSnapshot(
            marginH = seed.side, marginV = seed.edge, lineHeight = seed.line,
            verticalSpacing = 1.8f, paragraph = 1.2f, indent = 2, vertical = true, split = false,
        )
    }
    "spread" -> {
        val seed = layoutPresets.getValue("publish")
        LayoutSnapshot(
            marginH = seed.side, marginV = seed.edge, lineHeight = seed.line,
            verticalSpacing = 1.8f, paragraph = seed.paragraph, indent = 2, vertical = false, split = true,
        )
    }
    in layoutPresets -> {
        val seed = layoutPresets.getValue(key)
        LayoutSnapshot(
            marginH = seed.side, marginV = seed.edge, lineHeight = seed.line,
            verticalSpacing = 1.8f, paragraph = seed.paragraph, indent = 2, vertical = false, split = false,
            noteEnabled = key == "note",
        )
    }
    else -> LayoutSnapshot()
}

/** [name]'s factory spacing and margins (clears vertical/split unless selected). */
fun ConvertPrefs.withPreset(name: String): ConvertPrefs {
    if (name == "vertical") return withVertical()
    if (name == "spread") return withSpread()
    val seed = layoutPresets.getValue(name)
    return copy(preset = name, lineHeight = seed.line, paragraph = seed.paragraph,
        marginH = seed.side, marginV = seed.edge, indent = 2, verticalSpacing = 1.8f,
        vertical = false, split = false, noteEnabled = name == "note", noteSide = "auto",
        notePercent = 42, noteGap = 0, spreadGap = 0, spreadLeftOnTop = false)
}

/** Use the book preset with vertical columns. */
fun ConvertPrefs.withVertical(): ConvertPrefs =
    withPreset("publish").copy(preset = "vertical", vertical = true, split = false, paragraph = 1.2f, reverse = false, landscape = false)

/** Combine two half-pages on one landscape sheet. */
fun ConvertPrefs.withSpread(): ConvertPrefs =
    withPreset("publish").copy(preset = "spread", vertical = false, split = true, reverse = false, landscape = false)

/**
 * Switches to [targetKey] while saving the current preset's customized parameters into [presetOverrides]
 * (or [customStyles]). Switching back restores those saved edits.
 */
fun ConvertPrefs.switchPreset(targetKey: String): ConvertPrefs {
    val curKey = activePresetKey()
    if (curKey == targetKey) return this
    val curSnap = snapshot()
    val updatedCustoms = customStyles.map { if (it.id == curKey) it.copy(current = curSnap) else it }
    val updatedOverrides = if (customStyles.any { it.id == curKey }) presetOverrides
        else presetOverrides + (curKey to curSnap)
    val targetCustom = updatedCustoms.firstOrNull { it.id == targetKey }
    val targetPreset = when {
        targetCustom != null -> targetCustom.id
        targetKey == "vertical" -> "vertical"
        targetKey == "spread" -> "spread"
        targetKey == BILINGUAL_COLUMNS || targetKey in layoutPresets -> targetKey
        else -> "publish"
    }
    val rawSnap = targetCustom?.current ?: updatedOverrides[targetPreset] ?: factoryReflowSnapshot(targetPreset)
    val targetSnap = if (targetCustom != null) rawSnap
        else rawSnap.copy(vertical = targetPreset == "vertical", split = targetPreset == "spread")
    return copy(
        preset = targetPreset,
        presetOverrides = updatedOverrides,
        customStyles = updatedCustoms,
    ).applySnapshot(targetSnap)
}

/** Copies the currently selected style's parameters into a new custom style (up to [reflowCustomSlots]) and activates it. */
fun ConvertPrefs.saveCustomStyle(
    name: String,
    desc: String = "",
    id: String = "custom_${System.currentTimeMillis()}",
): ConvertPrefs {
    if (customStyles.size >= reflowCustomSlots) return this
    val curKey = activePresetKey()
    val curSnap = snapshot()
    val updatedCustoms = customStyles.map { if (it.id == curKey) it.copy(current = curSnap) else it }
    val updatedOverrides = if (customStyles.any { it.id == curKey }) presetOverrides
        else presetOverrides + (curKey to curSnap)
    val style = CustomLayoutStyle(id = id, name = name, base = curSnap, current = curSnap, desc = desc.trim(),
        bilingualColumns = curKey == BILINGUAL_COLUMNS || isColumnStyle(curKey))
    return copy(
        preset = id,
        presetOverrides = updatedOverrides,
        customStyles = updatedCustoms + style,
    )
}

internal enum class PresetEffect(val label: String) {
    PLAIN("preset_plain"), VERTICAL("preset_vertical"), NOTE("preset_note"), SPREAD("preset_spread"),
    COLUMNS("pdf_preset_columns"), BILINGUAL("preset_bilingual_columns")
}

internal fun LayoutSnapshot.effect() = when {
    vertical -> PresetEffect.VERTICAL
    split -> PresetEffect.SPREAD
    noteEnabled -> PresetEffect.NOTE
    else -> PresetEffect.PLAIN
}

internal fun PdfSnapshot.effect() = when {
    split -> PresetEffect.SPREAD
    columns -> PresetEffect.COLUMNS
    else -> PresetEffect.PLAIN
}

// The active style can have live adjustments that have not been switched out yet.
// Only change the effect in the reset baseline, preserving its original tuning.
internal fun ConvertPrefs.editStyle(id: String, name: String, desc: String, effect: PresetEffect): ConvertPrefs {
    fun LayoutSnapshot.updated() = copy(vertical = effect == PresetEffect.VERTICAL,
        split = effect == PresetEffect.SPREAD, noteEnabled = effect == PresetEffect.NOTE)
    val style = customStyles.firstOrNull { it.id == id } ?: return this
    val live = if (preset == id) snapshot() else style.current
    val edited = style.copy(name = name, desc = desc, base = style.base.updated(), current = live.updated(),
        bilingualColumns = effect == PresetEffect.BILINGUAL)
    val next = copy(customStyles = customStyles.map { if (it.id == id) edited else it })
    return if (preset == id) next.applySnapshot(edited.current) else next
}

internal fun PdfPrefs.editStyle(id: String, name: String, desc: String, effect: PresetEffect): PdfPrefs {
    fun PdfSnapshot.updated() = copy(columns = effect == PresetEffect.COLUMNS,
        split = effect == PresetEffect.SPREAD, landscape = landscape && effect != PresetEffect.SPREAD)
    val style = customStyles.firstOrNull { it.id == id } ?: return this
    val live = if (preset == id) snapshot() else style.current
    val edited = style.copy(name = name, desc = desc, base = style.base.updated(), current = live.updated())
    val next = copy(customStyles = customStyles.map { if (it.id == id) edited else it })
    return if (preset == id) next.applySnapshot(edited.current) else next
}

/** Deletes a user-saved custom style, switching back to "publish" if it was active. */
fun ConvertPrefs.deleteCustomStyle(id: String): ConvertPrefs {
    val remaining = customStyles.filterNot { it.id == id }
    if (remaining.size == customStyles.size) return this
    val next = copy(customStyles = remaining)
    if (preset != id) return next
    val snap = next.presetOverrides["publish"] ?: factoryReflowSnapshot("publish")
    return next.copy(preset = "publish").applySnapshot(snap)
}

/** Baseline that fine-tuning is measured against and reset to for the currently active preset. */
internal fun ConvertPrefs.presetBaseline(): ConvertPrefs {
    val key = activePresetKey()
    val custom = customStyles.firstOrNull { it.id == key }
    if (custom != null) return copy(preset = key).applySnapshot(custom.base)
    return copy(preset = key).applySnapshot(factoryReflowSnapshot(key))
}

/** Resets ONLY the active preset back to its factory baseline (or saved base for a custom style). */
fun ConvertPrefs.resetActivePreset(): ConvertPrefs {
    val key = activePresetKey()
    val custom = customStyles.firstOrNull { it.id == key }
    if (custom != null) {
        val updated = customStyles.map { if (it.id == key) it.copy(current = it.base) else it }
        return copy(customStyles = updated).applySnapshot(custom.base)
    }
    return copy(presetOverrides = presetOverrides - key).applySnapshot(factoryReflowSnapshot(key))
}

/** PDF presets for text clarity, contrast, column splitting and dark backgrounds. */
enum class PdfPreset(val key: String, val defaultCut: Int = 0) {
    CLEAR("clear"), DARKEN("darken"), COLUMNS("columns"), INVERT("invert"), SPREAD("spread"),
    COMPACT("compact", defaultCut = -1);

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: CLEAR
    }
}

private fun neutralPdf() = PdfPrefs(weight = 0, ink = 0, scanClarity = 0, scanClean = 0)

fun PdfPreset.baseline(): PdfPrefs = when (this) {
    PdfPreset.CLEAR, PdfPreset.COMPACT -> PdfPrefs()
    PdfPreset.DARKEN -> PdfPrefs(weight = 5, ink = 6, scanClarity = 3, scanClean = 1)
    PdfPreset.COLUMNS -> neutralPdf().copy(columns = true)
    PdfPreset.INVERT -> neutralPdf().copy(white = true)
    PdfPreset.SPREAD -> neutralPdf().copy(split = true)
}.copy(preset = key, header = defaultCut, footer = defaultCut)

fun PdfPrefs.snapshot(): PdfSnapshot = PdfSnapshot(
    weight = weight, ink = ink, fill = fill, picture = picture, watermark = watermark,
    scanClarity = scanClarity, scanClean = scanClean,
    white = white, columns = columns, marginH = marginH, marginV = marginV,
    spreadGap = spreadGap,
    spreadLeftOnTop = spreadLeftOnTop,
    spacing = spacing, landscape = landscape, split = split, header = header, footer = footer,
)

fun PdfPrefs.applySnapshot(s: PdfSnapshot): PdfPrefs = copy(
    weight = s.weight, ink = s.ink, fill = s.fill, picture = s.picture, watermark = s.watermark,
    scanClarity = s.scanClarity, scanClean = s.scanClean,
    white = s.white, columns = s.columns, marginH = s.marginH, marginV = s.marginV,
    spreadGap = s.spreadGap,
    spreadLeftOnTop = s.spreadLeftOnTop,
    spacing = s.spacing, landscape = s.landscape, split = s.split, header = s.header, footer = s.footer,
)

/** Applies [p]'s tone, white text, columns, spread and edge cuts. Auto-trim stays independent. */
fun PdfPrefs.withPreset(p: PdfPreset): PdfPrefs {
    val b = p.baseline()
    return copy(preset = b.preset, weight = b.weight, ink = b.ink, fill = b.fill, picture = b.picture,
        scanClarity = b.scanClarity, scanClean = b.scanClean,
        watermark = b.watermark, white = b.white, columns = b.columns, split = b.split,
        spreadGap = b.spreadGap, spreadLeftOnTop = b.spreadLeftOnTop,
        landscape = if (b.split) false else landscape, header = b.header, footer = b.footer)
}

/** Active PDF preset id: custom style id or one of [PdfPreset]. */
fun PdfPrefs.activePresetKey(): String =
    if (customStyles.any { it.id == preset }) preset else PdfPreset.of(preset).key

/** Baseline that fine-tuning is measured against for the active PDF preset (built-in or custom). */
internal fun PdfPrefs.presetBaseline(): PdfPrefs {
    val key = activePresetKey()
    val custom = customStyles.firstOrNull { it.id == key }
    if (custom != null) return copy(preset = key).applySnapshot(custom.base)
    return PdfPreset.of(key).baseline()
}

/** Switches PDF preset by key (built-in [PdfPreset] key or custom PDF style id) while keeping per-preset edits. */
fun PdfPrefs.switchPreset(targetKey: String): PdfPrefs {
    val curKey = activePresetKey()
    if (curKey == targetKey) return this
    val curSnap = snapshot()
    val updatedCustoms = customStyles.map { if (it.id == curKey) it.copy(current = curSnap) else it }
    val updatedOverrides = if (customStyles.any { it.id == curKey }) presetOverrides
        else presetOverrides + (curKey to curSnap)
    val targetCustom = updatedCustoms.firstOrNull { it.id == targetKey }
    if (targetCustom != null) {
        return copy(
            preset = targetCustom.id,
            presetOverrides = updatedOverrides,
            customStyles = updatedCustoms,
        ).applySnapshot(targetCustom.current)
    }
    val target = PdfPreset.of(targetKey)
    val base = target.baseline()
    val raw = updatedOverrides[target.key] ?: base.snapshot()
    val nextSnap = raw.copy(
        columns = base.columns,
        split = base.split,
        landscape = if (base.split) false else raw.landscape,
    )
    return copy(
        preset = target.key,
        presetOverrides = updatedOverrides,
        customStyles = updatedCustoms,
    ).applySnapshot(nextSnap)
}

/** Switches PDF preset while keeping per-preset modifications (preset-defined columns/spread stay pinned). */
fun PdfPrefs.switchPreset(target: PdfPreset): PdfPrefs = switchPreset(target.key)

/** Copies the currently selected PDF style into a new custom style (up to [pdfCustomSlots]) and activates it. */
fun PdfPrefs.saveCustomStyle(
    name: String,
    desc: String = "",
    id: String = "pdf_custom_${System.currentTimeMillis()}",
    slot: Int? = null,
): PdfPrefs {
    if (customStyles.size >= pdfCustomSlots) return this
    val position = slot ?: customStyles.size
    val curKey = activePresetKey()
    val curSnap = snapshot()
    val updatedCustoms = customStyles.map { if (it.id == curKey) it.copy(current = curSnap) else it }
    val updatedOverrides = if (customStyles.any { it.id == curKey }) presetOverrides
        else presetOverrides + (curKey to curSnap)
    val style = CustomPdfStyle(id, name, curSnap, curSnap, desc.trim(), slot = position)
    return copy(
        preset = id,
        presetOverrides = updatedOverrides,
        customStyles = updatedCustoms + style,
    )
}

/** Deletes a user-saved custom PDF style, switching back to "clear" if it was active. */
fun PdfPrefs.deleteCustomStyle(id: String): PdfPrefs {
    val remaining = customStyles.filterNot { it.id == id }
    if (remaining.size == customStyles.size) return this
    val next = copy(customStyles = remaining)
    if (preset != id) return next
    val base = PdfPreset.CLEAR.baseline()
    val snap = (next.presetOverrides[base.preset] ?: base.snapshot()).copy(columns = false, split = false)
    return next.copy(preset = base.preset).applySnapshot(snap)
}

/** Resets ONLY the active PDF preset to its factory values (or saved base for a custom PDF style). */
fun PdfPrefs.resetActivePreset(): PdfPrefs {
    val key = activePresetKey()
    val custom = customStyles.firstOrNull { it.id == key }
    if (custom != null) {
        val updated = customStyles.map { if (it.id == key) it.copy(current = it.base) else it }
        return copy(customStyles = updated).applySnapshot(custom.base)
    }
    val cur = PdfPreset.of(key)
    val base = cur.baseline()
    return copy(presetOverrides = presetOverrides - cur.key).applySnapshot(base.snapshot())
}

/** Keep, combine or split pages. */
enum class SpreadHandling { KEEP, MERGE, SPLIT }

fun ComicPrefs.handling() = when {
    spread > 0 -> SpreadHandling.MERGE
    split > 0 -> SpreadHandling.SPLIT
    else -> SpreadHandling.KEEP
}

/** The core's spread values: join 1 = left to right, 2 = right to left; split 1 = right to left, 2 = left to right. */
fun ComicPrefs.withLayout(rtl: Boolean, handling: SpreadHandling) = copy(
    rtl = rtl,
    spread = if (handling == SpreadHandling.MERGE) (if (rtl) 2 else 1) else 0,
    split = if (handling == SpreadHandling.SPLIT) (if (rtl) 1 else 2) else 0,
)
