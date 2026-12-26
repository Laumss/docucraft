package me.laumss.docucraft.host

import me.laumss.docucraft.common.Strings

object ElementFileResponse {
    // The host file belongs to the binder callback. Decode before returning to RN.
    fun read(pluginApp: Any, result: Any?): List<Element> {
        if (result == "") return emptyList()
        val path = result as? String ?: error(Strings.t("element_path_empty"))
        val list = pluginApp.javaClass.getMethod("readElementFromFile", String::class.java)
            .invoke(pluginApp, path) as? List<*> ?: error(Strings.t("elements_deser_empty"))
        val elements = ArrayList<Element>(list.size)
        try {
            list.forEach { elements += Element(it ?: error(Strings.t("elements_deser_empty"))) }
            return elements
        } catch (error: Throwable) {
            runCatching { ElementCacheRelease.releaseRaw(pluginApp, list) }.onFailure(error::addSuppressed)
            throw error
        }
    }
}

object ElementCacheRelease {
    /** Release UUID bookkeeping before recycling buffers, even for an already evicted page. */
    fun release(pluginApp: Any, elements: List<Element>) = releaseRaw(pluginApp, elements)

    // A malformed record can fail during construction. The host still owns the entire list.
    internal fun releaseRaw(pluginApp: Any, elements: List<*>) {
        var failure: Throwable? = null
        fun attempt(action: () -> Unit) {
            try {
                action()
            } catch (error: Throwable) {
                if (failure == null) failure = error else failure?.addSuppressed(error)
            }
        }
        val removers = pluginApp.javaClass.methods.filter { it.name == "removeTrail" && it.parameterCount == 1 }
        val byId = removers.firstOrNull { it.parameterTypes[0] == String::class.java }
        val byElement = removers.filter { it != byId && it.parameterTypes[0] != Any::class.java }
        for (value in elements) {
            val element = if (value is Element) value.raw else value ?: continue
            attempt {
                // Host memory accounting needs the intact arrays. A recycled trail counts as nearly empty.
                val remove = byElement.firstOrNull { it.parameterTypes[0].isInstance(element) }
                if (remove != null) {
                    remove.invoke(pluginApp, element)
                } else {
                    val uuid = if (value is Element) value.uuid else HostProperties.get(element, "uuid")?.toString()
                    if (!uuid.isNullOrBlank()) checkNotNull(byId) { "Missing removeTrail(String)" }.invoke(pluginApp, uuid)
                }
            }
            attempt { element.javaClass.getMethod("recycle").invoke(element) }
        }
        failure?.let { throw it }
    }
}
