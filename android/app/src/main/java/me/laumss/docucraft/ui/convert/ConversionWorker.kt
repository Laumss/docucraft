package me.laumss.docucraft.ui.convert

import android.os.Handler
import java.io.File
import java.util.concurrent.Executors
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.common.Strings.t
import me.laumss.docucraft.convert.ConversionBatch
import me.laumss.docucraft.convert.ConversionItem
import me.laumss.docucraft.convert.ConversionSession
import me.laumss.docucraft.grid.PageGridCache
import me.laumss.docucraft.grid.PageImages
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.settings.AppSettings

/** Cleanup precedes rendering on the same worker, including batches with page saving disabled. */
internal class ConversionWorker(private val module: PanelSurfaceHost, private val handler: Handler) {
    private val worker = Executors.newSingleThreadExecutor { work ->
        Thread({ PluginIdentity.claim(); work.run() }, "DocuCraft-convert").apply { isDaemon = true }
    }

    fun start(
        batch: List<ConversionItem>, options: AppSettings, ticket: ConversionSession.Ticket,
        remote: Boolean, dimensions: Pair<Int, Int>,
        report: (String) -> Unit,
        retry: (Int, String, (Boolean) -> Unit) -> Unit,
        done: (ConversionBatch.Outcome) -> Unit,
    ) {
        val usePc = options.general.enableCompanion && remote && batch.any { !it.localOnly }
        val ctx = module.reactApplicationContext
        fun failed(reason: String) {
            done(ConversionBatch.Outcome(emptyList(), listOf(reason), ticket.cancelled()))
        }
        fun submit() = module.hasDeletePermission { cleanupAllowed ->
            if (worker.isShutdown || ticket.cancelled()) { failed(t("cancelled_doc")); return@hasDeletePermission }
            worker.execute {
                val result = runCatching {
                    if (cleanupAllowed && !ticket.cancelled()) {
                        runCatching { PageImages.cleanupFailed(PageImages.rootDir(ctx)) }
                            .onSuccess { ids ->
                                if (ids.isNotEmpty()) handler.post {
                                    ids.forEach(PageGridCache::forget)
                                    module.onPageImagesDeleted()
                                }
                            }.onFailure { AppLog.w("PageImages", "Cleanup before conversion failed", it) }
                    }
                    val pages = if (options.general.pageImages) PageImages.rootDir(ctx) else null
                    ConversionBatch.run(
                        ctx, batch, options, ticket, usePc, dimensions, File(PanelSurfaceHost.OUT_DIR), pages,
                        { pos, stage, pct ->
                            val prefix = if (batch.size > 1) "${pos + 1}/${batch.size}  " else ""
                            handler.post { report(prefix + t(stageKey(stage)) + "  $pct%") }
                        },
                        { count, reason, answer -> handler.post { retry(count, reason, answer) } },
                    )
                }.getOrElse { ConversionBatch.Outcome(emptyList(), listOf(it.message ?: t("unknown_error")), ticket.cancelled()) }
                handler.post { done(result) }
            }
        }
        module.ensureDocumentFilePermissions { granted ->
            if (!granted) failed(t("need_rw_perm"))
            else if (usePc) module.ensureInternetPermission {
                if (!it) failed(t("perm_internet")) else submit()
            } else submit()
        }
    }

    private fun stageKey(stage: String) = when (stage) {
        "0", "parse" -> "stage_parse"; "1", "layout" -> "stage_layout"; "2", "render" -> "stage_render"
        "3", "package" -> "stage_pack"; "4", "done" -> "stage_done"; "5", "ocr" -> "stage_ocr"
        "download" -> "prog_download"; "translate" -> "mode_bilingual"; else -> "prog_upload"
    }

    fun shutdown() = worker.shutdown()
}
