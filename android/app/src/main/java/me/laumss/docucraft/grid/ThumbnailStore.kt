package me.laumss.docucraft.grid

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.Strings

/**
 * Persistent picker thumbnails stored below the plugin's private directory:
 * grayscale JPEG, one file per page and width (the grid asks for its cell width,
 * the long-press zoom for [PrintSession.THUMBNAIL_TARGET_WIDTH]).
 */
class ThumbnailStore(pluginDir: String) {
    companion object {
        private const val CACHE_VERSION = "thumb_v2"
        private val MAX_AGE_MS = TimeUnit.DAYS.toMillis(4)
    }

    private val root = File(pluginDir, "${Dirs.OWN_DIR}/$CACHE_VERSION")

    init {
        root.mkdirs()
    }

    fun pageFile(path: String, page: Int, annotations: Boolean, width: Int): File {
        val source = File(path)
        val mark = File("$path.mark")
        val sidecar = if (annotations) "|${mark.lastModified()}|${mark.length()}" else ""
        val identity = "$path|${source.lastModified()}|${source.length()}$sidecar"
        val documentDir = File(root, digest(identity))
        documentDir.mkdirs()
        val suffix = if (annotations) "ann" else "base"
        return File(documentDir, "p${page + 1}_${suffix}_w$width.jpg")
    }

    /** Call after a newly rendered or edited thumbnail has been committed. */
    fun markCreated(file: File) {
        val now = System.currentTimeMillis()
        file.setLastModified(now)
        file.parentFile?.setLastModified(now)
    }

    /**
     * Future thumbnail editors hand in their edited image; it is re-encoded at
     * [width] and every other cached width of that page is dropped.
     */
    fun replace(path: String, page: Int, annotations: Boolean, width: Int, editedPng: File): File {
        val target = pageFile(path, page, annotations, width)
        val prefix = "p${page + 1}_${if (annotations) "ann" else "base"}_w"
        runCatching { ThumbnailCodec.transcode(editedPng.absolutePath, target, width) }
            .getOrElse { throw IllegalStateException(Strings.t("thumb_save_failed"), it) }
        target.parentFile?.listFiles()?.forEach {
            if (it.name.startsWith(prefix) && it != target) it.delete()
        }
        markCreated(target)
        return target
    }

    fun cleanupExpired(now: Long = System.currentTimeMillis()) = synchronized(ThumbnailCodec::class.java) {
        // Older cache versions (thumb_v1: 720px PNG, full-size for .note) are dropped whole.
        root.parentFile?.listFiles()?.forEach {
            if (it.isDirectory && it.name.startsWith("thumb_v") && it.name != CACHE_VERSION) {
                it.deleteRecursively()
            }
        }
        root.listFiles()?.filter { it.isDirectory }?.forEach { documentDir ->
            val newest = documentDir.listFiles()?.maxOfOrNull { it.lastModified() }
                ?: documentDir.lastModified()
            if (now - newest >= MAX_AGE_MS) documentDir.deleteRecursively()
        }
    }

    private fun digest(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.take(12).joinToString("") { "%02x".format(it) }
    }
}
