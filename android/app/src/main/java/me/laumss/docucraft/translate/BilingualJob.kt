package me.laumss.docucraft.translate

import android.content.Context
import me.laumss.docucraft.common.*
import me.laumss.docucraft.convert.*
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

internal sealed class Scope {
    object Whole : Scope()
    data class Sections(val indices: Set<Int>, val targets: Set<String> = emptySet()) : Scope()
    data class Pages(val pages: Set<Int>) : Scope()
}

internal fun String.isTranslatable() = any(Char::isLetter)

internal class NoTranslationText(scope: Scope) : IllegalStateException(
    Strings.t(if (scope == Scope.Whole) "bi_no_text" else "bi_nothing_selected")
)

internal class BilingualSource(val dir: File, private val book: JSONObject, records: List<Chapter>? = null) {
    val singleChapter = book.optBoolean("singleChapter")
    val indexOnly = book.optBoolean("indexOnly")
    val chapters = records?.let { TranslateScopePages(it) }
        ?: TranslateScopePages(book.optJSONArray("sections") ?: JSONArray())
    fun fresh(folder: File) = BilingualSource(folder, book, chapters.chapters)
    val pages = book.optInt("pages")
    val chars = book.optInt("chars")
    val blocks = book.getJSONArray("blocks")
    fun select(scope: Scope) = when (scope) {
        Scope.Whole -> (0 until blocks.length()).toList()
        is Scope.Sections -> {
            val indices = chapters.resolve(scope)
            if (indices.size != scope.indices.size) throw NoTranslationText(scope)
            chapters.blocks(indices, blocks.length())
        }
        is Scope.Pages -> (0 until blocks.length()).filter {
            val page = blocks.getJSONObject(it).optInt("sourcePage",-1)
            page < 0 || page in scope.pages
        }
    }

    // Translate only actual text, never code, display math or illustration metadata.
    fun merge(indices: List<Int>, target: String, translate: (String) -> String): JSONObject {
        val selected = JSONArray()
        for (index in indices) selected.put(block(index,translate))
        val outline = JSONArray()
        for (chapter in chapters.chapters) {
            val first = indices.binarySearch(chapter.firstBlock).let { if (it < 0) -it-1 else it }
            if (first < indices.size && indices[first] <= chapter.lastBlock && chapter.title.isNotBlank()) {
                outline.put(JSONObject().put("title",chapter.title).put("level",chapter.level).put("block",first))
            }
        }
        return JSONObject().put("version",1).put("title",book.optString("title")).put("author",book.optString("author"))
            .put("targetLang",target).put("outline",outline).put("blocks",selected)
    }

    /** The texts of one block that get translated, in order. */
    fun texts(index: Int, out: (String) -> Unit) { block(index) { out(it); it } }

    /**
     * The top-level chapter a block belongs to: the last chapter of the outermost level starting at or before it,
     * -1 before the first one. A web AI gets one chapter per message.
     */
    fun section(index: Int): Int = topStarts.indexOfLast { it <= index }
    private val topStarts by lazy {
        val top = chapters.chapters.minOfOrNull { it.level }
        chapters.chapters.filter { it.level == top }.map { it.firstBlock }
    }

    private fun block(index: Int, translate: (String) -> String): JSONObject {
        val block = JSONObject(blocks.getJSONObject(index).toString())
        when (block.optString("kind")) {
            "math","code","hr","image","pagebreak" -> Unit
            "table" -> {
                val rows = block.getJSONArray("rows")
                val dst = JSONArray()
                for (r in 0 until rows.length()) {
                    val row = rows.getJSONArray(r)
                    dst.put(JSONArray(List(row.length()) { translate(row.getString(it)) }))
                }
                block.put("rowsDst",dst)
            }
            else -> {
                val text = block.optString("text")
                block.remove("text")
                block.put("src",text).put("dst",translate(text))
            }
        }
        return block
    }

    companion object {
        fun load(ctx: Context, input: File, options: JSONObject, ticket: ConversionSession.Ticket,
                 progress: Progress? = null, root: File = Dirs.cache(ctx, "translate-v2"),
                 extract: (File, File, JSONObject, ConversionSession.Ticket, Progress?) -> Unit =
                     DocConverter::extract) = SourceCache.load(ctx, input, options, ticket, progress, root, extract)

        fun cached(ctx: Context, input: File, options: JSONObject) = SourceCache.cached(ctx, input, options)
    }
}

internal fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
    .joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }

