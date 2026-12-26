package me.laumss.docucraft.host

/** Never infer stacking from a layer ID. The host can reorder even the main layer. */
internal class NoteLayers private constructor(
    val templateVisible: Boolean,
    private val bottomToTop: List<Int>,
) {
    fun visibleElements(elements: List<Element>): List<Element> {
        val byLayer = elements.groupBy { it.layerNum }
        return bottomToTop.flatMap { byLayer[it].orEmpty() }
    }

    companion object {
        fun read(raw: Any?): NoteLayers {
            val layers = (raw as? List<*>)?.filterNotNull().orEmpty()
            check(layers.isNotEmpty()) { "getLayers returned no layers" }
            fun id(layer: Any) = (HostProperties.get(layer, "layerId") as Number).toInt()
            fun visible(layer: Any) = HostProperties.get(layer, "visible") as Boolean
            val background = layers.firstOrNull { id(it) == -1 }
            val content = layers.filter { id(it) >= 0 }
            // sortLayers specifies top first. Native move flags also identify hosts
            // that return the reverse order. Check before dropping hidden layers.
            val first = content.firstOrNull()
            val bottomFirst = first != null && HostProperties.get(first, "allowUp") == true &&
                HostProperties.get(first, "allowDown") == false
            val ordered = if (bottomFirst) content else content.asReversed()
            return NoteLayers(
                background == null || visible(background),
                ordered.filter(::visible).map(::id),
            )
        }
    }
}

internal fun SupernoteSdkBridge.loadNoteLayers(
    path: String,
    page: Int,
    callback: (NoteLayers?, String?) -> Unit,
) {
    if (!path.endsWith(".note", true)) {
        callback(null, null)
        return
    }
    callHost("getLayers", listOf(path, page)) { raw, error ->
        // Do not print potentially hidden ink when visibility cannot be read.
        val layers = try {
            NoteLayers.read(raw)
        } catch (failure: Exception) {
            callback(null, error ?: messageOf(failure))
            return@callHost
        }
        callback(layers, null)
    }
}
