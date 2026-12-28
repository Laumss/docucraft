package me.laumss.docucraft

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.PanelHost
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.ui.convert.ConversionPanel
import me.laumss.docucraft.ui.picker.PickerFormats
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors

class StandaloneActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var panel: ConversionPanel
    private data class Pick(val types: Set<String>, val max: Int, val font: Boolean, val done: (List<String>) -> Unit)
    private data class Save(val file: File, val done: () -> Unit)
    private var input: Pick? = null
    private var output: Save? = null
    val picking get() = input != null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        System.loadLibrary("docucraft_jni")
        Dirs.attach(this)
        Dirs.init(null)
        io.execute { trimImports(File(cacheDir, "input")) }
        val host = PanelSurfaceHost(this)
        setContentView(host.surface)
        host.surface.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        panel = ConversionPanel(this, host, PanelHost.NOTE)
        panel.show(currentFile = "")
    }

    override fun onResume() {
        super.onResume()
        panel.setForegroundActive(true)
    }

    override fun onPause() {
        panel.setForegroundActive(false)
        super.onPause()
    }

    override fun onDestroy() {
        panel.hide(false)
        panel.dispose()
        io.shutdownNow()
        super.onDestroy()
    }

    fun cancelPick() { input = null }

    fun pick(types: Set<String>, max: Int, font: Boolean, done: (List<String>) -> Unit) {
        if (picking || output != null) return
        input = Pick(types, max, font, done)
        launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, max > 1)
        }, OPEN)
    }

    fun save(file: File, done: () -> Unit) {
        output = Save(file, done)
        launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            type = if (file.extension == "pdf") "application/pdf" else "application/vnd.comicbook+zip"
            putExtra(Intent.EXTRA_TITLE, file.name)
        }, SAVE)
    }

    private fun launch(intent: Intent, code: Int) {
        try {
            startActivityForResult(intent.addCategory(Intent.CATEGORY_OPENABLE), code)
        } catch (error: Exception) {
            if (code == OPEN) cancelPick() else finishSave()
            report(error)
        }
    }

    private fun finishSave() {
        val previous = output
        output = null
        previous?.done?.invoke()
    }

    private fun report(error: Throwable) {
        Toast.makeText(this, error.message ?: Strings.t("unknown_error"), Toast.LENGTH_LONG).show()
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (result != RESULT_OK || data == null) {
            if (code == OPEN) cancelPick() else if (code == SAVE) finishSave()
            return
        }
        when (code) {
            OPEN -> {
                val request = input ?: return
                val clip = data.clipData
                val uris = if (clip == null) listOfNotNull(data.data)
                    else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                io.execute {
                    val resultPaths = runCatching { importFiles(request, uris) }
                    runOnUiThread {
                        if (isDestroyed || request !== input) return@runOnUiThread
                        input = null
                        resultPaths.onSuccess(request.done).onFailure(::report)
                    }
                }
            }
            SAVE -> {
                val request = output ?: return
                val target = data.data
                io.execute {
                    val saved = runCatching {
                        require(target != null && target.scheme == "content")
                        request.file.inputStream().use { src ->
                            checkNotNull(contentResolver.openOutputStream(target, "wt")).use { dst ->
                                Dirs.copy(src, dst) { Thread.currentThread().isInterrupted }
                            }
                        }
                    }
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        finishSave()
                        saved.onSuccess {
                            Toast.makeText(this, Strings.t("done"), Toast.LENGTH_SHORT).show()
                        }.onFailure { error ->
                            AlertDialog.Builder(this).setMessage(error.message ?: Strings.t("unknown_error"))
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(android.R.string.ok) { _, _ -> save(request.file) {} }.show()
                        }
                    }
                }
            }
        }
    }

    private fun importFiles(request: Pick, uris: List<Uri>): List<String> {
        val hint = Strings.t("need_doc_or_image")
        require(uris.size in 1..request.max) { hint }
        val base = if (request.font) File(filesDir, "fonts") else File(cacheDir, "input")
        base.mkdirs()
        val folder = Files.createTempDirectory(base.toPath(), "pick-").toFile()
        try {
            return uris.map { uri ->
                require(uri.scheme == "content") { hint }
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                val clean = checkedName(name, request.types, uris.size) ?: error(hint)
                val file = Dirs.available(File(folder, clean))
                checkNotNull(contentResolver.openInputStream(uri)).use { src ->
                    file.outputStream().use { dst -> Dirs.copy(src, dst) { Thread.currentThread().isInterrupted } }
                }
                file.path
            }
        } catch (error: Exception) {
            folder.deleteRecursively()
            throw error
        }
    }

    private companion object {
        const val OPEN = 10
        const val SAVE = 11
    }
}

internal fun checkedName(name: String?, types: Set<String>, count: Int): String? {
    if (name.isNullOrBlank() || name.any { it == '/' || it == '\\' || it.isISOControl() }) return null
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext !in types || (count > 1 && ext !in PickerFormats.images)) return null
    return name
}

// Remove expired imports only. Fonts and saved documents live elsewhere.
internal fun trimImports(root: File) {
    val cutoff = System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(2)
    root.listFiles()?.filter { it.name.startsWith("pick-") && it.isDirectory && it.lastModified() in 1 until cutoff }
        ?.forEach { it.deleteRecursively() }
}
