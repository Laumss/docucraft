package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.widgets.choiceRow
import me.laumss.docucraft.ui.widgets.EinkEditText
import me.laumss.docucraft.ui.widgets.HcWidgets

/** Shared save/edit dialog for plugin windows without an Activity token. */
internal class SavePresetDialog(
    private val ctx: Context,
    sourceLabel: String,
    defaultName: String,
    private val onConfirm: (name: String, desc: String) -> Unit,
    private val onClose: () -> Unit,
    initialDesc: String = "",
    effects: List<String> = emptyList(),
    selectedEffect: Int = 0,
    onEffect: (Int) -> Unit = {},
    onDelete: (() -> Unit)? = null,
) {
    private fun dp(v: Int) = HcScale.dp(ctx, v)
    private fun px(v: Int) = HcScale.px(ctx, v)
    private fun sp(v: Float) = HcScale.sp(ctx, v)
    private fun t(key: String, vararg args: Any) = Strings.t(key, *args)

    companion object {
        fun defaultName(existing: Collection<String>): String {
            val used = existing.toSet()
            for (n in 1..(existing.size + 6)) {
                val candidate = Strings.t("preset_custom_n", n)
                if (candidate !in used) return candidate
            }
            return Strings.t("preset_custom_n", existing.size + 1)
        }
    }

    internal val nameInput: EditText
    internal val descInput: EditText
    internal val confirmButton: TextView

    private fun hideKeyboard() {
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun dismiss() {
        hideKeyboard()
        onClose()
    }

    private fun submit() {
        val name = nameInput.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) return
        val desc = descInput.text?.toString()?.trim().orEmpty()
        hideKeyboard()
        onConfirm(name, desc)
    }

    private fun makeInput(initial: String, hintText: String, ime: Int): EditText = EinkEditText(ctx).apply {
        isSingleLine = true
        setText(initial)
        setSelection(initial.length)
        if (hintText.isNotEmpty()) {
            hint = hintText
            setHintTextColor(Color.rgb(120, 120, 120))
        }
        textSize = sp(15.5f)
        setTextColor(Color.BLACK)
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = ime or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setPadding(dp(12), 0, dp(12), 0)
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(px(2).coerceAtLeast(1), Color.BLACK)
        }
    }

    val view: FrameLayout = object : FrameLayout(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = (MeasureSpec.getSize(widthMeasureSpec) - dp(40)).coerceAtLeast(0)
            getChildAt(0).layoutParams.width = minOf(dp(600), available)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = true
        setOnClickListener { dismiss() }

        // Match the rounded outline and layout of the paper style dialog.
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            HcWidgets.applyPanelCard(this)
        }

        card.addView(HcWidgets.panelTitle(ctx, t(if (onDelete == null) "preset_save_title" else "preset_edit_title")))
        card.addView(HcWidgets.divider(ctx))

        // Body
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(14), dp(28), dp(16))
        }
        if (onDelete == null) body.addView(TextView(ctx).apply {
            text = t("preset_copy_from", sourceLabel)
            textSize = sp(13.5f)
            setTextColor(Color.rgb(68, 68, 68))
            setPadding(0, 0, 0, dp(12))
        })

        fun fieldLabel(key: String, topDp: Int) = TextView(ctx).apply {
            text = t(key)
            textSize = sp(14.5f)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, dp(topDp), 0, dp(6))
        }

        nameInput = makeInput(defaultName, "", EditorInfo.IME_ACTION_NEXT)
        descInput = makeInput(initialDesc, t("preset_desc_hint"), EditorInfo.IME_ACTION_DONE).apply {
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    submit()
                    true
                } else false
            }
        }
        body.addView(fieldLabel("preset_name_label", 0))
        body.addView(nameInput, LinearLayout.LayoutParams(-1, dp(46)))
        body.addView(fieldLabel("preset_desc_label", 12))
        body.addView(descInput, LinearLayout.LayoutParams(-1, dp(46)))
        if (effects.isNotEmpty()) {
            body.addView(fieldLabel("preset_layout", 12))
            body.addView(choiceRow(ctx, effects, selectedEffect, onEffect))
        }
        card.addView(ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(body)
        }, LinearLayout.LayoutParams(-1, 0, 1f))

        // Footer
        card.addView(HcWidgets.divider(ctx))
        confirmButton = HcWidgets.textLink(ctx, t("preset_save_current")) { submit() }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(28)
        }
        fun syncConfirm() {
            val ok = !nameInput.text?.toString()?.trim().isNullOrEmpty()
            confirmButton.isEnabled = ok
            confirmButton.alpha = if (ok) 1f else 0.4f
        }
        nameInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = syncConfirm()
        })
        syncConfirm()

        card.addView(LinearLayout(ctx).apply {
            gravity = Gravity.END
            setPadding(dp(28), dp(10), dp(28), dp(12))
            if (onDelete != null) {
                addView(HcWidgets.textLink(ctx, t("delete")) { hideKeyboard(); onDelete() })
                addView(android.view.View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            }
            addView(HcWidgets.textLink(ctx, t("cancel")) { dismiss() })
            addView(confirmButton)
        })

        addView(card, FrameLayout.LayoutParams(dp(600), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            topMargin = dp(60)
            bottomMargin = dp(60)
        })
    }
}
