package me.laumss.docucraft.translate

import android.content.Context
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.convert.ConversionSession
import me.laumss.docucraft.convert.DocConverter
import me.laumss.docucraft.convert.Progress
import org.json.JSONObject
import java.io.File

/** Completed, read-only extractions. Index lookups must never queue behind chapter decoding.
 * Only formal jobs can promote a complete non-PDF preview to the conversion directory. */
internal object SourceCache {
    private const val MIB = 1024L * 1024
    private const val PREVIEW_BYTES = 96 * MIB
    private const val INDEX_BYTES = 8 * MIB
    private const val FORMAL_BYTES = 512 * MIB
    private val indexLock = Any()
    private val contentLock = Any()
    private val memoryLimit = minOf(12 * MIB, Runtime.getRuntime().maxMemory() / 16)
    private data class Entry(val source: BilingualSource, val weight: Long, val modified: Long, val size: Long)
    private val memory = LinkedHashMap<File, Entry>(16, .75f, true)

    private fun folder(root: File, input: File, options: JSONObject): File {
        val key = buildString {
            append("v3|").append(DocConverter.sourceIdentity(input))
            if (input.extension.equals("pdf", true)) {
                append('|').append(options.optBoolean("pdfOcr"))
                append('|').append(options.optBoolean("pdfIgnoreText"))
                append('|').append(options.optInt("pdfHeaderCutPercent"))
                append('|').append(options.optInt("pdfFooterCutPercent"))
                append('|').append(options.optInt("pdfPreviewSourcePage", -1))
            }
            if (options.optBoolean("epubIndexOnly")) append("|index")
            if (options.has("epubPreviewChapter")) append("|chapter|").append(options.getString("epubPreviewChapter"))
        }
        return File(root, "src-${digest(key)}")
    }

    private fun remember(source: BilingualSource) {
        val file = File(source.dir, "source.json")
        val size = file.length()
        // Conservative estimate for the JSON tree, chapter records and string storage.
        val weight = 4096L + size * 6 + source.blocks.length() * 512L + source.chapters.chapters.size * 384L
        if (weight > memoryLimit) return
        synchronized(memory) {
            memory[source.dir] = Entry(source, weight, file.lastModified(), size)
            var total = memory.values.sumOf { it.weight }
            val it = memory.values.iterator()
            while (total > memoryLimit && it.hasNext()) {
                total -= it.next().weight
                it.remove()
            }
        }
    }

    private fun read(dir: File): BilingualSource? {
        val file = File(dir, "source.json")
        if (!File(dir, "complete").isFile || !file.isFile) return null
        val hit = synchronized(memory) { memory[dir] }
        if (hit != null && hit.modified == file.lastModified() && hit.size == file.length())
            return hit.source.fresh(dir)
        return try {
            BilingualSource(dir, JSONObject(file.readText())).also(::remember)
        } catch (e: Exception) {
            AppLog.w("Bilingual", "Ignoring unreadable extraction ${dir.name}", e)
            null
        }
    }

    private fun discard(dir: File) {
        synchronized(memory) { memory.remove(dir) }
        if (dir.exists() && !dir.deleteRecursively()) AppLog.w("Bilingual", "Cannot remove ${dir.name}")
    }

    // Cache the measured size at completion so subsequent admissions don't stat every illustration.
    private fun bytes(dir: File) = File(dir, "complete").takeIf { it.isFile }?.readText()
        ?.substringAfter("bytes=", "")?.toLongOrNull()
        ?: dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun trim(root: File, limit: Long, active: File? = null) {
        var left = limit - (active?.let(::bytes) ?: 0L)
        val entries = root.listFiles().orEmpty().filter { it != active && it.name.startsWith("src-") && it.isDirectory }
        for (dir in entries.sortedByDescending { it.lastModified() }) {
            val size = bytes(dir)
            if (size > left || !File(dir, "complete").isFile) discard(dir) else left -= size
        }
    }

    fun releasePreview(root: File) {
        synchronized(contentLock) { trim(root, PREVIEW_BYTES) }
        synchronized(indexLock) { trim(File(root, "index"), INDEX_BYTES) }
    }

    fun releaseFormal(ctx: Context) {
        synchronized(contentLock) { trim(Dirs.cache(ctx, "translate-v2"), FORMAL_BYTES) }
    }

    fun cached(ctx: Context, input: File, options: JSONObject) =
        synchronized(contentLock) { read(folder(Dirs.cache(ctx, "translate-v2"), input, options)) }

    fun load(ctx: Context, input: File, options: JSONObject, ticket: ConversionSession.Ticket,
             progress: Progress?, root: File,
             extract: (File, File, JSONObject, ConversionSession.Ticket, Progress?) -> Unit): BilingualSource {
        val index = options.optBoolean("epubIndexOnly")
        val formal = root == Dirs.cache(ctx, "translate-v2")
        val limit = if (index) INDEX_BYTES else if (formal) FORMAL_BYTES else PREVIEW_BYTES
        val base = if (index) File(root, "index") else root
        synchronized(if (index) indexLock else contentLock) {
            Dirs.checkActive(ticket.cancelled)
            base.mkdirs()
            val dir = folder(base, input, options)
            read(dir)?.let {
                Dirs.checkActive(ticket.cancelled)
                dir.setLastModified(System.currentTimeMillis())
                return it
            }
            discard(dir)
            if (formal && !index && !options.has("epubPreviewChapter") && !input.extension.equals("pdf", true)) {
                val preview = folder(Dirs.cache(ctx, "preview/bilingual"), input, options)
                val ready = read(preview)
                Dirs.checkActive(ticket.cancelled)
                if (ready != null && preview.renameTo(dir)) {
                    synchronized(memory) { memory.remove(preview) }
                    dir.setLastModified(System.currentTimeMillis())
                    trim(base, limit, dir)
                    return ready.fresh(dir).also(::remember)
                }
            }
            dir.mkdirs()
            try {
                val parse = JSONObject(options.toString()).put("preset", "").put("comicMode", false)
                    .put("bilingual", false).put("pdfMode", "reflow")
                extract(input, dir, parse, ticket, progress)
                Dirs.checkActive(ticket.cancelled)
                val source = BilingualSource(dir, JSONObject(File(dir, "source.json").readText()))
                val size = bytes(dir)
                Dirs.checkActive(ticket.cancelled)
                File(dir, "complete").writeText("bytes=$size")
                remember(source)
                trim(base, limit, dir)
                return source
            } finally {
                if (!File(dir, "complete").exists()) discard(dir)
            }
        }
    }
}
