package me.laumss.docucraft.convert

import me.laumss.docucraft.BuildConfig
import me.laumss.docucraft.common.AppLog
import java.util.concurrent.CancellationException

/** Keep document paths, chapter titles, translated text and raw exception messages out of logcat. */
internal object PreviewLog {
    const val TAG = "DocuCraftPreview"

    inline fun debug(message: () -> String) {
        if (BuildConfig.DEBUG) AppLog.d(TAG, message())
    }

    inline fun warn(message: () -> String) {
        if (BuildConfig.DEBUG) AppLog.w(TAG, message())
    }

    inline fun failure(error: Throwable, message: () -> String) {
        if (!BuildConfig.DEBUG) return
        if (error is CancellationException) debug { "${message()} cancelled" }
        else warn { "${message()} error=${error.javaClass.simpleName} at=${error.stackTrace.firstOrNull()}" }
    }

    fun position(at: PreviewPosition): String {
        val page = if (at.page == PreviewPosition.LAST_PAGE) "last" else (at.page + 1).toString()
        return "unit=${at.unit + 1} page=$page"
    }
}
