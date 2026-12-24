package me.laumss.docucraft.convert

import android.graphics.Bitmap
import android.media.ExifInterface
import me.laumss.docucraft.common.Dirs
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ComicImagePack {
    fun <T> use(inputs: List<String>, isCancelled: () -> Boolean, consume: (File) -> T): T {
        val archive = File.createTempFile("images-", ".zip", Dirs.work.apply { mkdirs() })
        try {
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                zip.setLevel(0)
                ImagePdfConverter.pages(inputs, isCancelled) { index, path ->
                    val ext = Modes.ext(path)
                    require(ext in Modes.images)
                    val rotate = ImagePdfConverter.readExifOrientation(path) > ExifInterface.ORIENTATION_NORMAL
                    val suffix = if (rotate || ext == "jpeg") "jpg" else ext
                    zip.putNextEntry(ZipEntry(String.format(Locale.ROOT, "%06d.%s", index+1, suffix)))
                    if (rotate) {
                        val source = requireNotNull(ImagePdfConverter.decodeForPage(path, 3200, 3200))
                        try { check(source.compress(Bitmap.CompressFormat.JPEG, 95, zip)) }
                        finally { source.recycle() }
                    } else File(path).inputStream().use { Dirs.copy(it, zip, isCancelled) }
                    zip.closeEntry()
                }
            }
            Dirs.checkActive(isCancelled)
            return consume(archive)
        } finally { archive.delete() }
    }
}
