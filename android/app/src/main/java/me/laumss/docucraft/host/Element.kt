package me.laumss.docucraft.host

import java.util.concurrent.ConcurrentHashMap

/**
 * The host owns these classes and may expose either fields or bean getters.
 * Cache accessors by runtime class, without retaining any individual host object.
 */
internal object HostProperties {
    private val access = ConcurrentHashMap<Class<*>, ConcurrentHashMap<String, (Any) -> Any?>>()

    fun get(target: Any, key: String): Any? {
        val type = target.javaClass
        return access.computeIfAbsent(type) { ConcurrentHashMap() }
            .computeIfAbsent(key) { lookup(type, it) }.invoke(target)
    }

    private fun lookup(type: Class<*>, key: String): (Any) -> Any? {
        val title = key.replaceFirstChar { it.uppercaseChar() }
        val names = if (key == "uuid") listOf("getUUID", "getUuid", "uuid")
            else listOf("get$title", "is$title", key)
        type.methods.firstOrNull { it.name in names && it.parameterCount == 0 }?.let { method ->
            method.isAccessible = true
            return { method.invoke(it) }
        }
        var parent: Class<*>? = type
        while (parent != null) {
            parent.declaredFields.firstOrNull { it.name == key || it.name == "is$title" || (key == "uuid" && it.name == "UUID") }?.let { field ->
                field.isAccessible = true
                return { field.get(it) }
            }
            parent = parent.superclass
        }
        return { null }
    }
}

internal class HostResponse(raw: Any) {
    val isSuccess = HostProperties.get(raw, "success") == true
    val result = HostProperties.get(raw, "result")
    val message = HostProperties.get(raw, "error")?.let { error ->
        HostProperties.get(error, "message")?.toString() ?: error.toString()
    }
}

private fun Any.value(name: String) = HostProperties.get(this, name)
private fun Any.int(name: String, default: Int = 0) = (value(name) as? Number)?.toInt() ?: default
private fun Any.real(name: String) = (value(name) as? Number)?.toFloat() ?: 0f
private fun Any.flag(name: String) = when (val v = value(name)) {
    is Boolean -> v
    is Number -> v.toInt() != 0
    else -> false
}
private fun Any?.values(): List<*>? = when (this) {
    is List<*> -> this
    is Array<*> -> asList()
    else -> null
}
private fun Any?.floats(): FloatArray? = when (this) {
    is FloatArray -> this
    is IntArray -> FloatArray(size) { this[it].toFloat() }
    is ShortArray -> FloatArray(size) { this[it].toFloat() }
    else -> values()?.map { (it as Number).toFloat() }?.toFloatArray()
}

/** Read-only page view. Host arrays remain valid only until ElementCacheRelease. */
class Element internal constructor(internal val raw: Any) {
    companion object {
        const val TRAIL_TYPE_STROKE = "TRAIL_TYPE_STROKE"
        const val TRAIL_TYPE_GEO = "TRAIL_TYPE_GEO"
        const val TRAIL_TYPE_FIVE_STAR = "TRAIL_TYPE_FIVE_STAR"
        const val TRAIL_TYPE_LINK = "TRAIL_TYPE_LINK"
        const val TRAIL_TYPE_TILE = "TRAIL_TYPE_TILE"
        const val TRAIL_TYPE_TEXT = "TRAIL_TYPE_TEXT"
        const val TRAIL_TYPE_TEXT_DIGEST_QUOTE = "TRAIL_TYPE_TEXT_DIGEST_QUOTE"
        const val TRAIL_TYPE_TEXT_DIGEST_CREATE = "TRAIL_TYPE_TEXT_DIGEST_CREATE"
        const val TRAIL_TYPE_PICTURE = "TRAIL_TYPE_PICTURE"

        private val types = ConcurrentHashMap<Class<*>, Map<Any, String>>()
        private fun kind(raw: Any): String {
            val value = checkNotNull(raw.value("type")) { "Host Element.type missing" }
            val constants = types.computeIfAbsent(raw.javaClass) { type ->
                type.fields.filter {
                    it.name.startsWith("TRAIL_TYPE_") && java.lang.reflect.Modifier.isStatic(it.modifiers)
                }.associate { it.get(null) to it.name }
            }
            return constants[value] ?: value.toString()
        }
    }

