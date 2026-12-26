package me.laumss.docucraft.ui.convert

import me.laumss.docucraft.common.Strings

import me.laumss.docucraft.convert.DocConverter
import me.laumss.docucraft.convert.ImagePdfConverter
import me.laumss.docucraft.settings.AppSettings
import org.json.JSONObject
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.SystemClock
import me.laumss.docucraft.common.AppLog as Log
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.ui.widgets.HcPanelBar
import com.facebook.react.bridge.ReactApplicationContext
import me.laumss.docucraft.host.EinkRefresh
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.widgets.HcWidgets
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Each successful bake owns a fresh image until its enclosing form is confirmed. */
internal class BackgroundEdit(
    val file: File, val tone: Int, val blackWhite: Boolean, val transparency: Int, val showLayout: Boolean,
) {
    fun saveSettings(ctx: Context) {
        AppSettings.store(ctx).edit()
            .putBoolean("showLayout", showLayout)
            .putInt("tone", tone)
            .putBoolean("blackWhite", blackWhite)
            .putInt("transparency", transparency)
            .apply()
    }

    fun discard() {
        if (!file.delete() && file.exists()) Log.w("BackgroundEdit", "Could not remove ${file.name}")
    }
}

/** Edit the page background image using a crop frame like Notipal's CropPanel. */
internal class BackgroundImageEditor(
    private val ctx: Context,
    private val handler: Handler,
    private val sourcePath: String,
    private val outputDir: File,
    private val pageOptions: JSONObject?,
    private val onSaved: (BackgroundEdit) -> Unit,
    private val onCancel: () -> Unit,
    private val onFailed: (String) -> Unit,
    initial: BackgroundEdit? = null,
) {
    private fun dp(v: Int) = HcScale.dp(ctx, v)
    private fun t(key: String, vararg args: Any): String = Strings.t(key, *args)

    /** Reuse the last confirmed settings for the next image. */
    private val prefs = AppSettings.store(ctx)
    private var toneLevel = initial?.tone ?: prefs.getInt("tone", 0).coerceIn(-TONE_MAX, TONE_MAX)
    private var blackWhite = initial?.blackWhite ?: prefs.getBoolean("blackWhite", false)
    private var transparency = initial?.transparency ?: prefs.getInt("transparency", 0).coerceIn(0, TRANSPARENCY_MAX)
    private var showLayout = initial?.showLayout ?: prefs.getBoolean("showLayout", true)
    private val invertPage = pageOptions?.optBoolean("whiteText") == true

    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        // Restore DocuCraft's thread identity before reading shared storage.
        Thread({ PluginIdentity.claim(); r.run() }, "hc-bg-editor").apply { isDaemon = true }
    }
    private lateinit var handle: HcPanelBar.Handle
    private lateinit var toneRow: LinearLayout
    private lateinit var transparencyRow: LinearLayout
    private lateinit var blackWhiteRow: LinearLayout
    private lateinit var layoutRow: LinearLayout
    private var cropView: CropView? = null
    private var preview: Preview? = null
    private var layoutSample: LayoutSample? = null
    @Volatile private var previewGen = 0
    @Volatile private var released = false
    private var saving = false
    private fun setDragRefresh(active: Boolean) {
        if (active) (ctx as? ReactApplicationContext)?.let { EinkRefresh.apply(it, cropView, EinkRefresh.MODE_A2, "bg-crop") }
        else EinkRefresh.reset("bg-crop")
    }

    private data class Tone(val level: Int, val blackWhite: Boolean, val transparency: Int) {
        /**
         * Map grayscale to pixels using gamma to adjust midtones while keeping black and white
         * fixed.
         */
        fun lut(invert: Boolean = false): IntArray {
            val gamma = 3.0.pow(level.toDouble() / TONE_MAX)
            val opacity = 1.0 - transparency / 100.0
            return IntArray(256) { i ->
                var v = 255.0 * (i / 255.0).pow(gamma)
                if (blackWhite) v = if (v < BLACK_WHITE_THRESHOLD) 0.0 else 255.0
                var out = (255.0 - opacity * (255.0 - v)).roundToInt().coerceIn(0, 255)
                if (invert) out = 255 - out
                (0xFF shl 24) or (out shl 16) or (out shl 8) or out
            }
        }
    }

    /** Transparent text overlay and the page region covered by the background. */
    private class LayoutSample(val layer: Bitmap, val region: Rect)

    private class Preview(val gray: ByteArray, val width: Int, val height: Int, val bitmap: Bitmap) {
        val pixels = IntArray(width * height)
        private var flat: ByteArray? = null

        /** Call only on a worker thread. */
        fun flattened(): ByteArray = flat ?: ByteArray(gray.size).also {
            flattenLighting(gray, width, height, it)
            flat = it
        }
    }

    private fun currentTone() = Tone(toneLevel, blackWhite, transparency)

    fun build(): View {
        handle = HcPanelBar.buildTabs(
            ctx = ctx,
            labels = emptyList(),
            onSelect = {},
            onClose = { cancel() },
            onAction = { confirm() },
            closeLabel = t("cancel"),
            actionLabel = t("confirm"),
            actionVisible = true,
        ).also {
            it.setSingleTitle(t("bg_editor_title"))
            it.setAction(t("confirm"), visible = true, enabled = false)
        }
        val crop = CropView().apply {
            setBackgroundColor(Color.parseColor("#E8E8E8"))
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        cropView = crop
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            addView(handle.view)
            addView(crop)
            addView(buildControls())
        }
        refreshControls()
        loadPreview()
        loadLayoutSample()
        return root
    }

    fun pause() = setDragRefresh(false)

    fun cancel() {
        if (!released) onCancel()
    }

    /** Call after detaching the page from its parent. */
    fun release() {
        if (released) return
        released = true
        previewGen++
        setDragRefresh(false)
        worker.shutdown()
        cropView?.clearImage()
        cropView = null
        preview?.bitmap?.recycle()
        preview = null
        layoutSample?.layer?.recycle()
        layoutSample = null
    }

    private fun buildControls(): View {
        toneRow = HcWidgets.textStepperRow(
            ctx, t("bg_tone"),
            { setTone(toneLevel - 1) },
            { setTone(toneLevel + 1) },
            { progress -> setTone((progress / TONE_PROGRESS_STEP).roundToInt() - TONE_MAX) },
        )
        transparencyRow = HcWidgets.textStepperRow(
            ctx, t("bg_transparency"),
            { setTransparency(transparency - TRANSPARENCY_STEP) },
            { setTransparency(transparency + TRANSPARENCY_STEP) },
            { progress ->
                val steps = (progress * TRANSPARENCY_MAX / 100f / TRANSPARENCY_STEP).roundToInt()
                setTransparency(steps * TRANSPARENCY_STEP)
            },
        )
        blackWhiteRow = HcWidgets.checkRow(ctx, t("bg_black_white")) {
            if (!saving) {
                blackWhite = !blackWhite
                refreshControls()
                schedulePreview()
            }
        }
        fun halfWidth(view: View, endGap: Int = 0) {
            view.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = endGap }
        }
        halfWidth(toneRow, dp(24))
        halfWidth(transparencyRow)
        layoutRow = HcWidgets.checkRow(ctx, t("bg_show_layout")) {
            showLayout = !showLayout
            refreshControls()
            cropView?.invalidate()
        }
        halfWidth(blackWhiteRow, dp(24))
        halfWidth(layoutRow)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            addView(View(ctx).apply {
                setBackgroundColor(Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(-1, HcScale.px(ctx, 1).coerceAtLeast(1))
            })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(28), dp(14), dp(28), dp(18))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(toneRow)
                    addView(transparencyRow)
                })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(blackWhiteRow)
                    addView(layoutRow)
                })
            })
        }
    }

    private fun setTone(level: Int) {
        if (saving) return
        val next = level.coerceIn(-TONE_MAX, TONE_MAX)
        val changed = next != toneLevel
        toneLevel = next
        refreshControls()
        if (changed) schedulePreview()
    }

    private fun setTransparency(percent: Int) {
        if (saving) return
        val next = percent.coerceIn(0, TRANSPARENCY_MAX)
        val changed = next != transparency
        transparency = next
        refreshControls()
        if (changed) schedulePreview()
    }

    private fun refreshControls() {
        HcWidgets.stepperValueLabel(toneRow)?.text = if (toneLevel > 0) "+$toneLevel" else "$toneLevel"
        HcWidgets.setStepperProgress(toneRow, ((toneLevel + TONE_MAX) * TONE_PROGRESS_STEP).roundToInt())
        HcWidgets.stepperValueLabel(transparencyRow)?.text = "$transparency%"
        HcWidgets.setStepperProgress(transparencyRow, transparency * 100 / TRANSPARENCY_MAX)
        HcWidgets.setCheckChecked(blackWhiteRow, blackWhite)
        HcWidgets.setCheckChecked(layoutRow, showLayout)
    }

    private fun loadPreview() {
        worker.execute {
            val started = SystemClock.elapsedRealtime()
            val result = runCatching {
                val bitmap = decodeUpright(sourcePath, PREVIEW_MAX_LONG)
                    ?: error(t("decode_image_failed", File(sourcePath).name))
                val gray = readGray(bitmap, 0, 0, bitmap.width, bitmap.height)
                val loaded = Preview(
                    gray, bitmap.width, bitmap.height,
                    Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888),
                )
                bitmap.recycle()
                loaded
            }
            Log.i(TAG, "preview ${File(sourcePath).name} ok=${result.isSuccess} " +
                "ms=${SystemClock.elapsedRealtime() - started} ${result.exceptionOrNull()?.message.orEmpty()}")
            handler.post {
                if (released) {
                    result.getOrNull()?.bitmap?.recycle()
                    return@post
                }
                result.fold(
                    onSuccess = {
                        preview = it
                        handle.setAction(t("confirm"), visible = true, enabled = true)
                        schedulePreview()
                    },
                    onFailure = { onFailed(it.message ?: t("unknown_error")) },
                )
            }
        }
    }

    /** Lay out the sample on a separate thread so preview controls remain responsive. */
    private fun loadLayoutSample() {
        val options = pageOptions ?: return
        Thread({
            PluginIdentity.claim()
            val started = SystemClock.elapsedRealtime()
            val sample = runCatching { renderLayoutSample(options) }
                .onFailure { Log.w(TAG, "layout sample failed: ${it.message}") }
                .getOrNull()
            Log.i(TAG, "layout sample ok=${sample != null} ${sample?.layer?.width}x${sample?.layer?.height} " +
                "ms=${SystemClock.elapsedRealtime() - started}")
            handler.post {
                if (released) {
                    sample?.layer?.recycle()
                } else if (sample != null) {
                    layoutSample = sample
                    cropView?.setLayoutSample(sample)
                }
            }
        }, "hc-bg-sample").apply { isDaemon = true }.start()
    }

    /** Process only the latest slider position and keep pixel access on this path. */
    private fun schedulePreview() {
        val target = preview ?: return
        if (released) return
        val gen = ++previewGen
        val tone = currentTone()
        worker.execute {
            if (gen != previewGen) return@execute
            val source = if (tone.blackWhite) target.flattened() else target.gray
            val lut = tone.lut(invertPage)
            val pixels = target.pixels
            for (i in pixels.indices) pixels[i] = lut[source[i].toInt() and 0xFF]
            handler.post {
                if (gen != previewGen || released) return@post
                target.bitmap.setPixels(pixels, 0, target.width, 0, 0, target.width, target.height)
                cropView?.setImage(target.bitmap)
            }
        }
    }

    private fun confirm() {
        if (saving || released || preview == null) return
        val crop = cropView?.cropFraction() ?: return
        saving = true
        handle.setAction(t("bg_saving"), visible = true, enabled = false)
        val tone = currentTone()
        val layout = showLayout
        worker.execute {
            if (released) return@execute
            val result = runCatching {
                BackgroundEdit(bake(crop,tone), tone.level, tone.blackWhite, tone.transparency, layout)
            }
            val posted = handler.post {
                if (released) {
                    result.getOrNull()?.discard()
                    return@post
                }
                saving = false
                result.fold(
                    onSuccess = onSaved,
                    onFailure = { onFailed(it.message ?: t("unknown_error")) },
                )
            }
            if (!posted) result.getOrNull()?.discard()
        }
    }

    /** A unique path keeps preview cancellation independent of existing backgrounds and cache keys. */
    private fun bake(crop: RectF, tone: Tone): File {
        val started = SystemClock.elapsedRealtime()
        val source = File(sourcePath)
        val decoded = decodeUpright(sourcePath, OUTPUT_MAX_LONG)
            ?: error(t("decode_image_failed", source.name))
        val left = (crop.left * decoded.width).roundToInt().coerceIn(0, decoded.width - 1)
        val top = (crop.top * decoded.height).roundToInt().coerceIn(0, decoded.height - 1)
        val right = (crop.right * decoded.width).roundToInt().coerceIn(left + 1, decoded.width)
        val bottom = (crop.bottom * decoded.height).roundToInt().coerceIn(top + 1, decoded.height)
        val width = right - left
        val height = bottom - top
        val gray = readGray(decoded, left, top, width, height)
        decoded.recycle()
        if (tone.blackWhite) flattenLighting(gray, width, height, gray)
        val lut = tone.lut()
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val row = IntArray(width)
            for (y in 0 until height) {
                val offset = y * width
                for (x in 0 until width) row[x] = lut[gray[offset + x].toInt() and 0xFF]
                output.setPixels(row, 0, width, 0, y, width, 1)
            }
            val base = source.nameWithoutExtension.ifBlank { "background" }
                .replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60)
            // Save bilevel output as PNG to avoid JPEG ringing around edges.
            val format = if (tone.blackWhite) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val extension = if (tone.blackWhite) "png" else "jpg"
            outputDir.mkdirs()
            val file = File.createTempFile("${base}_bg_", ".$extension", outputDir)
            var complete = false
            try {
                check(file.outputStream().use { output.compress(format, 95, it) }) { "write ${file.name}" }
                complete = true
            } finally {
                if (!complete) file.delete()
            }
            Log.i(TAG, "saved ${file.name} ${width}x$height ${file.length()}B $tone " +
                "ms=${SystemClock.elapsedRealtime() - started}")
            return file
        } finally {
            output.recycle()
        }
    }

    // Enable automatic full-screen refresh while dragging the crop frame and restore it after release.
    private enum class DragMode {
        MOVE, TOP, BOTTOM, LEFT, RIGHT,
        TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT,
    }

    /** Use a dashed crop frame with L-shaped handles at the four corners. */
    private inner class CropView : View(ctx) {
        private var image: Bitmap? = null
        private val imagePad = dp(48).toFloat()
        private val edgeHitZone = dp(40).toFloat()
        private val minCropSize = dp(50).toFloat()
        private val cornerArm = dp(28).toFloat()
        private val cornerWidth = dp(10).toFloat()
        private val cornerOutset = dp(4).toFloat()
        private val midCapLong = dp(28).toFloat()
        private val midCapShort = dp(10).toFloat()
        private val imageRect = RectF()
        private val cropBox = RectF()
        private val dragStartBox = RectF()
        private val capRect = RectF()
        private val cornerPath = Path()
        private val pageRect = RectF()
        private val sampleSource = Rect()
        private var sample: LayoutSample? = null
        private var dragMode: DragMode? = null
        private var dragStartX = 0f
        private var dragStartY = 0f

        private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val borderPaint = Paint().apply {
            color = Color.parseColor("#999999")
            style = Paint.Style.STROKE
            strokeWidth = dp(1).toFloat()
        }
        private val pageOutlinePaint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = dp(1).toFloat()
        }
        private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            pathEffect = DashPathEffect(floatArrayOf(dp(16).toFloat(), dp(10).toFloat()), 0f)
        }
        private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            strokeJoin = Paint.Join.MITER
        }
        private val loadingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textAlign = Paint.Align.CENTER
            textSize = dp(16).toFloat()
        }

        /** Start with the full image selected. Preserve the selection when replacing pixels. */
        fun setImage(bitmap: Bitmap) {
            val first = image == null
            image = bitmap
            if (first && width > 0 && height > 0) resetCropBox()
            invalidate()
        }

        fun setLayoutSample(value: LayoutSample) {
            sample = value
            sampleSource.set(value.region)
            invalidate()
        }

        fun clearImage() {
            image = null
            sample = null
        }

        /** Store normalized coordinates so the crop applies at both preview and output resolutions. */
        fun cropFraction(): RectF? {
            if (image == null || imageRect.width() <= 0f || imageRect.height() <= 0f) return null
            return RectF(
                ((cropBox.left - imageRect.left) / imageRect.width()).coerceIn(0f, 1f),
                ((cropBox.top - imageRect.top) / imageRect.height()).coerceIn(0f, 1f),
                ((cropBox.right - imageRect.left) / imageRect.width()).coerceIn(0f, 1f),
                ((cropBox.bottom - imageRect.top) / imageRect.height()).coerceIn(0f, 1f),
            )
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (image != null) resetCropBox()
        }

        private fun resetCropBox() {
            val bitmap = image ?: return
            val availableW = width - imagePad * 2f
            val availableH = height - imagePad * 2f
            val imageAspect = bitmap.width.toFloat() / bitmap.height
            val shownW: Float
            val shownH: Float
            if (imageAspect > availableW / availableH) {
                shownW = availableW
                shownH = availableW / imageAspect
            } else {
                shownH = availableH
                shownW = availableH * imageAspect
            }
            val left = (width - shownW) / 2f
            val top = (height - shownH) / 2f
            imageRect.set(left, top, left + shownW, top + shownH)
            cropBox.set(imageRect)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bitmap = image
            if (bitmap == null) {
                canvas.drawText(t("bg_loading"), width / 2f, height / 2f, loadingPaint)
                return
            }
            canvas.drawBitmap(bitmap, null, imageRect, imagePaint)
            canvas.drawRect(imageRect, borderPaint)
            drawLayoutSample(canvas)
            canvas.drawRect(cropBox, framePaint)
            drawCorner(canvas, cropBox.left, cropBox.top, -1, -1)
            drawCorner(canvas, cropBox.right, cropBox.top, 1, -1)
            drawCorner(canvas, cropBox.left, cropBox.bottom, -1, 1)
            drawCorner(canvas, cropBox.right, cropBox.bottom, 1, 1)
            drawMidCap(canvas, cropBox.centerX(), cropBox.top, horizontal = true)
            drawMidCap(canvas, cropBox.centerX(), cropBox.bottom, horizontal = true)
            drawMidCap(canvas, cropBox.left, cropBox.centerY(), horizontal = false)
            drawMidCap(canvas, cropBox.right, cropBox.centerY(), horizontal = false)
        }

        /** Match the core by scaling to cover the page and cropping excess around the center. */
        private fun drawLayoutSample(canvas: Canvas) {
            val current = sample ?: return
            if (!showLayout) return
            val aspect = sampleSource.width().toFloat() / sampleSource.height()
            val shownW = min(cropBox.width(), cropBox.height() * aspect)
            val shownH = shownW / aspect
            pageRect.set(
                cropBox.centerX() - shownW / 2f,
                cropBox.centerY() - shownH / 2f,
                cropBox.centerX() + shownW / 2f,
                cropBox.centerY() + shownH / 2f,
            )
            canvas.drawBitmap(current.layer, sampleSource, pageRect, imagePaint)
            if (cropBox.width() - shownW > 1f || cropBox.height() - shownH > 1f) {
                canvas.drawRect(pageRect, pageOutlinePaint)
            }
        }

        private fun drawCorner(canvas: Canvas, cx: Float, cy: Float, dx: Int, dy: Int) {
            val ox = cx + dx * cornerOutset
            val oy = cy + dy * cornerOutset
            cornerPath.reset()
            cornerPath.moveTo(ox, oy)
            cornerPath.lineTo(ox - dx * cornerArm, oy)
            cornerPath.lineTo(ox - dx * cornerArm, oy - dy * cornerWidth)
            cornerPath.lineTo(ox - dx * cornerWidth, oy - dy * cornerWidth)
            cornerPath.lineTo(ox - dx * cornerWidth, oy - dy * cornerArm)
            cornerPath.lineTo(ox, oy - dy * cornerArm)
            cornerPath.close()
            canvas.drawPath(cornerPath, handleFill)
            canvas.drawPath(cornerPath, handleStroke)
        }

        private fun drawMidCap(canvas: Canvas, cx: Float, cy: Float, horizontal: Boolean) {
            val w = if (horizontal) midCapLong else midCapShort
            val h = if (horizontal) midCapShort else midCapLong
            capRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            canvas.drawRect(capRect, handleFill)
            canvas.drawRect(capRect, handleStroke)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (image == null) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragMode = detectDragMode(event.x, event.y)
                    dragStartX = event.x
                    dragStartY = event.y
                    dragStartBox.set(cropBox)
                    return dragMode != null
                }
                MotionEvent.ACTION_MOVE -> {
                    val mode = dragMode ?: return false
                    setDragRefresh(true)
                    applyDrag(mode, event.x - dragStartX, event.y - dragStartY)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragMode = null
                    setDragRefresh(false)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun detectDragMode(x: Float, y: Float): DragMode? {
            val nearLeft = abs(x - cropBox.left) < edgeHitZone
            val nearRight = abs(x - cropBox.right) < edgeHitZone
            val nearTop = abs(y - cropBox.top) < edgeHitZone
            val nearBottom = abs(y - cropBox.bottom) < edgeHitZone
            return when {
                nearTop && nearLeft -> DragMode.TOP_LEFT
                nearTop && nearRight -> DragMode.TOP_RIGHT
                nearBottom && nearLeft -> DragMode.BOTTOM_LEFT
                nearBottom && nearRight -> DragMode.BOTTOM_RIGHT
                nearTop -> DragMode.TOP
                nearBottom -> DragMode.BOTTOM
                nearLeft -> DragMode.LEFT
                nearRight -> DragMode.RIGHT
                cropBox.contains(x, y) -> DragMode.MOVE
                else -> null
            }
        }

        private fun applyDrag(mode: DragMode, dx: Float, dy: Float) {
            val start = dragStartBox
            if (mode == DragMode.MOVE) {
                // Rounding can make right minus width slightly negative for a full-image crop.
                val left = max(imageRect.left, min(start.left + dx, imageRect.right - start.width()))
                val top = max(imageRect.top, min(start.top + dy, imageRect.bottom - start.height()))
                cropBox.set(left, top, left + start.width(), top + start.height())
                return
            }
            val movesLeft = mode == DragMode.LEFT || mode == DragMode.TOP_LEFT || mode == DragMode.BOTTOM_LEFT
            val movesRight = mode == DragMode.RIGHT || mode == DragMode.TOP_RIGHT || mode == DragMode.BOTTOM_RIGHT
            val movesTop = mode == DragMode.TOP || mode == DragMode.TOP_LEFT || mode == DragMode.TOP_RIGHT
            val movesBottom = mode == DragMode.BOTTOM || mode == DragMode.BOTTOM_LEFT || mode == DragMode.BOTTOM_RIGHT
            // Move only the dragged edge and stop at the image boundary.
            cropBox.set(
                if (movesLeft) max(imageRect.left, min(start.left + dx, start.right - minCropSize)) else start.left,
                if (movesTop) max(imageRect.top, min(start.top + dy, start.bottom - minCropSize)) else start.top,
                if (movesRight) min(imageRect.right, max(start.right + dx, start.left + minCropSize)) else start.right,
                if (movesBottom) min(imageRect.bottom, max(start.bottom + dy, start.top + minCropSize)) else start.bottom,
            )
        }
    }

    companion object {
        private const val TAG = "DocuCraftBgEditor"
        private const val TONE_MAX = 10
        private const val TONE_PROGRESS_STEP = 5f
        private const val TRANSPARENCY_MAX = 90
        private const val TRANSPARENCY_STEP = 5
        // Allow headroom beyond the maximum page length of 2560 pixels.
        private const val OUTPUT_MAX_LONG = 3200
        private const val PREVIEW_MAX_LONG = 1600

        // Use the same parameters as Notipal's bilevel text filter.
        private const val BLACK_WHITE_THRESHOLD = 200.0
        private const val BACKGROUND_DILATE_RADIUS = 3
        private const val BACKGROUND_BLUR_RADIUS = 4
        private const val BACKGROUND_FLOOR = 32
        // Choose the downsampling factor from the image size instead of using a fixed factor of eight.
        private const val BACKGROUND_LONG_SIDE = 256

        // Render a built-in page directly. The crop preview supplies the background.
        private fun renderLayoutSample(options: JSONObject): LayoutSample? {
            val width = options.getInt("pageWidth")
            val height = options.getInt("pageHeight")
            val page = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val spec = JSONObject(options.toString()).put("whiteText",false).put("backgroundPath","")
            if (DocConverter.nativePreviewText(spec.toString(),Strings.locale(),page) < 0) {
                page.recycle()
                return null
            }
            val ink = if (options.optBoolean("whiteText")) 0x00FFFFFF else 0
            val row = IntArray(width)
            for (y in 0 until height) {
                page.getPixels(row,0,width,0,y,width,1)
                for (x in row.indices) row[x] = ((255 - (row[x] and 0xFF)) shl 24) or ink
                page.setPixels(row,0,width,0,y,width,1)
            }
            val region = Rect(0, 0, width, height)
            if (options.optString("preset") == "note") {
                val percent = options.optInt("notePercent", 42)
                val side = options.optString("noteSide", "auto")
                when (if (side != "auto") side else if (height >= width) "bottom" else "right") {
                    "left" -> region.left = (width * percent + 50) / 100
                    "right" -> region.right = (width * (100 - percent) + 50) / 100
                    "top" -> region.top = (height * percent + 50) / 100
                    "bottom" -> region.bottom = (height * (100 - percent) + 50) / 100
                }
            }
            return LayoutSample(page, region)
        }

        private fun decodeUpright(path: String, maxLong: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val longSide = max(bounds.outWidth, bounds.outHeight)
            if (longSide <= 0) return null
            var sample = 1
            while (longSide / (sample * 2) >= maxLong) sample *= 2
            val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            val scale = maxLong.toFloat() / max(decoded.width, decoded.height)
            val fitted = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).roundToInt().coerceAtLeast(1),
                    (decoded.height * scale).roundToInt().coerceAtLeast(1),
                    true,
                ).also { if (it !== decoded) decoded.recycle() }
            } else {
                decoded
            }
            val extension = path.substringAfterLast('.', "").lowercase()
            if (extension != "jpg" && extension != "jpeg") return fitted
            val upright = ImagePdfConverter.applyExif(fitted, ImagePdfConverter.readExifOrientation(path))
            if (upright !== fitted) fitted.recycle()
            return upright
        }

        /** Match the core's stb_image luminance weights and composite transparent pixels on white. */
        private fun readGray(source: Bitmap, left: Int, top: Int, width: Int, height: Int): ByteArray {
            val gray = ByteArray(width * height)
            val row = IntArray(width)
            for (y in 0 until height) {
                source.getPixels(row, 0, width, left, top + y, width, 1)
                val offset = y * width
                for (x in 0 until width) {
                    val pixel = row[x]
                    val alpha = pixel ushr 24
                    val luma = (77 * ((pixel shr 16) and 0xFF) + 150 * ((pixel shr 8) and 0xFF) +
                        29 * (pixel and 0xFF)) shr 8
                    gray[offset + x] = ((luma * alpha + 255 * (255 - alpha)) / 255).toByte()
                }
            }
            return gray
        }

        /** Correct uneven lighting before thresholding by dilating and blurring the reduced image. */
        private fun flattenLighting(gray: ByteArray, width: Int, height: Int, output: ByteArray) {
            val cell = max(1, (max(width, height) + BACKGROUND_LONG_SIDE - 1) / BACKGROUND_LONG_SIDE)
            val smallW = (width + cell - 1) / cell
            val smallH = (height + cell - 1) / cell
            val sum = IntArray(smallW * smallH)
            val count = IntArray(smallW * smallH)
            for (y in 0 until height) {
                val smallRow = (y / cell) * smallW
                val offset = y * width
                for (x in 0 until width) {
                    val index = smallRow + x / cell
                    sum[index] += gray[offset + x].toInt() and 0xFF
                    count[index]++
                }
            }
            val paper = IntArray(sum.size) { if (count[it] > 0) sum[it] / count[it] else 255 }
            dilate(paper, smallW, smallH, BACKGROUND_DILATE_RADIUS)
            boxBlur(paper, smallW, smallH, BACKGROUND_BLUR_RADIUS)
            boxBlur(paper, smallW, smallH, BACKGROUND_BLUR_RADIUS)
            for (i in paper.indices) paper[i] = max(paper[i], BACKGROUND_FLOOR)

            val axisX = BilinearAxis(width, smallW, cell)
            val axisY = BilinearAxis(height, smallH, cell)
            for (y in 0 until height) {
                val row0 = axisY.index0[y] * smallW
                val row1 = axisY.index1[y] * smallW
                val fy = axisY.fraction[y]
                val offset = y * width
                for (x in 0 until width) {
                    val x0 = axisX.index0[x]
                    val x1 = axisX.index1[x]
                    val fx = axisX.fraction[x]
                    val upper = paper[row0 + x0] * (256 - fx) + paper[row0 + x1] * fx
                    val lower = paper[row1 + x0] * (256 - fx) + paper[row1 + x1] * fx
                    val level = max(1, (upper * (256 - fy) + lower * fy) shr 16)
                    val value = gray[offset + x].toInt() and 0xFF
                    output[offset + x] = min(255, (value * 255 + level / 2) / level).toByte()
                }
            }
        }

        private class BilinearAxis(fullLength: Int, smallLength: Int, cell: Int) {
            val index0 = IntArray(fullLength)
            val index1 = IntArray(fullLength)
            val fraction = IntArray(fullLength)

            init {
                for (i in 0 until fullLength) {
                    // Locate pixel centers in the reduced image in units of 1/256 pixel.
                    val position = max(0, (2 * i + 1 - cell) * 128 / cell)
                    var index = position shr 8
                    var part = position and 0xFF
                    if (index >= smallLength - 1) {
                        index = smallLength - 1
                        part = 0
                    }
                    index0[i] = index
                    index1[i] = min(smallLength - 1, index + 1)
                    fraction[i] = part
                }
            }
        }

        private fun dilate(image: IntArray, width: Int, height: Int, radius: Int) {
            val temporary = IntArray(image.size)
            for (y in 0 until height) {
                val offset = y * width
                for (x in 0 until width) {
                    var highest = 0
                    for (i in max(0, x - radius)..min(width - 1, x + radius)) highest = max(highest, image[offset + i])
                    temporary[offset + x] = highest
                }
            }
            for (x in 0 until width) {
                for (y in 0 until height) {
                    var highest = 0
                    for (i in max(0, y - radius)..min(height - 1, y + radius)) highest = max(highest, temporary[i * width + x])
                    image[y * width + x] = highest
                }
            }
        }

        private fun boxBlur(image: IntArray, width: Int, height: Int, radius: Int) {
            val temporary = IntArray(image.size)
            for (y in 0 until height) {
                val offset = y * width
                var sum = 0
                var count = 0
                for (i in 0..min(width - 1, radius)) {
                    sum += image[offset + i]
                    count++
                }
                for (x in 0 until width) {
                    temporary[offset + x] = sum / count
                    val add = x + radius + 1
                    val remove = x - radius
                    if (add < width) {
                        sum += image[offset + add]
                        count++
                    }
                    if (remove >= 0) {
                        sum -= image[offset + remove]
                        count--
                    }
                }
            }
            for (x in 0 until width) {
                var sum = 0
                var count = 0
                for (i in 0..min(height - 1, radius)) {
                    sum += temporary[i * width + x]
                    count++
                }
                for (y in 0 until height) {
                    image[y * width + x] = sum / count
                    val add = y + radius + 1
                    val remove = y - radius
                    if (add < height) {
                        sum += temporary[add * width + x]
                        count++
                    }
                    if (remove >= 0) {
                        sum -= temporary[remove * width + x]
                        count--
                    }
                }
            }
        }
    }
}
