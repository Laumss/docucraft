package me.laumss.docucraft.convert

import android.graphics.Bitmap
import java.io.File
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Files
import java.util.concurrent.CancellationException
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.grid.PageImages
import org.json.JSONObject

fun interface Progress { fun on(stage: Int, percent: Int) }

object DocConverter {
    private external fun nativeConvert(input: String, output: String, options: String, job: String, sink: Progress?): Int
    private external fun nativeExtract(input: String, output: String, options: String, job: String, sink: Progress?): Int
    private external fun nativeDetectMode(input: String, job: String): Int
    external fun nativeMobiCover(path: String): ByteArray?
    external fun nativeCancel(job: String)
    external fun nativeVersion(): String
    external fun pdfTextBoxes(path: String, page: Int): FloatArray
    external fun nativePreviewText(optionsJson: String, locale: String, bitmap: Bitmap): Int
    external fun nativePreviewPdfTone(optionsJson: String, bitmap: Bitmap): Int
    external fun nativePreviewComic(optionsJson: String, pageIndex: Int, bitmap: Bitmap): Int
    /** The document preview's locator units as JSON, or {"error":code}. */
    external fun nativePreviewOutline(input: String, options: String, job: String): String
    /** Renders page [page] of [unit] into [bitmap]: the unit's page count, or -status. */
    external fun nativePreviewPage(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray): Int
    external fun nativePreviewRelease()

    private val loaded by lazy { runCatching { System.loadLibrary("docucraft_jni") }.isSuccess }
    fun nativeAvailable() = loaded
    fun sourceIdentity(file: File) = "${file.absolutePath}|${file.lastModified()}|${file.length()}"
    const val INK_ERR_INVALID_OPTIONS = 7
    const val INK_ERR_DRM_PROTECTED = 9
    fun checkCode(code: Int) {
        when (code) {
            0 -> return
            8 -> throw CancellationException("cancelled")
            INK_ERR_DRM_PROTECTED -> error(Strings.t("protected_book"))
            else -> error(Strings.t("core_error", code))
        }
    }

    fun detectComic(path: String, ticket: ConversionSession.Ticket = ConversionSession.Ticket()): Boolean {
        val mode = ticket.native { nativeDetectMode(path, it) }
        if (mode < 0) checkCode(-mode)
        return mode == 1
    }

    /** Only retry inaccessible public inputs. Keep the source identity for OCR across staging paths. */
    private fun process(input: File, target: File, options: JSONObject, ticket: ConversionSession.Ticket,
                        extracting: Boolean, sink: Progress?) {
        val json = JSONObject(options.toString()).put("sourceIdentity", sourceIdentity(input)).toString()
        fun run(file: File) = ticket.native { id ->
            if (extracting) nativeExtract(file.path, target.path, json, id, sink)
            else nativeConvert(file.path, target.path, json, id, sink)
        }
        val code = run(input)
        if (code != 1 || input.name.endsWith(".bilingual.json")) return checkCode(code)
        val stage = File.createTempFile("input-", ".${input.extension}", Dirs.work.apply { mkdirs() })
        try {
            input.inputStream().use { src -> stage.outputStream().use { Dirs.copy(src, it, ticket.cancelled) } }
            checkCode(run(stage))
        } finally { stage.delete() }
    }

    fun convert(input: File, dest: File, options: JSONObject, ticket: ConversionSession.Ticket,
                sink: Progress? = null) = publish(dest, options, ticket.cancelled) { stage, scoped ->
        process(input, stage, scoped, ticket, false, sink)
    }

    /** The core finishes its page dump before the cancellable copy to shared storage. */
    internal fun publish(
        dest: File, options: JSONObject, cancelled: () -> Boolean,
        render: (File, JSONObject) -> Unit,
    ) {
        Dirs.checkActive(cancelled)
        val root = options.optString("pageImageDir").takeIf(String::isNotBlank)?.let(::File)
        if (root == null) {
            Dirs.publish(dest, cancelled) { render(it, options) }
            return
        }
        val stage = try {
            PageImages.beginStage(root, dest.nameWithoutExtension)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: InvalidPathException) {
            null
        }
        if (stage == null) {
            // Page images are optional. Never let the core write to the original, unstaged path.
            val scoped = JSONObject(options.toString()).apply { remove("pageImageDir") }
            Dirs.publish(dest, cancelled) { render(it, scoped) }
            return
        }
        try {
            val scoped = JSONObject(options.toString()).put("pageImageDir", stage.absolutePath)
            Dirs.publish(dest, cancelled) { render(it, scoped) }
            // The PDF is delivered. An optional cache failure must not mark it as failed or delete it.
            for (folder in stage.listFiles().orEmpty()) {
                val manifest = File(folder, "manifest.json")
                if (!manifest.isFile) continue
                runCatching {
                    val info = JSONObject(manifest.readText())
                    if (info.optString("status") == "complete" && info.optInt("sheetCount") > 0) {
                        manifest.writeText(info.put("pdf", dest.absolutePath).toString())
                        Files.move(folder.toPath(), File(root, folder.name).toPath())
                    }
                }.onFailure { AppLog.w("PageImages", "Could not publish page images", it) }
            }
        } finally {
            PageImages.endStage(stage)
        }
    }

    fun extract(input: File, dir: File, options: JSONObject, ticket: ConversionSession.Ticket,
                sink: Progress? = null) = process(input, dir, options, ticket, true, sink)

    fun remoteAssets(options: JSONObject): Map<String, File> {
        val slots = mapOf("font" to "fontPath", "fontSans" to "fontPathSans", "fontKai" to "fontPathKai",
            "fontFallback" to "fontPathFallback", "background" to "backgroundPath")
        return slots.mapValues { File(options.optString(it.value)) }.filterValues { it.isFile && it.length() > 0 }
    }
}
