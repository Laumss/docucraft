package me.laumss.docucraft.convert

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import me.laumss.docucraft.common.*
import me.laumss.docucraft.companion.CompanionClient
import me.laumss.docucraft.grid.ArchiveSource
import me.laumss.docucraft.grid.PageImages
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.translate.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException

/** Recognition consent belongs to this selection only. New paths start with fresh flags. */
internal class ConversionItem(
    paths: List<String>,
    val mode: Mode,
    val scope: Scope = Scope.Whole,
    val ocr: Boolean = false,
    val ignoreText: Boolean = false,
) {
    val paths = paths.toList()
    val pdfSource get() = Modes.ext(paths.first()) == "pdf"

    fun options(settings: AppSettings, device: Pair<Int, Int>? = null) =
        settings.options(mode, device, pdfSource).apply {
            if (pdfSource) {
                put("pdfOcr", ocr)
                put("pdfIgnoreText", ignoreText)
            }
        }

    val source get() = File(paths.first())
    val localOnly get() = mode in listOf(Mode.BILINGUAL_PDF, Mode.BILINGUAL_TXT, Mode.IMAGE_PDF) ||
        Modes.ext(paths.first()) in Modes.images

    /**
     * [options] applies to this item. For right-to-left PDF comics, the core writes page labels so
     * Super Document shows reading order. CBZ can only use physical page numbers.
     */
    fun destination(export: File, options: org.json.JSONObject): File {
        val ext = when (mode) {
            Mode.COMIC -> if (options.optBoolean("reversePages", false)) "pdf" else "cbz"
            Mode.BILINGUAL_TXT -> "txt"
            else -> "pdf"
        }
        val stem = source.nameWithoutExtension
        if (mode == Mode.BILINGUAL_TXT) return Dirs.available(File(export,"$stem.bilingual.txt"))
        val date = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date())
        val suffix = when {
            mode == Mode.BILINGUAL_PDF -> ".bilingual"
            paths.size > 1 -> "_x${paths.size}"
            else -> ""
        }
        val clean = stem.replace(Regex("^(?:\\d{8}_)+"),"").ifBlank { "document" }
        return Dirs.available(File(source.parentFile ?: export,"${date}_$clean$suffix.$ext"))
    }
}

internal object ConversionBatch {
    data class PendingOutput(
        val file: File,
        val folderOnly: Boolean,
        val immediate: Boolean,
        val openPage: Int,
    )

    data class Outcome(
        val files: List<File>,
        val errors: List<String>,
        val cancelled: Boolean,
        val untranslated: Int = 0,
        val openImmediately: Boolean = false,
        val openPage: Int = -1,
        val emptyTranslation: Boolean = false,
    ) {
        fun pendingOutput(): PendingOutput? {
            val file = files.lastOrNull() ?: return null
            if (cancelled || errors.isNotEmpty()) return null
            val folderOnly = files.size > 1
            val immediate = openImmediately && !folderOnly
            return PendingOutput(file, folderOnly, immediate, if (immediate) openPage else -1)
        }
    }

