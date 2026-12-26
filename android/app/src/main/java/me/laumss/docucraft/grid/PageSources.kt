package me.laumss.docucraft.grid

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import java.io.BufferedInputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.roundToInt
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.ExifTransform
import org.json.JSONObject

/** [PageGridCache.Doc.source] reads saved PDF page images or image entries from CBZ and ZIP files. */
interface PageSource {
    /** Shared identifier for thumbnail keys, jump history and cached annotation layers. */
    val id: String
    val pageCount: Int
    /** Only horizontally split pages use two side-by-side images. */
    val leavesPerSheet: Int get() = 1
    /** Bookmarks are available only for saved page images. */
    val outline: List<PageImages.Chapter> get() = emptyList()
    /** Thumbnail aspect ratio used to size grid cells. */
    val aspect: Float
    /** False while conversion can still change the page count. Do not cache document metadata yet. */
    val complete: Boolean get() = true
    /** Reverse the physical order for right-to-left comics and reversed vertical layouts. */
    val reversed: Boolean get() = false
    /** Source name used in logs. */
    val kind: String

    /** Return a [width]×[height] thumbnail for zero-based [page], or null on failure. */
    fun decode(page: Int, width: Int, height: Int): Thumb?
}

/** [content] gives the page bounds inside the cell for positioning annotation overlays. */
class Thumb(val bitmap: Bitmap, val content: Rect?)

/** Use the same [crop] for all saved images of a PDF. */
class ImagesSource(
    val folder: PageImages.Folder,
    val crop: RectF?,
    override val aspect: Float,
) : PageSource {
    override val id: String get() = folder.id
    override val pageCount: Int get() = folder.pageCount
    override val leavesPerSheet: Int get() = folder.leavesPerSheet
    override val outline: List<PageImages.Chapter> get() = folder.outline
    override val complete: Boolean get() = folder.complete
    override val reversed: Boolean get() = folder.reversed
    override val kind: String get() = "images"

    override fun decode(page: Int, width: Int, height: Int): Thumb? =
        if (folder.leafSizesVary) PageImages.decodeFitted(folder, page, width, height)
        else PageImages.decodeSheet(folder, page, crop, width, height)?.let { Thumb(it, null) }
}

