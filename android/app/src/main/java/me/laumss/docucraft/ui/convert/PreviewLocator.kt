package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.PreviewOutline
import me.laumss.docucraft.convert.PreviewPosition
import me.laumss.docucraft.host.HcScale

/** The next page; past a unit's [pages] the first page of the next unit; null at the end. */
internal fun PreviewOutline.next(at: PreviewPosition, pages: Int): PreviewPosition? = when {
    at.page == PreviewPosition.LAST_PAGE ->
        if (at.unit + 1 < units.size) PreviewPosition(at.unit + 1, 0) else null
    at.page >= 0 && at.page + 1 < pages -> at.copy(page = at.page + 1)
    at.unit + 1 < units.size -> PreviewPosition(at.unit + 1, 0)
    else -> null
}

/** The previous page; before a unit's first page the last page of the previous unit; null at the start. */
internal fun PreviewOutline.previous(at: PreviewPosition, pages: Int = 1): PreviewPosition? = when {
    at.page == PreviewPosition.LAST_PAGE -> when {
        pages > 1 -> at.copy(page = pages - 2)
        at.unit > 0 -> PreviewPosition(at.unit - 1, PreviewPosition.LAST_PAGE)
        else -> null
    }
    at.page > 0 -> at.copy(page = at.page - 1)
    at.unit > 0 -> PreviewPosition(at.unit - 1, PreviewPosition.LAST_PAGE)
    else -> null
}

/** Show the chapter title and current page or page range within the chapter. */
internal fun PreviewOutline.label(
    at: PreviewPosition,
    pages: Int,
    pdf: Boolean = true,
    secondUnit: Int = -1,
    secondPage: Int = 0,
): String = when {
    pages == Int.MAX_VALUE && secondUnit <= at.unit -> {
        val name = if (this.pages && pdf) Strings.t("preview_page", at.unit + 1)
            else units[at.unit].title.ifBlank { Strings.t("preview_chapter_n", at.unit + 1) }
        if (secondUnit == at.unit && secondPage > at.page) "$name · ${at.page + 1}–${secondPage + 1}"
        else "$name · ${at.page + 1}"
    }
    !this.pages -> {
        val name = units[at.unit].title.ifBlank { Strings.t("preview_chapter_n", at.unit + 1) }
        if (secondUnit > at.unit && secondUnit in units.indices) {
            val next = units[secondUnit].title.ifBlank { Strings.t("preview_chapter_n", secondUnit + 1) }
            "$name · ${at.page + 1} – $next · ${secondPage + 1}"
        } else if (secondUnit == at.unit && secondPage > at.page) "$name · ${at.page + 1}–${secondPage + 1}/$pages"
        else "$name · ${at.page + 1}/$pages"
    }
    pdf && pagesPerUnit > 1 -> {
        val first = at.unit * pagesPerUnit + 1
        val last = minOf((maxOf(at.unit, secondUnit) + 1) * pagesPerUnit, sourcePages)
        if (last > first) Strings.t("preview_page_range", first, last) else Strings.t("preview_page", first)
    }
    pdf -> when {
        secondUnit > at.unit -> Strings.t("preview_page_range", at.unit + 1, secondUnit + 1)
        // A source page laid out into several pages (reflow, bilingual): the page within it as well.
        pages > 1 -> {
            val source = Strings.t("preview_page", at.unit + 1)
            if (secondUnit == at.unit && secondPage > at.page) "$source · ${at.page + 1}–${secondPage + 1}/$pages"
            else "$source · ${at.page + 1}/$pages"
        }
        else -> Strings.t("preview_page", at.unit + 1)
    }
    else -> {
        if (secondUnit > at.unit) "${at.unit + 1}–${secondUnit + 1}/${units.size}"
        else "${at.unit + 1}/${units.size}"
    }
}

/** Compact clickable page/chapter label under the preview; page-turn arrows sit to the left and right of the thumbnail. */
internal class PreviewLocator(private val ctx: Context, private val go: (PreviewPosition) -> Unit, pick: () -> Unit) {
    private val title = TextView(ctx).apply {
        textSize = HcScale.sp(ctx, 14.5f)
        setTextColor(Color.BLACK)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        val padX = HcScale.dp(ctx, 3)
        val padY = HcScale.dp(ctx, 4)
        setPadding(padX, padY, padX, padY)
        setOnClickListener { pick() }
    }

    val view = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    fun bind(outline: PreviewOutline, at: PreviewPosition, pages: Int, pdf: Boolean = true,
             secondUnit: Int = -1, secondPage: Int = 0) {
        title.text = outline.label(at, pages, pdf, secondUnit, secondPage)
    }
}