internal class TranslationMemory(
    dir: File, target: String, requested: Set<String>, cancelled: () -> Boolean = { false },
) {
    private val path = File(dir,"memory-${digest(target)}.jsonl")
    private val entries = mutableMapOf<String,String>()
    init {
        if (path.isFile && requested.isNotEmpty()) {
            val keys = requested.mapTo(hashSetOf(), ::digest)
            path.forEachLine { line ->
                Dirs.checkActive(cancelled)
                if (line.isBlank()) return@forEachLine
                // Ignore torn appends. Later confirmations supersede earlier translations.
                val record = try { JSONObject(line) } catch (_: JSONException) { return@forEachLine }
                val key = record.optString("key")
                if (key in keys) {
                    val value = record.optString("value")
                    if (value.isNotBlank()) entries[key] = value
                }
            }
        }
    }
    operator fun get(text: String) = entries[digest(text)]
    fun store(pairs: Map<String,String>) {
        if (pairs.isEmpty()) return
        path.parentFile?.mkdirs()
        path.appendText(pairs.entries.joinToString("\n", prefix = "\n", postfix = "\n") {
            JSONObject().put("key",digest(it.key)).put("value",it.value).toString()
        })
        for ((src,dst) in pairs) entries[digest(src)] = dst
    }
}

/**
 * Called on the conversion worker. Broadcast callbacks never perform disk I/O.
 *
 * When Notipal's ping says `serial` (DocuCraft translation goes to a web AI through Anastrym), the job sends one
 * chapter per batch, one batch at a time, split between paragraphs above `maxChars`, and asks for the reply in a
 * ```json block. Failed batches are halved instead of split into single paragraphs, so the web chat does not get a
 * message per paragraph.
 */