/** Keep archive [entries] in reader order. */
class ArchiveSource private constructor(
    private val file: File,
    override val id: String,
    internal val entries: List<String>,
    override val aspect: Float,
    override val reversed: Boolean = false,
) : PageSource {
    override val pageCount: Int get() = entries.size
    fun matchesReader(total: Int?) = total == null || total == pageCount
    override val kind: String get() = "archive"

    override fun decode(page: Int, width: Int, height: Int): Thumb? {
        val name = entries.getOrNull(page) ?: return null
        if (width <= 0 || height <= 0) return null
        return ZipFile(file, ZIP_NAMES).use { zip ->
            val entry = zip.getEntry(name) ?: return@use null
            decodeEntry(zip, entry, width, height)?.let { fitInBox(it, width, height) }
        }
    }

    companion object {
        private const val TAG = "PageSources"

        /** Match MuPDF 1.24's cbz_ext_list. WebP entries do not count as pages. */
        val ARCHIVE_PAGE_EXTS = setOf(
            "bmp", "gif", "hdp", "j2k", "jb2", "jbig2", "jp2", "jpeg", "jpg", "jpx", "jxr",
            "pam", "pbm", "pgm", "pkm", "png", "pnm", "ppm", "tif", "tiff", "wdp",
        )

        // Preserve raw filename bytes for entries without a UTF-8 flag so sorting matches the reader.
        private val ZIP_NAMES = Charsets.ISO_8859_1

        /** Number of pages sampled for aspect ratio. */
        private const val ASPECT_SAMPLES = 9
        private const val META_ENTRY = "docucraft.json"

        /** Count image entries that qualify as pages without decoding them. */
        fun countPages(file: File): Int = ZipFile(file, ZIP_NAMES).use { zip ->
            var count = 0
            val all = zip.entries()
            while (all.hasMoreElements()) {
                val name = all.nextElement().name
                val ext = name.substringAfterLast('.', "")
                if (ext.isNotEmpty() && ext.lowercase(Locale.ROOT) in ARCHIVE_PAGE_EXTS) count++
            }
            count
        }

        private fun readReversedFlag(zip: ZipFile): Boolean {
            val entry = zip.getEntry(META_ENTRY) ?: return false
            return runCatching {
                val text = zip.getInputStream(entry).use { it.bufferedReader(Charsets.UTF_8).readText() }
                JSONObject(text).optBoolean("reversePages", false)
            }.getOrDefault(false)
        }

        /** Call on a worker. Return null for unreadable archives or archives without pages. */
        fun open(file: File, stamp: String): ArchiveSource? = ZipFile(file, ZIP_NAMES).use { zip ->
            val pages = ArrayList<Pair<String, ByteArray>>()
            val all = zip.entries()
            while (all.hasMoreElements()) {
                val name = all.nextElement().name
                // Match MuPDF by checking the suffix after the last dot in the entire entry name.
                val ext = name.substringAfterLast('.', "")
                if (ext.isNotEmpty() && ext.lowercase(Locale.ROOT) in ARCHIVE_PAGE_EXTS) pages += name to nameBytes(name)
            }
            if (pages.isEmpty()) return@use null
            val sorted = pages.sortedWith { a, b -> cbzStrnatcmp(a.second, b.second) }.map { it.first }
            val reversed = readReversedFlag(zip)
            ArchiveSource(file, hashId("archive|${file.absolutePath}|$stamp"), sorted, sampleAspect(zip, sorted), reversed)
        }

        /** Recover original bytes from ISO-8859-1 names and encode UTF-8 flagged names as UTF-8. */
        private fun nameBytes(name: String): ByteArray =
            if (name.all { it.code <= 0xFF }) name.toByteArray(Charsets.ISO_8859_1) else name.toByteArray(Charsets.UTF_8)

        /** Match MuPDF cbz_strnatcmp by comparing digit runs numerically and folding only ASCII letters. */
        internal fun cbzStrnatcmp(a: ByteArray, b: ByteArray): Int {
            var i = 0
            var j = 0
            fun at(s: ByteArray, k: Int) = if (k < s.size) s[k].toInt() and 0xFF else 0
            fun digit(c: Int) = c in '0'.code..'9'.code
            fun upper(c: Int) = if (c in 'a'.code..'z'.code) c - 32 else c
            while (i < a.size || j < b.size) {
                var x: Long
                var y: Long
                if (digit(at(a, i)) && digit(at(b, j))) {
                    x = 0
                    while (digit(at(a, i))) x = x * 10 + (at(a, i++) - '0'.code)
                    y = 0
                    while (digit(at(b, j))) y = y * 10 + (at(b, j++) - '0'.code)
                } else {
                    x = upper(at(a, i++)).toLong()
                    y = upper(at(b, j++)).toLong()
                }
                if (x < y) return -1
                if (x > y) return 1
            }
            return 0
        }

        /** Use the median aspect ratio from sampled image headers. */
        private fun sampleAspect(zip: ZipFile, names: List<String>): Float {
            val n = minOf(ASPECT_SAMPLES, names.size)
            val picks = (0 until n).map { if (n == 1) 0 else it * (names.size - 1) / (n - 1) }.distinct()
            val ratios = picks.mapNotNull { index ->
                val entry = zip.getEntry(names[index]) ?: return@mapNotNull null
                val size = runCatching { orientedSize(zip, entry) }.getOrNull() ?: return@mapNotNull null
                size.first.toFloat() / size.second
            }.sorted()
            return if (ratios.isEmpty()) 0.7f else ratios[ratios.size / 2]
        }

        /** Return dimensions after correcting orientation, or null on failure. */
        private fun orientedSize(zip: ZipFile, entry: ZipEntry): Pair<Int, Int>? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            zip.getInputStream(entry).use { BitmapFactory.decodeStream(BufferedInputStream(it), null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val swap = exifOrientation(zip, entry, bounds.outMimeType) in SWAPPING
            return if (swap) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
        }

        private val SWAPPING = setOf(
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270,
        )

        private fun exifOrientation(zip: ZipFile, entry: ZipEntry, mime: String?): Int {
            if (mime != "image/jpeg") return ExifInterface.ORIENTATION_NORMAL
            return runCatching {
                zip.getInputStream(entry).use {
                    ExifInterface(BufferedInputStream(it))
                        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        }

        /** Downsample by powers of two without undershooting the cell size, then apply EXIF orientation. */
        private fun decodeEntry(zip: ZipFile, entry: ZipEntry, boxW: Int, boxH: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            zip.getInputStream(entry).use { BitmapFactory.decodeStream(BufferedInputStream(it), null, bounds) }
            val rawW = bounds.outWidth
            val rawH = bounds.outHeight
            if (rawW <= 0 || rawH <= 0) {
                AppLog.i(TAG, "cannot decode ${entry.name}")
                return null
            }
            val orientation = exifOrientation(zip, entry, bounds.outMimeType)
            val swap = orientation in SWAPPING
            val w = if (swap) rawH else rawW
            val h = if (swap) rawW else rawH
            val scale = minOf(boxW.toFloat() / w, boxH.toFloat() / h)
            val fitRawW = (if (swap) h else w) * scale
            val fitRawH = (if (swap) w else h) * scale
            var sample = 1
            while (rawW / (sample * 2) >= fitRawW && rawH / (sample * 2) >= fitRawH) sample *= 2
            val decoded = zip.getInputStream(entry).use {
                BitmapFactory.decodeStream(BufferedInputStream(it), null, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            } ?: return null
            val m = ExifTransform.matrix(orientation) ?: return decoded
            val turned = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
            if (turned !== decoded) decoded.recycle()
            return turned
        }
    }
}

/** Center [image] on a white [boxW]×[boxH] background, preserving aspect ratio. Recycle [image]. */
internal fun fitInBox(image: Bitmap, boxW: Int, boxH: Int): Thumb {
    val scale = minOf(boxW.toFloat() / image.width, boxH.toFloat() / image.height)
    val w = (image.width * scale).roundToInt().coerceIn(1, boxW)
    val h = (image.height * scale).roundToInt().coerceIn(1, boxH)
    val left = (boxW - w) / 2
    val top = (boxH - h) / 2
    val out = Bitmap.createBitmap(boxW, boxH, Bitmap.Config.RGB_565)
    val canvas = Canvas(out)
    canvas.drawColor(Color.WHITE)
    val dst = Rect(left, top, left + w, top + h)
    canvas.drawBitmap(image, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
    image.recycle()
    return Thumb(out, dst)
}

/** Above [limit], delete the oldest files by modification time until usage falls to 75%. */
internal fun trimDir(dir: File, limit: Long) {
    val files = dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".render-") } ?: return
    var total = files.sumOf { it.length() }
    if (total <= limit) return
    for (f in files.sortedBy { it.lastModified() }) {
        if (total <= limit / 4 * 3) break
        total -= f.length()
        f.delete()
    }
}

/** Use the first 16 bytes of SHA-1 as a 32-digit hexadecimal identifier. */
internal fun hashId(text: String): String =
    MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
        .take(16).joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
