package me.laumss.docucraft.print

import android.os.Handler
import android.os.Looper
import java.io.DataOutputStream
import java.io.File
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.DocConverter

/**
 * Publishes a copy of an existing PDF with Supernote strokes stored as standard
 * editable PDF annotations. HCAN v3 carries original centerlines (when
 * available), native filled contours, and PDF-space highlights/underlines.
 * The binary packet keeps large handwriting sets away from JNI arrays/JSON.
 */
object PdfAnnotationExporter {
    data class Stroke(
        val penType: Int,
        val rgb: Int,
        val thicknessPx: Float,
        val uuid: String,
        val segments: List<FloatArray>, // x0,y0,x1,y1,... in page-pixel coordinates
        val contours: List<FloatArray>, // native filled outlines in page-pixel coordinates
    )

    data class Page(
        val pageIndex: Int,
        val pixelWidth: Int,
        val pixelHeight: Int,
        val strokes: List<Stroke>,
    )

    private const val COPY_BUFFER_SIZE = 1024 * 1024
    private val main = Handler(Looper.getMainLooper())

    fun export(
        inputPdf: String,
        outputPdf: String,
        workDir: File,
        pages: List<Page>,
        author: String = "Hardcopy",
        markerOpacity: Float = 0.38f,
        inkMap: IntArray? = null,
        onDone: (Boolean, String?) -> Unit,
    ) {
        Thread {
            PluginIdentity.claim()
            var stagedInput: File? = null
            var stagedOutput: File? = null
            var packet: File? = null
            try {
                workDir.mkdirs()
                val input = File(inputPdf)
                require(input.isFile) { "PDF 文件不存在" }

                stagedInput = File.createTempFile("hardcopy-annot-input-", ".pdf", workDir)
                input.inputStream().use { src ->
                    stagedInput.outputStream().use { dst -> src.copyTo(dst, COPY_BUFFER_SIZE) }
                }
                stagedOutput = File.createTempFile("hardcopy-annot-output-", ".pdf", workDir)
                stagedOutput.delete()
                packet = File.createTempFile("hardcopy-annotations-", ".hcan", workDir)
                val textMarks = SupernoteTextMarks.read(File("$inputPdf.mark"))
                AppLog.i("PdfAnnotationExporter", "text marks=${textMarks.marks.size} ink pages=${pages.size}")
                writePacket(packet, pages, textMarks)

                if (!DocConverter.nativeAvailable()) {
                    main.post { onDone(false, "DocuCraft PDF core 未加载") }
                    return@Thread
                }
                val code = nativeExportAnnotations(
                    stagedInput.absolutePath,
                    stagedOutput.absolutePath,
                    packet.absolutePath,
                    author,
                    markerOpacity.coerceIn(0.05f, 1f),
                    inkMap?.getOrElse(0) { 0 } ?: 0,
                    inkMap?.getOrElse(1) { 0 } ?: 0,
                    inkMap?.getOrElse(2) { 0 } ?: 0,
                )
                if (code != 0) {
                    main.post { onDone(false, "PDF 批注导出 core error $code") }
                    return@Thread
                }
                require(stagedOutput.isFile && stagedOutput.length() > 0L) {
                    Strings.t("ann_result_empty")
                }

                Dirs.publish(File(outputPdf)) { output ->
                    stagedOutput.copyTo(output)
                }
                main.post { onDone(true, null) }
            } catch (t: Throwable) {
                AppLog.e("PdfAnnotationExporter", "export failed", t)
                main.post { onDone(false, t.message ?: Strings.t("ann_export_failed_short")) }
            } finally {
                try { stagedInput?.delete() } catch (error: Throwable) { AppLog.d("PdfAnnotationExporter", "Optional operation failed", error) }
                try { stagedOutput?.delete() } catch (error: Throwable) { AppLog.d("PdfAnnotationExporter", "Optional operation failed", error) }
                try { packet?.delete() } catch (error: Throwable) { AppLog.d("PdfAnnotationExporter", "Optional operation failed", error) }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Big-endian HCAN v3 adds PDF-space text markup after the existing ink records. */
    private fun writePacket(file: File, pages: List<Page>) {
        writePacket(file, pages, SupernoteTextMarks.Snapshot(false, emptyList()))
    }

    private fun writePacket(file: File, pages: List<Page>, textMarks: SupernoteTextMarks.Snapshot) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.write(byteArrayOf('H'.code.toByte(), 'C'.code.toByte(), 'A'.code.toByte(), 'N'.code.toByte()))
            out.writeInt(3)
            out.writeInt(pages.size)
            pages.forEach { page ->
                out.writeInt(page.pageIndex)
                out.writeInt(page.pixelWidth)
                out.writeInt(page.pixelHeight)
                out.writeInt(page.strokes.size)
                page.strokes.forEach { stroke ->
                    out.writeInt(stroke.penType)
                    out.writeInt(stroke.rgb and 0x00FFFFFF)
                    out.writeFloat(stroke.thicknessPx.coerceAtLeast(0.25f))
                    val uuid = stroke.uuid.toByteArray(Charsets.UTF_8)
                    out.writeInt(uuid.size)
                    out.write(uuid)
                    val segments = stroke.segments.filter { it.size >= 2 && it.size % 2 == 0 }
                    out.writeInt(segments.size)
                    segments.forEach { segment ->
                        out.writeInt(segment.size / 2)
                        var i = 0
                        while (i + 1 < segment.size) {
                            out.writeFloat(segment[i])
                            out.writeFloat(segment[i + 1])
                            i += 2
                        }
                    }
                    val contours = stroke.contours.filter {
                        it.size >= 2 && it.size % 2 == 0 && it.all(Float::isFinite)
                    }
                    out.writeInt(contours.size)
                    contours.forEach { contour ->
                        out.writeInt(contour.size / 2)
                        var i = 0
                        while (i + 1 < contour.size) {
                            out.writeFloat(contour[i])
                            out.writeFloat(contour[i + 1])
                            i += 2
                        }
                    }
                }
            }
            out.writeInt(if (textMarks.present) 1 else 0)
            out.writeInt(textMarks.marks.size)
            fun string(value: String) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                out.writeInt(bytes.size)
                out.write(bytes)
            }
            textMarks.marks.forEach { mark ->
                out.writeInt(mark.page)
                out.writeInt(mark.type)
                out.writeInt(mark.rgb)
                out.writeFloat(mark.opacity)
                string(mark.id)
                string(mark.contents)
                out.writeInt(mark.rects.size)
                mark.rects.forEach { rect ->
                    out.writeFloat(rect.x0); out.writeFloat(rect.y0)
                    out.writeFloat(rect.x1); out.writeFloat(rect.y1)
                }
            }
        }
    }

    private external fun nativeExportAnnotations(
        input: String,
        output: String,
        packet: String,
        author: String,
        markerOpacity: Float,
        map0: Int,
        map1: Int,
        map2: Int,
    ): Int
}
