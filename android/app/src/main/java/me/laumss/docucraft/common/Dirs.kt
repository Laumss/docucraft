package me.laumss.docucraft.common

import android.content.Context
import java.io.*
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference

object Dirs {
    const val OWN_DIR = "me.laumss.docucraft"
    private var fallback = File(System.getProperty("java.io.tmpdir") ?: ".", "$OWN_DIR/work")
    @Volatile var work = fallback
        private set
    fun files(ctx: Context) = File(ctx.applicationContext.filesDir, OWN_DIR)
    fun cacheRoot(ctx: Context) = File(ctx.applicationContext.cacheDir, OWN_DIR)
    fun cache(ctx: Context, name: String) = File(cacheRoot(ctx), name)
    fun workFile(name: String) = File(work.apply { mkdirs() }, name)
    fun attach(ctx: Context) {
        fallback = File(files(ctx), "work")
        work = fallback
    }
    fun init(pluginDir: String?) {
        val dir = pluginDir?.takeIf(String::isNotBlank)?.let { File(it, "$OWN_DIR/work") }
        work = (dir?.takeIf { runCatching { it.mkdirs() || it.isDirectory }.getOrDefault(false) } ?: fallback)
            .apply { mkdirs() }
    }

    fun checkActive(cancelled: () -> Boolean) {
        if (cancelled()) throw CancellationException("cancelled")
    }
    fun copy(input: InputStream, output: OutputStream, cancelled: () -> Boolean) {
        val bytes = ByteArray(128 * 1024)
        while (true) {
            checkActive(cancelled)
            val n = input.read(bytes)
            if (n < 0) break
            output.write(bytes, 0, n)
        }
        checkActive(cancelled)
    }

    /** Never overwrite a user file. The final non-replacing move is on one volume. */
    fun publish(dest: File, isCancelled: () -> Boolean = { false }, write: (File) -> Unit) {
        checkActive(isCancelled)
        if (dest.exists()) throw java.nio.file.FileAlreadyExistsException(dest.name)
        val dir = Files.createTempDirectory(work.apply { mkdirs() }.toPath(), "publish-").toFile()
        try {
            val staged = File(dir, dest.name)
            write(staged)
            checkActive(isCancelled)
            check(staged.isFile && staged.length() > 0) { "Empty output" }
            transfer(staged, dest, isCancelled) {
                if (isPublic(dest)) {
                    val checkAccess = publicWriteAccessRef.get()
                        ?: throw SecurityException(Strings.t("perm_file_delete"))
                    checkAccess.verify(isCancelled)
                }
            }
        } finally {
            if (!dir.deleteRecursively()) AppLog.w("Dirs", "Could not remove " + dir.path)
        }
    }

    // Installed only while the host is alive. A missing host cannot authorize shared storage.
    internal fun interface PublicWriteAccess {
        fun verify(cancelled: () -> Boolean)
    }

    internal val publicWriteAccessRef = AtomicReference<PublicWriteAccess?>()

    internal fun isPublic(file: File): Boolean {
        val path = file.absolutePath
        return path.startsWith("/storage/") || path.startsWith("/sdcard/") || path.startsWith("/mnt/")
    }

    class CleanupFailure(file: File, cause: Throwable) :
        IOException("Could not remove incomplete output " + file.absolutePath, cause)

    internal fun transfer(
        staged: File, dest: File, cancelled: () -> Boolean, authorize: () -> Unit,
    ) {
        checkActive(cancelled)
        authorize()
        checkActive(cancelled)
        val parent = requireNotNull(dest.absoluteFile.parentFile)
        parent.mkdirs()
        val transfer = File.createTempFile(".docucraft-", ".part", parent)
        try {
            staged.inputStream().use { src -> transfer.outputStream().use { copy(src, it, cancelled) } }
            check(transfer.length() == staged.length())
            checkActive(cancelled)
            Files.move(transfer.toPath(), dest.toPath())
        } catch (failure: Throwable) {
            try {
                Files.deleteIfExists(transfer.toPath())
            } catch (cleanup: Throwable) {
                throw CleanupFailure(transfer, cleanup).apply { addSuppressed(failure) }
            }
            throw failure
        }
    }

    fun available(file: File): File {
        if (!file.exists()) return file
        val suffix = file.extension.let { if (it.isEmpty()) "" else ".$it" }
        return generateSequence(1) { it + 1 }.map {
            File(file.parent, "${file.nameWithoutExtension}_$it$suffix")
        }.first { !it.exists() }
    }
}