    internal fun lastPageIndex(file: File): Int {
        val ext = file.extension.lowercase(Locale.ROOT)
        val count = when (ext) {
            "cbz", "zip" -> runCatching { ArchiveSource.countPages(file) }.getOrDefault(0)
            "pdf" -> PageImages.find(file)?.pageCount?.takeIf { it > 0 } ?: runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { it.pageCount }
                }
            }.getOrDefault(0)
            else -> 0
        }
        return if (count > 0) count - 1 else -1
    }

    fun <T> execute(items: List<T>, ticket: ConversionSession.Ticket, convert: (Int,T) -> File): Outcome {
        val files = mutableListOf<File>()
        val errors = mutableListOf<String>()
        for ((i,item) in items.withIndex()) {
            if (ticket.cancelled()) break
            try {
                val output = convert(i,item)
                if (output.isFile && output.length() > 0) files.add(output)
                else if (!ticket.cancelled()) error("Missing output")
            } catch (_: CancellationException) {
                return Outcome(files,errors,true)
            } catch (e: NoTranslationText) {
                errors.add(e.message.orEmpty())
                if (items.size == 1) return Outcome(files, errors, ticket.cancelled(), emptyTranslation = true)
            } catch (e: CompanionClient.Cancelled) {
                if (e.wholeBatch) return Outcome(files,errors,true)
                errors.add(e.message.orEmpty())
            } catch (e: Dirs.CleanupFailure) {
                // A cancellation must not hide an undeletable partial transfer.
                errors.add(e.message.orEmpty())
                return Outcome(files, errors, ticket.cancelled())
            } catch (e: Exception) {
                if (!ticket.cancelled()) errors.add(e.message ?: e.javaClass.simpleName)
            }
        }
        return Outcome(files,errors,ticket.cancelled())
    }

    /** Worker thread only. Progress and retry requests go back to the owning session. */
    fun run(ctx: Context, items: List<ConversionItem>, settings: AppSettings,
            ticket: ConversionSession.Ticket, remote: Boolean, device: Pair<Int,Int>, export: File,
            pages: File?, report: (Int,String,Int) -> Unit,
            retry: (Int,String,(Boolean) -> Unit) -> Unit): Outcome {
        require(items.isNotEmpty())
        val history = SourceHistory(ctx)
        var untranslated = 0
        val result = execute(items,ticket) { index,item ->
            val input = item.source
            val options = item.options(settings, device)
            val dest = item.destination(export, options)
            val progress = { stage: String, pct: Int -> report(index,stage,pct) }
            val sink = Progress { stage,pct -> progress(stage.toString(),pct) }
            val pc = remote && !item.localOnly
            if (!pc) {
                options.put("ocrCacheDir",Dirs.cache(ctx,"ocr").absolutePath)
                if (pages != null && settings.general.pageImages && dest.extension == "pdf") {
                    options.put("pageImageDir",pages.absolutePath)
                }
            }
            when {
                pc -> {
                    check(settings.general.enableCompanion)
                    val peer = CompanionClient.getBoundPeer(ctx) ?: error(Strings.t("bind_pc_first"))
                    if (items.size > 1) options.put("batchId",ticket.id)
                        .put("batchIndex",index).put("batchCount",items.size)
                    CompanionClient.submit(peer,input,dest,dest.extension,options,
                        DocConverter.remoteAssets(options),ticket.cancelled,progress)
                }
                item.mode == Mode.IMAGE_PDF -> {
                    val (w,h) = settings.pageSize(item.mode)
                    ImagePdfConverter.convert(item.paths,dest,w,h,ticket.cancelled)
                }
                item.mode == Mode.COMIC && Modes.ext(input.name) in Modes.images -> {
                    ComicImagePack.use(item.paths,ticket.cancelled) { archive ->
                        DocConverter.convert(archive,dest,options,ticket,sink)
                    }
                }
                item.mode == Mode.BILINGUAL_TXT || item.mode == Mode.BILINGUAL_PDF -> {
                    val target = settings.translate.target.ifBlank { TranslatePrompt.defaultTarget(Strings.isZh) }
                    untranslated += BilingualJob(ctx,ticket,target,progress,retry)
                        .run(input,dest,options,item.scope,item.mode == Mode.BILINGUAL_TXT)
                }
                else -> DocConverter.convert(input,dest,options,ticket,sink)
            }
            runCatching { history.record(dest,item.paths,item.mode) }
                .onFailure { AppLog.w("Conversion","Cannot record source",it) }
            dest
        }
        val singleReversed = items.size == 1 && result.files.size == 1 &&
            !result.cancelled && result.errors.isEmpty() &&
            items.first().options(settings, device).optBoolean("reversePages", false)
        val openPage = if (singleReversed) lastPageIndex(result.files.first()) else -1
        return result.copy(
            untranslated = untranslated,
            openImmediately = singleReversed,
            openPage = openPage,
        )
    }
}
