package me.laumss.docucraft

import android.app.Application
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.translate.BilingualSource
import me.laumss.docucraft.translate.Chapter
import me.laumss.docucraft.translate.TranslateScopePages
import me.laumss.docucraft.translate.Scope
import me.laumss.docucraft.convert.ConversionItem
import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.ui.convert.ParameterForm
import me.laumss.docucraft.ui.convert.PrimaryActions
import me.laumss.docucraft.ui.convert.ScopeSelection
import me.laumss.docucraft.ui.convert.bilingual
import me.laumss.docucraft.ui.convert.scopeOptions
import me.laumss.docucraft.ui.convert.primary
import org.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], manifest=Config.NONE, application=Application::class)
class ScopeInteractionTest {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup)
        (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    @Test fun translationFieldsAlignScopeWithLanguageAndKeepServiceBelowIt() {
        Strings.setLocale("zh")
        val ctx = RuntimeEnvironment.getApplication()
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val form = ParameterForm(ctx, content, { AppSettings() }, { _, _ -> })
        val item = ConversionItem(listOf("/books/a.pdf"), Mode.BILINGUAL_PDF)
        var probed = false
        form.primary(item.mode, item, PrimaryActions({}, {}, { probed = true }, {}, "Notipal"), LinearLayout(ctx), false)
        fun label(key: String) = content.labels().single { it.text == Strings.t(key) }
        val target = label("bi_target")
        val scope = label("bi_scope")
        val service = content.labels().single { it.text == "Notipal" }
        assertEquals(target.textSize, scope.textSize)
        assertEquals(target.typeface, scope.typeface)
        assertEquals(target.currentTextColor, scope.currentTextColor)
        assertEquals(target.paddingBottom, scope.paddingBottom)
        fun bounds(view: View) = android.graphics.Rect(0, 0, view.width, view.height).also {
            content.offsetDescendantRectToMyCoords(view, it)
        }
        for (width in listOf(720, 960)) {
            content.measure(View.MeasureSpec.makeMeasureSpec(form.dp(width), View.MeasureSpec.EXACTLY), 0)
            content.layout(0, 0, content.measuredWidth, content.measuredHeight)
            assertEquals(bounds(target).top, bounds(scope).top)
            assertTrue(bounds(target).right < bounds(scope).left)
            assertEquals(bounds(target).left, bounds(service).left)
            assertTrue(bounds(service).top > bounds(target).bottom)
            val options = listOf("bi_scope_whole", "bi_scope_sections", "bi_scope_pages").map { label(it) }
            assertTrue(options.all { bounds(it).left >= bounds(scope).left && it.lineCount == 1 })
            assertEquals(1, options.map { bounds(it).top }.distinct().size)
        }
        service.performClick()
        assertTrue(probed)
    }

    @Test fun onlyPdfSourcesOfferPageSelection() {
        val ctx = RuntimeEnvironment.getApplication()
        val form = ParameterForm(ctx,LinearLayout(ctx),{ AppSettings() },{ _,_ -> })
        for (ext in listOf("epub","txt","PDF")) {
            val item = ConversionItem(listOf("/books/a.$ext"),Mode.BILINGUAL_PDF)
            val group = form.scopeOptions(item,PrimaryActions({},{},{},{}))
            assertEquals(ext == "PDF",group.labels().any { it.text == Strings.t("bi_scope_pages") })
        }
    }

    @Test fun rangeInputRejectsInvalidPagesAndCombinesOverlaps() {
        var result: Scope? = null
        val sheet = ScopeSelection(RuntimeEnvironment.getApplication(), TranslateScopePages(emptyList()),
            10,true,Scope.Whole) { result = it }
        val input = all(sheet.view).filterIsInstance<android.widget.EditText>().single()
        for (bad in listOf("0","3-1","2,11","1-")) {
            input.setText(bad)
            assertFalse(sheet.view.labels().first { it.text.toString() == Strings.t("confirm") }.isEnabled)
        }
        input.setText("1-3，3、8")
        sheet.view.tap(Strings.t("confirm"))
        assertEquals(Scope.Pages(setOf(0,1,2,7)),result)
    }

    @Test fun selectedPagesLinkLivesInPreviewTools() {
        Strings.setLocale("zh")
        val ctx = RuntimeEnvironment.getApplication()
        val content = LinearLayout(ctx)
        val tools = LinearLayout(ctx)
        val form = ParameterForm(ctx,content,{ AppSettings() },{ _,_ -> })
        val item = ConversionItem(listOf("/books/a.pdf"),Mode.BILINGUAL_PDF,Scope.Pages(setOf(0,1)))
        var opened = false
        form.primary(item.mode,item,PrimaryActions({},{ opened = it },{},{}),tools,false)
        val summary = Strings.t("bi_scope_pages_picked",2,"1–2")
        assertTrue(content.labels().none { it.text.toString() == summary })
        tools.tap(summary)
        assertTrue(opened)
    }

    @Test fun scopeRadiosStayHorizontalAndReflectConfirmedSelection() {
        val ctx = RuntimeEnvironment.getApplication()
        val form = ParameterForm(ctx,LinearLayout(ctx),{ AppSettings() },{ _,_ -> })
        val item = ConversionItem(listOf("/books/a.pdf"),Mode.BILINGUAL_PDF,Scope.Pages(setOf(1)))
        val opened = mutableListOf<Boolean>()
        var changed: Scope? = null
        val group = form.scopeOptions(item,PrimaryActions({},{ opened.add(it) },{},{ changed = it.scope }))
        assertEquals(LinearLayout.HORIZONTAL,group.orientation)
        assertEquals(3,group.childCount)
        group.getChildAt(1).performClick()
        group.getChildAt(2).performClick()
        assertEquals(listOf(false,true),opened)
        assertEquals(listOf(false,false,true),(0..2).map { (group.getChildAt(it).tag as View).visibility == View.VISIBLE })
        group.getChildAt(0).performClick()
        assertEquals(Scope.Whole,changed)
    }

    @Test fun pageLinkSummarizesLocalizedRangesAndReopensPageSelection() {
        val ctx = RuntimeEnvironment.getApplication()
        val pages = (101..115 step 2).toSet() + (0..99)
        var pickPages: Boolean? = null
        fun summary(locale: String, selection: Set<Int>, expected: String): LinearLayout {
            Strings.setLocale(locale)
            val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val form = ParameterForm(ctx,content,{ AppSettings() },{ _,_ -> })
            val item = ConversionItem(listOf("/books/a.pdf"),Mode.BILINGUAL_PDF,Scope.Pages(selection))
            form.bilingual(Mode.BILINGUAL_PDF,item,PrimaryActions({},{ pickPages = it },{},{}))
            val label = all(content).filterIsInstance<TextView>().last()
            assertEquals(expected,label.text.toString())
            assertEquals(TextUtils.TruncateAt.END,label.ellipsize)
            return label.parent as LinearLayout
        }
        summary("zh",pages - 115,"已选 107 页：1–100、102、104、106、108、110、112、114")
        val link = summary("en",pages,"108 pages selected: 1–100, 102, 104, 106, 108, 110, 112, 114…")
        val arrow = link.getChildAt(1)
        link.measure(0,0)
        val width = link.measuredWidth - link.getChildAt(0).measuredWidth / 2
        link.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),0)
        link.layout(0,0,width,link.measuredHeight)
        assertTrue(arrow.width > 0 && arrow.right <= width)
        assertTrue(link.performClick())
        assertEquals(true,pickPages)
    }

    @Test fun expandSelectAndConfirmLastSubsection() {
        Strings.setLocale("en")
        val sections = JSONArray()
        val blocks = JSONArray()
        for (i in 0 until 450) {
            sections.put(JSONObject().put("title","Chapter $i").put("level",maxOf(1,i-445))
                .put("firstBlock",i).put("lastBlock",if (i>=446) 449 else i))
            blocks.put(JSONObject().put("text","block$i"))
        }
        val input = BilingualSource(File("."),JSONObject().put("sections",sections).put("blocks",blocks))
        var chosen: Scope? = null
        val view = ScopeSelection(RuntimeEnvironment.getApplication(),input.chapters,input.pages,false,Scope.Whole) { chosen=it }.view
        fun label(value: String) = all(view).filterIsInstance<TextView>().lastOrNull { it.text.toString()==value }
        fun tap(value: String) {
            var target: View = requireNotNull(label(value)) { value }
            while (!target.isClickable) target = target.parent as View
            assertTrue(target.performClick())
        }
        assertTrue(all(view).first { it.contentDescription == Strings.t("picker_last_page") }.performClick())
        assertNull(label("Chapter 449"))
        tap("+")
        tap("+")
        tap("Chapter 449")
        tap(Strings.t("confirm"))
        assertEquals(listOf(449),input.select(requireNotNull(chosen)))
    }

    @Test fun singleSelectFinishesOnFirstTap() {
        Strings.setLocale("en")
        val app = RuntimeEnvironment.getApplication()
        var chosen: Scope? = null
        val chapters = TranslateScopePages(List(5) { Chapter("Part $it",1,it,it) })
        val sheet = ScopeSelection(app,chapters,0,false,Scope.Sections(setOf(0)),single = true) { chosen = it }
        assertTrue(sheet.view.labels().none { it.text.toString() == Strings.t("confirm") })
        sheet.view.tap("Part 2")
        assertEquals(Scope.Sections(setOf(2)),chosen)
        val pages = ScopeSelection(app,TranslateScopePages(emptyList()),40,true,Scope.Pages(setOf(0)),single = true) {
            chosen = it
        }
        pages.view.tap("12")
        assertEquals(Scope.Pages(setOf(11)),chosen)
    }
}
