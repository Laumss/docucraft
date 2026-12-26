package me.laumss.docucraft.ui.picker

import me.laumss.docucraft.convert.Modes

/** Conversion accepts exactly the inputs for which the session can resolve a mode. */
object PickerFormats {
    const val MAX_DOCUMENTS = 5
    val fonts = setOf("ttf", "otf", "ttc", "otc")
    val images = Modes.images
    val documents = Modes.supported - images
    val printable = setOf("note", "pdf")

    private val productOrder = listOf("epub", "pdf", "txt", "md", "docx", "mobi", "azw3", "prc", "kf8",
        "cbz", "zip", "jpg", "png", "webp")

    private fun key(ext: String) = when (ext) {
        "markdown" -> "md"
        "jpeg" -> "jpg"
        else -> ext
    }

    fun detail(name: String, size: Long): String {
        val ext = Modes.ext(name).uppercase().ifBlank { "FILE" }
        return "$ext · ${formatSize(size)}"
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1L shl 10 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    fun keys(types: Set<String>): List<String> {
        val names = types.mapTo(mutableSetOf(), ::key)
        return productOrder.filter(names::remove) + names.sorted()
    }

    // Root aggregation skips archives until ZIP is selected. Folder browsing
    // and the chip list still use the full set of supported extensions.
    internal fun scanTypes(types: Set<String>, root: Boolean, chips: Set<String>) =
        if (root && "zip" !in chips && "zip" in types) types - "zip" else types

    fun matches(name: String, types: Set<String>, chips: Set<String> = emptySet()): Boolean {
        val ext = Modes.ext(name)
        return ext in types && (chips.isEmpty() || key(ext) in chips)
    }

    fun hasImages(types: Set<String>, chips: Set<String>) = types.any { key(it) in chips }
}

/** One ordered collection across folders and filters. Only image selections use the image limit. */
internal class PickerSelection(
    private val allowImageMulti: Boolean,
    private val allowDocMulti: Boolean,
    private val maxImages: Int,
    private val existingDocuments: Set<String> = emptySet(),
) {
    private val chosen = linkedMapOf<String, Boolean>()
    val paths get() = chosen.keys.toList()
    operator fun contains(path: String) = chosen.containsKey(path)
    fun order(path: String): Int = when (chosen[path]) {
        true -> if (allowImageMulti) chosen.keys.indexOf(path) + 1 else 0
        false -> if (allowDocMulti) chosen.keys.indexOf(path) + 1 else 0
        null -> 0
    }
    fun clear() = chosen.clear()

    fun select(path: String, image: Boolean): Boolean {
        if (chosen.remove(path) != null) return true
        if (image && !allowImageMulti || !image && !allowDocMulti) chosen.clear()
        if (image && chosen.values.count { it } >= maxImages) return false
        if (!image && path !in existingDocuments &&
            existingDocuments.size + chosen.count { !it.value && it.key !in existingDocuments } >= PickerFormats.MAX_DOCUMENTS
        ) return false
        chosen[path] = image
        return true
    }
}
