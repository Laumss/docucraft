package me.laumss.docucraft.ui.print

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import java.io.File
import kotlin.math.roundToInt
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.picker.HcPickerCells
import me.laumss.docucraft.ui.widgets.HcSelectionMark
import me.laumss.docucraft.ui.widgets.HcWidgets

/** Expand the top strip to show documents included in this print job. */
internal class PrintDocumentScopeSheet(
    private val ctx: Context,
    parent: FrameLayout,
    private val onAdd: () -> Unit,
    private val onOpen: (String) -> Unit,
    private val onToggle: (String) -> Unit,
    private val loadCover: (String, ImageView, Int) -> Unit,
) {
    data class Item(val path: String, val name: String, val selected: Int, val total: Int, val included: Boolean)

    private fun dp(value: Int) = HcScale.dp(ctx, value)
    private fun px(value: Int) = HcScale.px(ctx, value)
    private val strip = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val scroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        setPadding(dp(28), dp(20), dp(28), dp(22))
        clipToPadding = false
        addView(strip)
    }
    private val overlay = FrameLayout(ctx).apply {
        visibility = View.GONE
        setOnClickListener { dismiss() }
    }
    private val previous: View
    private val next: View

    init {
        val sheet = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            isClickable = true
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(28), dp(10), dp(16), dp(10))
        }
        header.addView(HcWidgets.colHeader(ctx, Strings.t("print_document_scope")).apply {
            setPadding(0, 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // Place the add-document label on the left and the plus icon on the right.
        header.addView(HcWidgets.plusLink(ctx, Strings.t("add_note_or_doc")) {
            dismiss()
            onAdd()
        })
        previous = HcWidgets.chevronButton(ctx, left = true, Strings.t("print_scope_previous")) { page(-1) }
        next = HcWidgets.chevronButton(ctx, left = false, Strings.t("print_scope_next")) { page(1) }
        header.addView(previous, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(16) })
        header.addView(next, LinearLayout.LayoutParams(dp(44), dp(44)))
        sheet.addView(header)
        sheet.addView(HcWidgets.divider(ctx))
        sheet.addView(scroll)
        sheet.addView(View(ctx).apply { setBackgroundColor(Color.BLACK) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(6)))
        overlay.addView(sheet, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        parent.addView(overlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> refreshArrows() }
    }

    val isShowing: Boolean get() = overlay.visibility == View.VISIBLE

    fun show(items: List<Item>, activePath: String?) {
        update(items, activePath)
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
    }

    fun dismiss() { overlay.visibility = View.GONE }

    private fun page(direction: Int) {
        scroll.scrollBy(direction * (scroll.width - dp(56)).coerceAtLeast(dp(140)), 0)
    }

    fun update(items: List<Item>, activePath: String?) {
        val offset = scroll.scrollX
        strip.removeAllViews()
        val scale = HcScale.canvasScale(ctx)
        val width = px(300)
        val height = (width * HcPickerCells.COVER_ASPECT).roundToInt()
        val badgeInset = (HcPickerCells.SELECTION_BADGE_INSET * scale).roundToInt()
        val badgeSize = (HcPickerCells.SELECTION_BADGE_SIZE * scale).roundToInt()
        items.forEachIndexed { index, item ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    if (index > 0) marginStart = px(40)
                }
            }
            val cover = FrameLayout(ctx)
            val frame = HcPickerCells.FileCardView(
                ctx, scale, item.path.substringAfterLast('.').lowercase(java.util.Locale.ROOT), item.included,
            ).apply {
                setOnClickListener { dismiss(); onOpen(item.path) }
            }
            val image = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            frame.addView(image, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            cover.addView(frame, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            // Align the checkbox with the file card's selection mark.
            cover.addView(HcSelectionMark(ctx).apply { checked = item.included },
                FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.TOP or Gravity.START).apply {
                    leftMargin = badgeInset
                    topMargin = badgeInset
                })
            // Expand the touch target beyond the 58-unit checkbox.
            val hit = badgeInset * 2 + badgeSize + px(30)
            cover.addView(View(ctx).apply {
                contentDescription = Strings.t("print_scope_toggle", item.name)
                setOnClickListener { onToggle(item.path) }
            }, FrameLayout.LayoutParams(hit, hit, Gravity.TOP or Gravity.START))
            card.addView(cover, LinearLayout.LayoutParams(width, height))
            val title = File(item.name).nameWithoutExtension.ifBlank { item.name }
            val detail = Strings.t("source_selected", if (item.included) item.selected else 0, item.total)
            card.addView(HcPickerCells.metaBlock(ctx, title, detail, folder = false))
            // Mark the document being edited with a black bar beneath its card.
            card.addView(View(ctx).apply {
                setBackgroundColor(Color.BLACK)
                visibility = if (item.path == activePath) View.VISIBLE else View.INVISIBLE
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(6)).apply {
                topMargin = px(14)
            })
            strip.addView(card)
            if (item.total > 0) loadCover(item.path, image, width)
        }
        scroll.post { scroll.scrollTo(offset, 0); refreshArrows() }
    }

    private fun refreshArrows() {
        val back = scroll.canScrollHorizontally(-1)
        val forward = scroll.canScrollHorizontally(1)
        // Hide the arrows when the list fits on one screen.
        val visibility = if (back || forward) View.VISIBLE else View.GONE
        previous.visibility = visibility
        next.visibility = visibility
        HcWidgets.setDrawnEnabled(previous, back)
        HcWidgets.setDrawnEnabled(next, forward)
    }
}