internal class BilingualJob(
    private val context: Context,
    private val ticket: ConversionSession.Ticket,
    private val target: String,
    private val status: (String,Int) -> Unit,
    private val retry: (Int, String, (Boolean) -> Unit) -> Unit,
) {
    private data class Batch(val texts: List<String>, val attempt: Int = 0, val busy: Int = 0)
    private data class Reply(val batch: Batch, val file: File, val result: NotipalTranslate.Result)
    private val arriving = LinkedBlockingQueue<Reply>()
    private var reason = ""
    private val stopped get() = ticket.cancelled
    private var serial = false
    private var serialMaxChars = SERIAL_MAX_CHARS

    fun run(input: File, dest: File, options: JSONObject, scope: Scope, textOutput: Boolean): Int {
        try {
            return translateSource(input, dest, options, scope, textOutput)
        } finally {
            SourceCache.releaseFormal(context)
        }
    }

    private fun translateSource(input: File, dest: File, options: JSONObject, scope: Scope, textOutput: Boolean): Int {
        val source = BilingualSource.load(context,input,options,ticket,progress = { stage,pct -> status("$stage",pct) })
        val indices = source.select(scope)
        val unique = linkedSetOf<String>()
        val sections = mutableMapOf<String,Int>()
        for (index in indices) {
            val section = source.section(index)
            source.texts(index) { if (it.isTranslatable() && unique.add(it)) sections[it] = section }
        }
        Dirs.checkActive(stopped)
        if (unique.isEmpty()) throw NoTranslationText(scope)
        val memory = TranslationMemory(Dirs.cache(context,"translate-v2"),target,unique,stopped)
        val pending = unique.filter { memory[it] == null }.toMutableSet()
        val requests = File(source.dir,"batch-${ticket.id}").apply { mkdirs() }
        try {
            while (pending.isNotEmpty()) {
                // Each round: a retry may come after the user connected Anastrym or switched it off.
                probe()
                translate(requests,pending,memory,sections)
                if (pending.isEmpty()) break
                val answer = LinkedBlockingQueue<Boolean>()
                retry(pending.size,reason) { answer.offer(it) }
                if (!await(answer)) break
            }
            Dirs.checkActive(stopped)
            val book = source.merge(indices,target) { memory[it] ?: it }
            if (textOutput) Dirs.publish(dest,stopped) { it.writeText(BilingualText.format(book)) }
            else {
                val file = File(source.dir,"${ticket.id}.bilingual.json")
                try {
                    file.writeText(book.toString())
                    DocConverter.convert(file,dest,options,ticket) { stage,pct -> status("$stage",pct) }
                } finally { file.delete() }
            }
            return pending.size
        } catch (failure: Throwable) {
            NotipalTranslate.cancelJob(context, ticket.id)
            throw failure
        } finally { requests.deleteRecursively() }
    }

    /** Asks Notipal whether the translator works one request at a time. A failed ping means parallel batches. */
    private fun probe() {
        val answer = LinkedBlockingQueue<NotipalTranslate.Result>()
        NotipalTranslate.ping(context) { answer.offer(it) }
        val result = await(answer)
        serial = result.ok && result.serial
        serialMaxChars = result.maxChars.takeIf { it > 0 } ?: SERIAL_MAX_CHARS
    }

    private fun <T> await(queue: LinkedBlockingQueue<T>): T {
        while (true) {
            Dirs.checkActive(stopped)
            queue.poll(200,TimeUnit.MILLISECONDS)?.let { return it }
        }
    }

    /** Parallel: up to 20 texts and 6,000 characters. Serial: one chapter, cut between texts above the limit. */
    private fun batches(texts: Collection<String>, sections: Map<String,Int>): List<Batch> {
        val maxItems = if (serial) Int.MAX_VALUE else 20
        val maxChars = if (serial) serialMaxChars else 6000
        val out = mutableListOf<Batch>()
        var current = mutableListOf<String>()
        var chars = 0
        var section: Int? = null
        for (text in texts) {
            val next = sections[text] ?: -1
            val newChapter = serial && current.isNotEmpty() && next != section
            if (current.isNotEmpty() && (newChapter || current.size == maxItems || chars + text.length > maxChars)) {
                out.add(Batch(current))
                current = mutableListOf()
                chars = 0
            }
            section = next
            chars += text.length
            current.add(text)
        }
        if (current.isNotEmpty()) out.add(Batch(current))
        return out
    }

    private fun translate(dir: File, pending: MutableSet<String>, memory: TranslationMemory, sections: Map<String,Int>) {
        val count = pending.size
        val todo = ArrayDeque(batches(pending,sections))
        var running = 0
        var failures = 0
        var stop = false
        while (running > 0 || (!stop && todo.isNotEmpty())) {
            while (!stop && running < (if (serial) 1 else 3) && todo.isNotEmpty()) {
                Dirs.checkActive(stopped)
                val system = TranslatePrompt.systemPrompt(target,fenced = serial)
                val timeout = if (serial) NotipalTranslate.SERIAL_BATCH_TIMEOUT_MS else NotipalTranslate.BATCH_TIMEOUT_MS
                val batch = todo.removeFirst()
                val id = NotipalTranslate.newId("batch")
                val inFile = File(dir,"$id.json")
                inFile.writeText(TranslatePrompt.batchJson(target,batch.texts.mapIndexed { i,text -> i+1 to text }))
                NotipalTranslate.translateBatch(context,ticket.id,id,inFile,system,target,timeout) {
                    arriving.offer(Reply(batch,inFile,it))
                }
                running++
            }
            val (batch,input,result) = await(arriving)
            running--
            if (result.serial && !serial) {
                // Started in parallel (the ping failed or came before Anastrym), but it went to a web chat: the rest
                // goes one chapter at a time.
                serial = true
                val rest = todo.flatMap { it.texts }
                todo.clear()
                todo.addAll(batches(rest,sections))
            }
            val reply = File(input.path + ".out")
            val parsed = if (result.ok && reply.isFile) TranslatePrompt.parseReply(reply.readText()) else null
            input.delete()
            reply.delete()
            if (parsed != null && parsed.isNotEmpty()) {
                val learned = mutableMapOf<String,String>()
                val missing = mutableListOf<String>()
                batch.texts.forEachIndexed { i,text ->
                    val translation = parsed[i+1]
                    if (translation != null) learned[text] = translation
                    else if (batch.texts.size > 1) missing.add(text)
                    else reason = Strings.t("bi_reason_missing")
                }
                // Serial: the missing texts go back as one batch; parallel: one text per batch.
                if (serial) missing.takeIf { it.isNotEmpty() }?.let { todo.addFirst(Batch(it)) }
                else missing.asReversed().forEach { todo.addFirst(Batch(listOf(it))) }
                memory.store(learned)
                pending.removeAll(learned.keys)
                failures = 0
            } else {
                reason = result.message.ifBlank { result.error.ifBlank { Strings.t("bi_reason_missing") } }
                val http = Regex("""HTTP\s+([45]\d\d)""",RegexOption.IGNORE_CASE).find(reason)?.groupValues?.get(1)?.toInt()
                when {
                    result.error == "busy" && batch.busy < 5 -> {
                        repeat(15) { Dirs.checkActive(stopped); Thread.sleep(200) }
                        todo.addFirst(batch.copy(busy = batch.busy+1))
                    }
                    result.error == "phone_outdated" -> error(Strings.t("bi_phone_outdated"))
                    http != null && http < 500 && http != 429 -> error(Strings.t("bi_service_failed",reason))
                    (result.ok || result.error == "failed") && http == null -> when {
                        // A web chat's reply that is no JSON at all was most likely cut off: the same size again
                        // would be too, after minutes of waiting. Halves go first, in book order.
                        serial && batch.texts.size > 1 -> {
                            val half = (batch.texts.size + 1) / 2
                            todo.addFirst(Batch(batch.texts.drop(half)))
                            todo.addFirst(Batch(batch.texts.take(half)))
                        }
                        batch.attempt == 0 -> todo.addLast(batch.copy(attempt = 1))
                        batch.texts.size > 1 -> batch.texts.forEach { todo.addLast(Batch(listOf(it))) }
                    }
                    else -> {
                        failures++
                        if (failures >= 3 || result.error == "no_phone" || reason == NotipalTranslate.WATCHDOG_MESSAGE) stop = true
                    }
                }
            }
            status("translate",100 * (count-pending.size) / count)
        }
    }

    private companion object {
        /** Characters per serial batch when Notipal does not say. */
        const val SERIAL_MAX_CHARS = 12_000
    }
}
