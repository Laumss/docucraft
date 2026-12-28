package me.laumss.docucraft

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import me.laumss.docucraft.common.Strings
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import com.facebook.react.bridge.BridgeReactContext
import me.laumss.docucraft.host.PanelHost
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.ui.settings.SettingsPanel
import me.laumss.docucraft.ui.widgets.FineTuneSection
import me.laumss.docucraft.ui.widgets.HcPanelBar
import me.laumss.docucraft.ui.widgets.HcWidgets
import me.laumss.docucraft.ui.widgets.choiceRow
import org.robolectric.Shadows.shadowOf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelWidgetsTest {
    @Test fun exportPreferencesSaveImmediately() {
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        try {
            val root = mount(SettingsPanel(ctx, host, PanelHost.DOCUMENT))
            fun saved() = org.json.JSONObject(me.laumss.docucraft.settings.AppSettings.load(ctx).encode())
                .getJSONObject("general")
            assertFalse(saved().getBoolean("multiDocument"))
            root.tap(Strings.t("settings_name_original"))
            root.tap(Strings.t("settings_folder_export"))
            root.tap(Strings.t("settings_multi_document"))
            assertEquals("ORIGINAL", saved().getString("exportName"))
            assertTrue(saved().getBoolean("exportFolder"))
            assertTrue(saved().getBoolean("multiDocument"))
            root.tap(Strings.t("settings_multi_document"))
            assertFalse(saved().getBoolean("multiDocument"))
        } finally {
            host.invalidate()
        }
    }
    @Test fun actionLabelIsDrawnWithinTheRightEdgeOnDarkHeader() {
        Strings.setLocale("en")
        val context = RuntimeEnvironment.getApplication()
        val header = HcPanelBar.buildTabs(context, emptyList(), {}, {}, {},
            actionLabel = Strings.t("confirm"), actionVisible = true)
        header.setSingleTitle("Preview")
        val root = FrameLayout(context)
        root.addView(header.view)
        root.measure(View.MeasureSpec.makeMeasureSpec(1536, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(220, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1536, 220)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bitmap))
            val action = header.actionButton
            var ink = 0
            for (y in 0 until action.height) for (x in action.left until action.right) {
                if (bitmap.getPixel(x, y) == Color.WHITE) ink++
            }
            assertTrue("Only $ink visible label pixels in the action area", ink > 40)
        } finally {
            bitmap.recycle()
        }
    }

    private fun <T : View> View.all(type: Class<T>): List<T> = when {
        type.isInstance(this) -> listOf(type.cast(this)!!)
        this is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).all(type) }
        else -> emptyList()
    }

    @Test fun stepperReportsTrackingStartAndStop() {
        val ctx = RuntimeEnvironment.getApplication()
        val events = mutableListOf<Boolean>()
        val row = HcWidgets.textStepperRow(ctx, "x", {}, {}, {}, onTracking = { events += it })
        val bar = row.all(SeekBar::class.java).single()
        val listener = shadowOf(bar).onSeekBarChangeListener
        listener.onStartTrackingTouch(bar)
        listener.onStopTrackingTouch(bar)
        assertEquals(listOf(true, false), events)
    }

    @Test fun choiceRowMarksOnlySelected() {
        val ctx = RuntimeEnvironment.getApplication()
        var picked = -1
        val row = choiceRow(ctx, listOf("A", "B", "C", "D"), 1) { picked = it }
        val items = row.all(TextView::class.java)
        assertEquals(listOf(false, true, false, false), items.map { it.isSelected })
        assertTrue(items[1].typeface?.isBold == true)
        assertTrue(items[1].paint.isUnderlineText)
        assertFalse(items[0].paint.isUnderlineText || items[0].typeface?.isBold == true)
        assertEquals(listOf("A", "B", "C", "D"), items.map { it.contentDescription })
        items[2].performClick()
        assertEquals(2, picked)
    }

    @Test fun fineTuneBadgeAndReset() {
        Strings.setLocale("zh")
        val ctx = RuntimeEnvironment.getApplication()
        var toggled: Boolean? = null
        val closed = FineTuneSection(ctx, expanded = false, modified = 0, { toggled = it }, {})
        val closedText = closed.view.labels().map { it.text.toString() }
        assertTrue(Strings.t("fine_tune_default") in closedText)
        assertFalse(Strings.t("fine_tune_reset") in closedText)
        assertEquals(View.GONE, closed.body.visibility)
        closed.view.tap(Strings.t("fine_tune"))
        assertEquals(true, toggled)
        var reset = false
        val open = FineTuneSection(ctx, expanded = true, modified = 2, {}, { reset = true })
        assertTrue(open.view.labels().any { it.text.toString() == Strings.t("fine_tune_modified", 2) })
        assertEquals("已调 2 项", Strings.t("fine_tune_modified", 2))
        open.view.tap(Strings.t("fine_tune_reset"))
        assertTrue(reset)
    }

    @Test fun settingsHasNoDividers() {
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = SettingsPanel(ctx, host, PanelHost.DOCUMENT)
        try {
            val root = mount(panel)
            val divider = Color.parseColor("#555555")
            assertTrue(root.all(View::class.java).none {
                (it.background as? android.graphics.drawable.ColorDrawable)?.color == divider &&
                    it.layoutParams?.height == 1
            })
        } finally {
            host.invalidate()
        }
    }

    @Test fun aboutShowsAcknowledgements() {
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = SettingsPanel(ctx, host, PanelHost.DOCUMENT)
        try {
            val root = mount(panel)
            root.tap(Strings.t("settings_tab_about"))
            val texts = root.labels().map { it.text.toString() }
            assertTrue(texts.contains(Strings.t("about_thanks_title")))
            assertTrue(texts.contains("PrettyAct1381"))
            assertTrue(texts.contains("No_Ratio_2483"))
            assertTrue(texts.contains("🌜WM🌛"))
            assertTrue(texts.contains(Strings.t("about_thanks_prettyact")))
            assertTrue(texts.contains(Strings.t("about_thanks_noratio")))
            assertTrue(texts.contains(Strings.t("about_thanks_wm")))
            assertTrue(texts.contains(Strings.t("about_samples_title")))
            assertTrue(texts.contains(Strings.t("about_sample_paper_title")))
            assertTrue(texts.contains(Strings.t("about_sample_comic_title")))
            assertTrue(texts.contains(Strings.t("about_license_title")))
            assertTrue(texts.contains(Strings.t("about_mupdf_title")))
            assertTrue(texts.contains(Strings.t("about_mupdf_desc")))
        } finally {
            host.invalidate()
        }
    }
}
