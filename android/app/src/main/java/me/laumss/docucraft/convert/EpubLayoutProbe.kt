package me.laumss.docucraft.convert

import java.io.File
import java.util.zip.ZipFile

object EpubLayoutProbe {
    private val cache = LinkedHashMap<String, Boolean>()

    @Synchronized
    fun isFixedLayout(path: String): Boolean {
        val file = File(path)
        if (!file.isFile) return false
        val key = "$path|${file.lastModified()}|${file.length()}"
        cache[key]?.let { return it }
        val fixed = runCatching { probe(file) }.getOrDefault(false)
        if (cache.size >= 64) cache.remove(cache.keys.first())
        cache[key] = fixed
        return fixed
    }

    private fun probe(file: File): Boolean = ZipFile(file).use { zip ->
        fun read(name: String, limit: Int = 512 * 1024): String? {
            val entry = zip.getEntry(name) ?: return null
            return zip.getInputStream(entry).use { input ->
                val bytes = input.readNBytesCompat(limit)
                String(bytes, Charsets.UTF_8)
            }
        }
        val container = read("META-INF/container.xml") ?: return false
        val opfPath = Regex("""full-path\s*=\s*["']([^"']+)["']""")
            .find(container)?.groupValues?.get(1) ?: return false
        val opf = read(opfPath) ?: return false
        val epub3 = Regex("""property\s*=\s*["']rendition:layout["'][^>]*>\s*pre-paginated""")
        val legacy = Regex("""name\s*=\s*["']fixed-layout["'][^>]*content\s*=\s*["']true["']""")
        epub3.containsMatchIn(opf) || legacy.containsMatchIn(opf)
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
