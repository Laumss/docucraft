package me.laumss.docucraft.grid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import java.io.File
import java.io.RandomAccessFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import org.json.JSONArray
import org.json.JSONObject

/** Use page images saved during conversion via Options::pageImageDir to build PDF thumbnails. */
object PageImages {
    private const val TAG = "PageImages"
    /** Evict whole image sets in least-recently-used order when private storage exceeds this limit. */
    private const val PRIVATE_LIMIT = 2L shl 30

    @Volatile private var root: File? = null

    /** Store page images in the host's private filesDir/me.laumss.docucraft/pages directory. */
    fun rootDir(ctx: Context): File =
        root ?: File(Dirs.files(ctx), "pages").also {
            it.mkdirs()
            root = it
        }
    private const val TAIL_BYTES = 4096
    private val TRAILER_ID = Regex("/ID\\s*\\[\\s*<([0-9A-Fa-f]{32})>")

    /** A PDF bookmark uses a zero-based [page] and a [level] of 1 for top-level entries. */
    class Chapter(val title: String, val level: Int, val page: Int)

    /** Image directory for one PDF. */
    class Folder(
        val dir: File,
        val id: String,
        val status: String,
        val pageCount: Int,
        val leavesPerSheet: Int,
        /** Single-image dimensions in pixels (leafWidth and leafHeight in the manifest). */
        val leafWidth: Int,
        val leafHeight: Int,
        /** Sort bookmarks by page, preserving order within a page. Empty for PDFs without bookmarks. */
        val outline: List<Chapter> = emptyList(),
        /** Restore reading order in the grid when conversion wrote pages in reverse order. */
        val reversed: Boolean = false,
        /** Comic PDF pages may have different dimensions. Use the individual image sizes. */
        val leafSizesVary: Boolean = false,
        val spreadGap: Int = 0,
        val spreadLeftOnTop: Boolean = false,
    ) {
        val sheetFactor get() = if (leavesPerSheet == 2) 2f + spreadGap / 100f else 1f
        val complete: Boolean get() = status == "complete"

        /** Images for zero-based PDF page [page0], from left to right. Files may be missing. */
        fun leaves(page0: Int): List<File> = (1..leavesPerSheet).map { k ->
            File(dir, String.format(Locale.US, "p%04d.jpg", page0 * leavesPerSheet + k))
        }
    }

    // Only live writers own a staging tree. Historical manifests can still say "running"
    // after process death. Creation and registration are atomic with respect to cleanup.
    private val writers = mutableMapOf<File, String>()

    internal fun beginStage(base: File, title: String): File = synchronized(writers) {
        val root = Files.createDirectories(base.canonicalFile.toPath())
        Files.createTempDirectory(root, ".pending-").toFile().also { writers[it] = title }
    }

    internal fun endStage(stage: File) {
        try {
            removeTree(stage)
        } finally {
            synchronized(writers) { writers.remove(stage) }
        }
    }

    private fun writing(dir: File): Boolean = synchronized(writers) {
        if (writers.isEmpty()) return@synchronized false
        val path = dir.canonicalFile.toPath()
        writers.keys.any { path.startsWith(it.toPath()) }
    }

    private fun staged(dir: File) = !FOLDER_NAME.matches(dir.name) &&
        (dir.name.startsWith(".pending-") || dir.name.startsWith(".docucraft-"))

