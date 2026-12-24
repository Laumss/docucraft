package me.laumss.docucraft.convert

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import me.laumss.docucraft.common.Dirs

class ConversionSession {
    sealed class State {
        object Idle : State()
        object Running : State()
        object Cancelling : State()
        object Done : State()
        data class Error(val message: String) : State()
    }

    class Ticket internal constructor() {
        val id = UUID.randomUUID().toString()
        private val stopped = AtomicBoolean()
        val cancelled: () -> Boolean = stopped::get
        private var nativeId: String? = null

        @Synchronized internal fun stop() {
            if (stopped.compareAndSet(false, true)) nativeId?.let(DocConverter::nativeCancel)
        }

        fun native(run: (String) -> Int): Int {
            val key = synchronized(this) {
                Dirs.checkActive(cancelled)
                check(nativeId == null)
                UUID.randomUUID().toString().also { nativeId = it }
            }
            return try { run(key) } finally { synchronized(this) { nativeId = null } }
        }
    }

    @Volatile var state: State = State.Idle
        private set
    @Volatile private var current: Ticket? = null
    val isBusy get() = current != null
    fun owns(ticket: Ticket) = current === ticket

    @Synchronized fun start(): Ticket {
        check(!isBusy)
        state = State.Running
        return Ticket().also { current = it }
    }
    @Synchronized fun cancel() {
        val ticket = current ?: return
        state = State.Cancelling
        ticket.stop()
    }
    @Synchronized fun finish(ticket: Ticket, error: String? = null): Boolean {
        if (!owns(ticket)) return false
        state = when {
            ticket.cancelled() -> State.Idle
            error != null -> State.Error(error)
            else -> State.Done
        }
        current = null
        return true
    }
}

enum class Mode { REFLOW, BILINGUAL_PDF, BILINGUAL_TXT, PDF_RASTER, COMIC, IMAGE_PDF }

object Modes {
    val images = setOf("jpg", "jpeg", "png", "webp")
    val palm = setOf("mobi", "prc", "kf8", "azw3")
    val text = setOf("txt", "md", "markdown", "docx")
    val supported = text + images + palm + setOf("pdf", "epub", "cbz", "zip")
    fun ext(path: String) = path.substringAfterLast('.', "").lowercase()

    fun choices(path: String, translation: Boolean = false): List<Mode> {
        val ext = ext(path)
        if (translation) return if (ext in text || ext in palm || ext == "pdf" ||
            ext == "epub" && !EpubLayoutProbe.isFixedLayout(path)) {
            listOf(Mode.BILINGUAL_PDF, Mode.BILINGUAL_TXT)
        } else emptyList()
        return when (ext) {
            in images -> listOf(Mode.IMAGE_PDF, Mode.COMIC)
            "pdf" -> listOf(Mode.PDF_RASTER, Mode.REFLOW, Mode.COMIC)
            "epub", in palm -> listOf(Mode.REFLOW, Mode.COMIC)
            "zip", "cbz" -> listOf(Mode.COMIC)
            in text -> listOf(Mode.REFLOW)
            else -> emptyList()
        }
    }

    fun defaults(path: String, detect: (String) -> Boolean = { DocConverter.detectComic(it) }) =
        resolve(path, null, detect)

    fun resolve(path: String, manual: Mode?, detect: (String) -> Boolean = { DocConverter.detectComic(it) }): Mode {
        if (manual != null && manual in choices(path, manual == Mode.BILINGUAL_PDF || manual == Mode.BILINGUAL_TXT)) return manual
        return when (ext(path)) {
            in palm -> if (detect(path)) Mode.COMIC else Mode.REFLOW
            "epub" -> if (EpubLayoutProbe.isFixedLayout(path)) Mode.COMIC else Mode.REFLOW
            else -> choices(path).first()
        }
    }
}
