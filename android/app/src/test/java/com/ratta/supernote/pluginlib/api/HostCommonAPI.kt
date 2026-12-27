package com.ratta.supernote.pluginlib.api

import android.graphics.Bitmap
import android.util.SizeF
import java.io.File
import com.ratta.supernote.pluginlib.callback.RequestHostCallback

@Suppress("UNUSED_PARAMETER")
class HostCommonAPI {
    companion object {
        @JvmStatic fun getInstance() = HostCommonAPI()
    }

    class Response(val result: Any?, val error: String? = null) {
        val success = error == null
    }

    class App {
        var index = Response(emptyList<Int>())
        var size = Response(null, "not allowed to use this API")
        var current = Response("active.note")
        val requests = mutableListOf<Pair<String, Int>>()
        val reads = mutableListOf<String>()
        var decode: (String) -> List<*>? = { emptyList<Any>() }
        var sizeCalls = 0
        var sizePath: String? = null
        var holdNext = false
        var held: RequestHostCallback? = null
        var imageError: String? = null
        var sentinel = false

        fun readElementFromFile(path: String): List<*>? {
            reads.add(path)
            return decode(path)
        }
    }

    fun getElements(app: App, page: Int, path: String, callback: RequestHostCallback) {
        app.requests.add(path to page)
        if (app.holdNext) {
            app.holdNext = false
            app.held = callback
            return
        }
        callback.onResponse(Response(if (app.sentinel) "" else "temp-${app.requests.size}"))
    }

    fun getMarkPages(app: App, path: String, callback: RequestHostCallback) = callback.onResponse(app.index)

    fun getPageSize(app: App, path: String, page: Int, callback: RequestHostCallback) {
        app.sizeCalls++
        app.sizePath = path
        callback.onResponse(app.size)
    }

    fun generateCurrentDocImage(app: App, page: Int, path: String, size: SizeF, type: Int, callback: RequestHostCallback) {
        app.imageError?.let { return callback.onResponse(Response(null, it)) }
        val bitmap = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        File(path).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        callback.onResponse(Response(true))
    }

    fun getCurrentFilePath(app: App, callback: RequestHostCallback) = callback.onResponse(app.current)
}