    val type = kind(raw)
    val layerNum = raw.int("layerNum")
    val uuid = raw.value("uuid")?.toString()
    val thickness get() = raw.int("thickness")
    val trailNumInPage get() = raw.int("trailNumInPage", -1)
    val trailNum get() = raw.int("trailNum", -1)
    val redrawWidth get() = raw.int("redrawWidth")
    val redrawHeight get() = raw.int("redrawHeight")
    val contoursSrc by lazy { raw.value("contoursSrc").values()?.mapNotNull { it.floats() } }
    val stroke by lazy { raw.value("stroke")?.let(::Stroke) }
    val title by lazy { raw.value("title")?.let(::Title) }
    val fiveStar by lazy { raw.value("fiveStar")?.let(::Stroke) }
    val geometry by lazy { raw.value("geometry")?.let(::Geometry) }
    val link by lazy { raw.value("link")?.let(::Link) }
    val picture by lazy { raw.value("picture")?.let(::Picture) }
    val textBox by lazy { raw.value("textBox")?.let(::TextBox) }

    class Stroke(raw: Any) {
        val points = raw.value("points").floats()
        val flagDraw = when (val v = raw.value("flagDraw")) {
            is BooleanArray -> v
            is ByteArray -> BooleanArray(v.size) { v[it].toInt() != 0 }
            else -> v.values()?.map { it != false }?.toBooleanArray()
        }
        val penColor = raw.int("penColor")
        val penType = raw.int("penType", 10)
    }

    class Point(raw: Any) {
        val x = raw.real("x")
        val y = raw.real("y")
    }

    class Box(raw: Any) {
        val left = raw.real("left")
        val right = raw.real("right")
        val top = raw.real("top")
        val bottom = raw.real("bottom")
    }

    class Geometry(raw: Any) {
        val type = raw.value("type")?.toString()
        val penColor = raw.int("penColor")
        val penType = raw.int("penType", 10)
        val penWidth = raw.int("penWidth")
        val ellipseAngle = raw.real("ellipseAngle")
        val ellipseMajorAxisRadius = raw.real("ellipseMajorAxisRadius")
        val ellipseMinorAxisRadius = raw.real("ellipseMinorAxisRadius")
        val ellipseCenterPoint = raw.value("ellipseCenterPoint")?.let(::Point)
        val points = raw.value("points").values()?.filterNotNull()?.map(::Point)
    }

    class Picture(raw: Any) {
        val rect = raw.value("rect")?.let(::Box)
        val picturePath = raw.value("picturePath") as? String
    }

    open class Region(raw: Any) {
        val x = raw.real("x")
        val y = raw.real("y")
        val width = raw.real("width")
        val height = raw.real("height")
        val style = raw.int("style")
    }

    class Title(raw: Any) : Region(raw) {
        val controlTrailNums = when (val numbers = raw.value("controlTrailNums")) {
            is IntArray -> numbers.asList()
            else -> numbers.values()?.map { (it as Number).toInt() }
        }
    }

    class Link(raw: Any) : Region(raw) {
        val category = raw.int("category")
        val linkType = raw.int("linkType")
        val destFilePath = raw.value("destFilePath") as? String
        val destPageNum = raw.int("destPageNum")
        val fontPath = raw.value("fontPath") as? String
        val fontSize = raw.real("fontSize")
        val showText = raw.value("showText")?.toString().orEmpty()
        val fullText = raw.value("fullText")?.toString()
        val bold = raw.flag("bold")
        val italic = raw.flag("italic")
    }

    class TextBox(raw: Any) {
        val textContentFull = raw.value("textContentFull")?.toString()
        val textRect = raw.value("textRect")?.let(::Box)
        val textFrameStyle = raw.int("textFrameStyle")
        val textFrameWidth = raw.int("textFrameWidth")
        val textFrameFillColor = raw.int("textFrameFillColor")
        val textFrameStrokeColor = raw.int("textFrameStrokeColor")
        val textColor = raw.int("textColor")
        val fontSize = raw.real("fontSize")
        val fontPath = raw.value("fontPath") as? String
        val textAlign = raw.int("textAlign")
        val textBold = raw.flag("textBold")
        val textItalics = raw.flag("textItalics")
        val letterSpacing = raw.real("letterSpacing")
        val lineSpacingMultiplier = raw.real("lineSpacingMultiplier")
        val lineSpacingExtra = raw.real("lineSpacingExtra")
    }
}