    private fun folders(base: File) = base.listFiles().orEmpty().filter {
        (FOLDER_NAME.matches(it.name) || staged(it)) && Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS)
    }

    private fun cacheBytes(dir: File) = dir.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
        .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }.sumOf { it.length() }

    // Walk without following symbolic links, including entries left inside a broken cache.
    private fun removeTree(dir: File): Boolean = runCatching {
        if (!Files.notExists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(folder: Path, error: IOException?): FileVisitResult {
                    if (error != null) throw error
                    Files.deleteIfExists(folder)
                    return FileVisitResult.CONTINUE
                }
            })
        }
        true
    }.getOrElse {
        AppLog.w(TAG, "Could not remove page cache ${dir.name}", it)
        false
    }

    /** Called on the conversion worker before starting a batch. Never inspect or delete source PDFs. */
    internal fun cleanupFailed(base: File): List<String> {
        val removed = mutableListOf<String>()
        for (dir in folders(base)) {
            runCatching {
                if (writing(dir)) return@runCatching
                if (!staged(dir)) {
                    val file = File(dir, "manifest.json")
                    val manifest = if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        val text = file.readText()
                        try { JSONObject(text) } catch (_: org.json.JSONException) { null }
                    } else null
                    if (manifest != null && manifest.optInt("sheetCount") > 0 &&
                        manifest.optString("status") !in setOf("running", "incomplete", "failed", "cancelled")) {
                        return@runCatching
                    }
                }
                if (removeTree(dir)) {
                    AppLog.i(TAG, "Removed abandoned page cache ${dir.name}")
                    FOLDER_NAME.find(dir.name)?.let { removed.add(it.groupValues[2].lowercase(Locale.ROOT)) }
                }
            }.onFailure { AppLog.w(TAG, "Page cache check failed: ${dir.name}", it) }
        }
        return removed
    }

    /** When usage exceeds [PRIVATE_LIMIT], evict the oldest directories by modification time. */
    fun trim(ctx: Context) {
        val base = rootDir(ctx)
        val dirs = folders(base).filterNot(::writing)
        val sizes = dirs.associateWith { d -> cacheBytes(d) }
        var total = sizes.values.sum()
        AppLog.i(TAG, "private page images: ${dirs.size} folders ${total shr 20}MB")
        if (total <= PRIVATE_LIMIT) return
        for (d in dirs.sortedBy { it.lastModified() }) {
            if (total <= PRIVATE_LIMIT / 4 * 3) break
            if (writing(d) || !removeTree(d)) continue
            total -= sizes[d] ?: 0L
            AppLog.i(TAG, "trimmed ${d.name}")
        }
    }

    /** Saved image set shown in settings. [name] is the conversion output name. */
    class Saved(
        val dir: File,
        val id: String,
        val name: String,
        val pages: Int,
        val bytes: Long,
        val running: Boolean,
        val modifiedAt: Long,
    )

    private val FOLDER_NAME = Regex("^(.*)-([0-9A-Fa-f]{32})$")

    /** List saved sets by most recent use. Compute sizes off the main thread because this walks the files. */
    fun list(ctx: Context): List<Saved> = list(rootDir(ctx))

    internal fun list(base: File): List<Saved> {
        val result = ArrayList<Saved>()
        for (dir in folders(base)) {
            val m = FOLDER_NAME.find(dir.name)
            val active = synchronized(writers) { writers[dir.canonicalFile] }
            val manifest = if (active == null) runCatching { JSONObject(File(dir, "manifest.json").readText()) }.getOrNull() else null
            result += Saved(
                dir = dir,
                id = m?.groupValues?.get(2)?.lowercase(Locale.ROOT) ?: dir.name,
                name = active ?: m?.groupValues?.get(1) ?: dir.name,
                pages = manifest?.optInt("sheetCount") ?: 0,
                bytes = cacheBytes(dir),
                running = active != null,
                modifiedAt = dir.lastModified(),
            )
        }
        return result.sortedByDescending { it.modifiedAt }
    }

    /** Delete an image set on a worker. Return false if any files remain. */
    fun delete(saved: Saved): Boolean {
        if (!FOLDER_NAME.matches(saved.dir.name) && !staged(saved.dir)) return false
        if (writing(saved.dir)) return false
        val ok = removeTree(saved.dir)
        AppLog.i(TAG, "delete ${saved.dir.name} ok=$ok")
        return ok
    }

    /** Read the final /ID from the PDF trailer, or return null if absent. */
    fun pdfId(pdf: File): String? = try {
        RandomAccessFile(pdf, "r").use { f ->
            val length = f.length()
            val n = minOf(length, TAIL_BYTES.toLong()).toInt()
            val buf = ByteArray(n)
            f.seek(length - n)
            f.readFully(buf)
            TRAILER_ID.findAll(String(buf, Charsets.ISO_8859_1)).lastOrNull()
                ?.groupValues?.get(1)?.lowercase(Locale.US)
        }
    } catch (e: Exception) {
        AppLog.w(TAG, "read /ID of ${pdf.name}: ${e.message}")
        null
    }

    /** Find the saved image directory and read its manifest. Return null for PDFs without saved images. */
    fun find(pdf: File): Folder? {
        val id = pdfId(pdf) ?: return null
        val dir = root?.listFiles()?.firstOrNull { it.isDirectory && it.name.endsWith("-$id") }
        if (dir == null) {
            AppLog.i(TAG, "no page images for ${pdf.name} id=$id")
            return null
        }
        return try {
            val manifest = JSONObject(File(dir, "manifest.json").readText())
            val pageCount = manifest.optInt("sheetCount").coerceAtLeast(0)
            val reversed = manifest.optBoolean("reversePages", false)
            Folder(
                dir = dir,
                id = id,
                status = manifest.optString("status"),
                pageCount = pageCount,
                leavesPerSheet = manifest.optInt("leavesPerSheet", 1).coerceIn(1, 2),
                leafWidth = manifest.optInt("leafWidth").coerceAtLeast(0),
                leafHeight = manifest.optInt("leafHeight").coerceAtLeast(0),
                outline = parseOutline(manifest.optJSONArray("outline"), pageCount, reversed),
                reversed = reversed,
                leafSizesVary = manifest.optBoolean("leafSizesVary", false),
                spreadGap = manifest.optInt("spreadGap", 0).coerceIn(-20, 20),
                spreadLeftOnTop = manifest.optBoolean("spreadLeftOnTop", false),
            ).also {
                // Record recent access so [trim] evicts older sets first.
                if (root?.let { r -> dir.parentFile == r } == true) dir.setLastModified(System.currentTimeMillis())
                AppLog.i(TAG, "${pdf.name}: ${dir.name} status=${it.status} pages=${it.pageCount} chapters=${it.outline.size}")
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "manifest in ${dir.name}: ${e.message}")
            null
        }
    }

    private fun parseOutline(array: JSONArray?, pageCount: Int, reversed: Boolean = false): List<Chapter> {
        if (array == null) return emptyList()
        val out = ArrayList<Chapter>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val title = o.optString("title").trim()
            val sheet = o.optInt("sheet", -1)
            if (title.isEmpty() || sheet !in 0 until pageCount) continue
            val page = if (reversed) pageCount - 1 - sheet else sheet
            out.add(Chapter(title, o.optInt("level", 1).coerceAtLeast(1), page))
        }
        return out.sortedBy { it.page }
    }

    /**
     * Sample enough pages to include chapter openings, illustrations and final pages without
     * delaying initial display.
     */
    private const val CROP_SAMPLES = 12
    /** Decode samples at this width in pixels solely to estimate ink bounds. */
    private const val CROP_PROBE_WIDTH = 240
    /** Minimum contrast against the background for a pixel to count as ink (0–255). */
    private const val INK_DELTA = 48
    /** Padding around the crop as a fraction of image width and height. */
    private const val CROP_PAD = 0.01f

    /** Use one normalized crop for the whole document to remove conversion margins consistently. */
    fun contentCrop(folder: Folder): RectF? {
        val total = folder.pageCount * folder.leavesPerSheet
        if (total <= 0) return null
        val n = minOf(CROP_SAMPLES, total)
        val picks = (0 until n).map { i -> if (n == 1) 1 else 1 + i * (total - 1) / (n - 1) }.distinct()
        var merged: RectF? = null
        for (leaf in picks) {
            val file = File(folder.dir, String.format(Locale.US, "p%04d.jpg", leaf))
            val box = inkBox(file) ?: continue
            if (box.width() > 0.96f && box.height() > 0.96f) continue
            val m = merged
            if (m == null) merged = RectF(box) else m.union(box)
        }
        val u = merged ?: return null
        val crop = RectF(
            (u.left - CROP_PAD).coerceAtLeast(0f),
            (u.top - CROP_PAD).coerceAtLeast(0f),
            (u.right + CROP_PAD).coerceAtMost(1f),
            (u.bottom + CROP_PAD).coerceAtMost(1f),
        )
        AppLog.i(TAG, "${folder.dir.name}: crop ${fmt(crop.left)},${fmt(crop.top)}-${fmt(crop.right)},${fmt(crop.bottom)} " +
            "from ${picks.size} samples")
        return if (crop.width() * crop.height() > 0.9f) null else crop
    }

    private fun fmt(v: Float) = String.format(Locale.US, "%.3f", v)

    /** Normalized ink bounds, or null for empty or unreadable images. */
    private fun inkBox(file: File): RectF? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= CROP_PROBE_WIDTH) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        if (w < 8 || h < 8) return null
        val gray = IntArray(px.size) { i ->
            val c = px[i]
            (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
        }
        // Estimate background from the median of the two outermost pixel rings.
        val hist = IntArray(256)
        var frame = 0
        for (y in 0 until h) for (x in 0 until w) {
            if (x < 2 || y < 2 || x >= w - 2 || y >= h - 2) {
                hist[gray[y * w + x]]++
                frame++
            }
        }
        var acc = 0
        var paper = 255
        for (v in 0..255) {
            acc += hist[v]
            if (acc * 2 >= frame) { paper = v; break }
        }
        val rowInk = IntArray(h)
        val colInk = IntArray(w)
        for (y in 0 until h) for (x in 0 until w) {
            if (kotlin.math.abs(gray[y * w + x] - paper) > INK_DELTA) {
                rowInk[y]++
                colInk[x]++
            }
        }
        // Reject isolated noise by requiring both a minimum count and a minimum proportion of ink
        // pixels per row or column.
        val minRow = maxOf(2, w / 200)
        val minCol = maxOf(2, h / 200)
        val top = rowInk.indexOfFirst { it >= minRow }
        val bottom = rowInk.indexOfLast { it >= minRow }
        val left = colInk.indexOfFirst { it >= minCol }
        val right = colInk.indexOfLast { it >= minCol }
        if (top < 0 || left < 0 || bottom < top || right < left) return null
        return RectF(left.toFloat() / w, top.toFloat() / h, (right + 1f) / w, (bottom + 1f) / h)
    }

    /** Produce a [width]×[height] PDF thumbnail by decoding only the cropped region of each image. */
    fun decodeSheet(folder: Folder, page0: Int, crop: RectF?, width: Int, height: Int): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val leaves = folder.leaves(page0)
        if (leaves.size == 1) return decodeLeaf(leaves[0], crop, width, height)
        val partW = (width / folder.sheetFactor + 0.5f).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        var any = false
        val order = if (folder.spreadLeftOnTop) leaves.indices.reversed() else leaves.indices
        for (i in order) {
            val part = decodeLeaf(leaves[i], crop, partW, height) ?: continue
            canvas.drawBitmap(part, if (i == 0) 0f else (width - partW).toFloat(), 0f, null)
            part.recycle()
            any = true
        }
        if (!any) {
            out.recycle()
            return null
        }
        return out
    }

    /** Fit the entire image when [Folder.leafSizesVary] is set. */
    fun decodeFitted(folder: Folder, page0: Int, width: Int, height: Int): Thumb? {
        if (width <= 0 || height <= 0) return null
        val leaf = folder.leaves(page0).firstOrNull()?.takeIf { it.isFile } ?: return null
        return fitInBox(decodeWhole(leaf, width, height, fit = true) ?: return null, width, height)
    }

    private fun decodeWhole(leaf: File, width: Int, height: Int, fit: Boolean): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(leaf.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sx = width.toFloat() / bounds.outWidth
        val sy = height.toFloat() / bounds.outHeight
        val scale = if (fit) minOf(sx, sy) else maxOf(sx, sy)
        var sample = 1
        while (sample * 2 * scale <= 1f) sample *= 2
        return BitmapFactory.decodeFile(leaf.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        })
    }

    @Suppress("DEPRECATION")
    private fun decodeLeaf(leaf: File, crop: RectF?, width: Int, height: Int): Bitmap? {
        if (!leaf.isFile) return null
        if (crop == null) return decodeWhole(leaf, width, height, fit = false)?.let { scaleLeaf(it, width, height) }
        val decoder = BitmapRegionDecoder.newInstance(leaf.absolutePath, false) ?: return null
        try {
            val fw = decoder.width
            val fh = decoder.height
            if (fw <= 0 || fh <= 0) return null
            val c = crop
            val region = Rect(
                (c.left * fw).toInt().coerceIn(0, fw - 1),
                (c.top * fh).toInt().coerceIn(0, fh - 1),
                kotlin.math.ceil(c.right * fw).toInt().coerceIn(1, fw),
                kotlin.math.ceil(c.bottom * fh).toInt().coerceIn(1, fh),
            )
            if (region.width() <= 0 || region.height() <= 0) return null
            var sample = 1
            while (region.width() / (sample * 2) >= width && region.height() / (sample * 2) >= height) sample *= 2
            val part = decoder.decodeRegion(region, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }) ?: return null
            return scaleLeaf(part, width, height)
        } finally {
            decoder.recycle()
        }
    }

    private fun scaleLeaf(part: Bitmap, width: Int, height: Int): Bitmap {
        if (part.width == width && part.height == height) return part
        val scaled = Bitmap.createScaledBitmap(part, width, height, true)
        if (scaled !== part) part.recycle()
        return scaled
    }
}
