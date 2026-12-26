package me.laumss.docucraft.ui.print

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.print.IppPrintClient
import me.laumss.docucraft.print.IppPrinterDiscovery
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.ui.widgets.EinkEditText
import me.laumss.docucraft.ui.widgets.HcScrollHost
import me.laumss.docucraft.ui.widgets.HcWidgets

class PrinterSelectDialog(
    private val ctx: Context,
    private val parent: FrameLayout,
) {
    private var overlay: FrameLayout? = null
    private var printerContainer: LinearLayout? = null
    private var scrollHost: HcScrollHost? = null
    private var printBtn: TextView? = null
    private var onSelect: ((IppPrintClient.PrinterConfig) -> Unit)? = null
    private var selectedPrinter: IppPrinterDiscovery.DiscoveredPrinter? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pollRunnable: Runnable? = null
    private var scanStartedAt = 0L
    private var lastNsdRestartAt = 0L
    private var fallbackProbeStarted = false
    private var lastRenderSignature: String? = null
    private var embeddedActive = false
    private var embeddedView: View? = null
    private var selectionChanged: (() -> Unit)? = null
    private var canInteract: () -> Boolean = { true }
    // Keep manual address entry inside the panel.
    private var manualOverlay: FrameLayout? = null
    private var manualInput: EditText? = null
    private var manualConfirm: TextView? = null

    val isManualInputShowing: Boolean get() = manualOverlay?.visibility == View.VISIBLE

    // DNS TXT advertising TLS is a capability hint. Only manual IPPS input selects it unconditionally.
    private val queueKey = "manual_printer_uri"
    private var manualQueue = AppSettings.store(ctx).getString(queueKey, null)?.let(::parseManualAddress)

    private fun configFor(printer: IppPrinterDiscovery.DiscoveredPrinter) =
        manualQueue?.takeIf { it.key == printer.key && it.path == printer.path }
            ?: IppPrintClient.PrinterConfig(printer.host, printer.port, printer.path)

    val selectedConfig: IppPrintClient.PrinterConfig?
        get() = selectedPrinter?.let(::configFor)

    /** Reuses discovery and selection in the note-print settings screen. */
    fun buildEmbedded(canInteract: () -> Boolean, onScan: () -> Unit, onChanged: () -> Unit): View {
        this.canInteract = canInteract
        selectionChanged = onChanged
        selectedPrinter = IppPrinterDiscovery.getDefaultPrinter(ctx)
        val section = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(22), dp(28), 0)
        }
        // Match the conversion panel's section header layout.
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(HcWidgets.underlinedTextLink(ctx, Strings.t("rescan")) {
                if (canInteract()) onScan()
            })
            addView(HcWidgets.underlinedTextLink(ctx, Strings.t("manual_ip")) {
                if (canInteract()) showManualInput()
            }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(24) })
        }
        section.addView(HcWidgets.sectionHeader(ctx, Strings.t("select_printer"), actions, bottomPad = dp(4)))
        // Let the list grow with its contents because the enclosing settings page already scrolls.
        printerContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        section.addView(printerContainer)
        embeddedView = section
        return section
    }

    fun startEmbedded(rescan: Boolean = false) {
        if (embeddedView == null) return
        if (embeddedActive) {
            if (rescan) restartScan()
            return
        }
        embeddedActive = true
        beginDiscovery()
    }

    fun setInteractionEnabled(enabled: Boolean) {
        embeddedView?.let { HcWidgets.setEnabledTree(it, enabled) }
    }

    private fun beginDiscovery() {
        scanStartedAt = android.os.SystemClock.elapsedRealtime()
        lastNsdRestartAt = scanStartedAt
        fallbackProbeStarted = false
        lastRenderSignature = null
        IppPrinterDiscovery.start(ctx)
        startPolling()
        refreshList(force = true)
        updatePrintBtnState()
    }

    private fun restartScan() {
        if (!isShowing) return
        scanStartedAt = android.os.SystemClock.elapsedRealtime()
        lastNsdRestartAt = scanStartedAt
        fallbackProbeStarted = false
        IppPrinterDiscovery.restart(ctx)
        refreshList(force = true)
    }

    private fun dp(v: Int) = HcScale.dp(ctx, v)
    private fun px(v: Int) = HcScale.px(ctx, v)
    private fun sp(v: Float) = HcScale.sp(ctx, v)

    fun attach() {
        if (overlay != null) return
        val bg = FrameLayout(ctx).apply {
            // Use a transparent background and a rounded base without a top bar.
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT)
            visibility = View.INVISIBLE
            setOnClickListener { dismiss() }
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            HcWidgets.applyPanelCard(this)
            layoutParams = FrameLayout.LayoutParams(
                dp(520), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ).apply {
                topMargin = dp(80)
                bottomMargin = dp(80)
            }
        }

        card.addView(HcWidgets.panelTitle(ctx, Strings.t("select_printer")))
        card.addView(HcWidgets.divider(ctx))

        // --- Scrollable printer list ---
        val sh = HcScrollHost(ctx)
        scrollHost = sh
        printerContainer = sh.content.apply {
            setPadding(dp(28), dp(4), dp(28), dp(4))
        }
        sh.view.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(340)
        )
        bg.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val h = bottom - top
            if (h > 0 && h != oldBottom - oldTop) {
                val targetH = minOf(dp(340), (h - dp(240)).coerceAtLeast(dp(180)))
                val lp = sh.view.layoutParams as? LinearLayout.LayoutParams
                if (lp != null && lp.height != targetH) {
                    bg.post {
                        lp.height = targetH
                        sh.view.layoutParams = lp
                    }
                }
            }
        }
        card.addView(sh.view)

        // --- Bottom bar ---
        card.addView(HcWidgets.divider(ctx))
        // Group the two underlined list actions on the left of the footer.
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(28), dp(14), dp(28), dp(14))
        }
        val spacer = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        val rescanBtn = HcWidgets.underlinedTextLink(ctx, Strings.t("rescan")) {
            restartScan()
        }
        val manualBtn = HcWidgets.underlinedTextLink(ctx, Strings.t("manual_ip")) {
            showManualInput()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(24)
        }
        val cancelBtn = HcWidgets.textLink(ctx, Strings.t("cancel")) {
            dismiss()
        }
        printBtn = HcWidgets.textLink(ctx, Strings.t("print")) {
            val p = selectedPrinter ?: return@textLink
            val config = configFor(p)
            val callback = onSelect ?: return@textLink
            dismiss()
            callback(config)
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(32)
        }
        bar.addView(rescanBtn)
        bar.addView(manualBtn)
        bar.addView(spacer)
        bar.addView(cancelBtn)
        bar.addView(printBtn)
        card.addView(bar)

        bg.addView(card)
        overlay = bg
        parent.addView(bg)
    }

    fun show(onSelect: (IppPrintClient.PrinterConfig) -> Unit) {
        attach()
        this.onSelect = onSelect
        selectedPrinter = IppPrinterDiscovery.getDefaultPrinter(ctx)
        overlay?.apply {
            visibility = View.VISIBLE
            bringToFront()
        }

        beginDiscovery()
    }

    fun dismiss() {
        dismissManualInput()
        val wasShowing = isShowing
        embeddedActive = false
        stopPolling()
        if (wasShowing) IppPrinterDiscovery.stop()
        overlay?.visibility = View.INVISIBLE
        onSelect = null
    }

    fun destroy() {
        dismiss()
        overlay?.let { parent.removeView(it) }
        overlay = null
        manualOverlay?.let { parent.removeView(it) }
        manualOverlay = null
        manualInput = null
        manualConfirm = null
        printerContainer = null
        scrollHost = null
        printBtn = null
        selectedPrinter = null
        lastRenderSignature = null
        embeddedView = null
        selectionChanged = null
    }

    val isShowing: Boolean get() = embeddedActive || overlay?.visibility == View.VISIBLE

    private fun startPolling() {
        stopPolling()
        pollRunnable = object : Runnable {
            override fun run() {
                val now = android.os.SystemClock.elapsedRealtime()
                val discovered = IppPrinterDiscovery.getPrinters()
                if (discovered.isEmpty() && !fallbackProbeStarted && now - scanStartedAt >= 5_000) {
                    fallbackProbeStarted = true
                    IppPrinterDiscovery.probeLocalSubnet(ctx)
                }
                if (discovered.isEmpty() && now - lastNsdRestartAt >= 12_000) {
                    lastNsdRestartAt = now
                    IppPrinterDiscovery.restart(ctx)
                }
                refreshList()
                handler.postDelayed(this, 3000)
            }
        }
        handler.postDelayed(pollRunnable!!, 3000)
    }

    private fun stopPolling() {
        pollRunnable?.let { handler.removeCallbacks(it) }
        pollRunnable = null
    }

    private fun refreshList(force: Boolean = false) {
        handler.post {
            if (!isShowing) return@post
            val container = printerContainer ?: return@post
            val discovered = IppPrinterDiscovery.getPrinters()
            val defaultPrinter = IppPrinterDiscovery.getDefaultPrinter(ctx)
            val printers = ArrayList(discovered)
            // A saved secure queue must never be downgraded by an unencrypted discovery response.
            if (defaultPrinter != null && defaultPrinter.key == manualQueue?.key)
                printers.removeAll { it.key == defaultPrinter.key }
            if (defaultPrinter != null && printers.none { it.key == defaultPrinter.key }) {
                printers.add(0, defaultPrinter)
            }
            if (embeddedView != null) selectedPrinter?.let { selected ->
                if (printers.none { it.key == selected.key }) printers.add(0, selected)
            }

            val elapsed = android.os.SystemClock.elapsedRealtime() - scanStartedAt
            val status = if (printers.isEmpty()) {
                Strings.t("scanning")
            } else {
                val savedOnly = defaultPrinter != null && discovered.none { it.key == defaultPrinter.key }
                when {
                    discovered.isEmpty() && savedOnly -> Strings.t("scan_saved_only")
                    savedOnly -> Strings.t("scan_found_plus_saved", discovered.size)
                    else -> Strings.t("scan_found", discovered.size)
                }
            }

            if (printers.isEmpty()) selectedPrinter = null
            else {
                val freshSelection = printers.firstOrNull { it.key == selectedPrinter?.key }
                if (freshSelection != null) {
                    // Replace a persisted/probed placeholder with fresh mDNS metadata (especially rp/pdl).
                    selectedPrinter = freshSelection
                } else if (selectedPrinter == null || printers.none { it.key == selectedPrinter?.key }) {
                    selectedPrinter = printers.firstOrNull { it.key == defaultPrinter?.key }
                        ?: printers.first()
                }
            }

            val renderSignature = buildString {
                append(if (printers.isEmpty() && elapsed >= 5_000) "probing" else "scanning")
                append('|').append(status)
                append('|').append(defaultPrinter?.key.orEmpty())
                append('|').append(selectedPrinter?.key.orEmpty())
                printers.forEach { printer ->
                    append('|').append(printer.key)
                    append('|').append(printer.name)
                    append('|').append(printer.model)
                    append('|').append(printer.path)
                    append('|').append(printer.formats)
                }
            }
            if (!force && renderSignature == lastRenderSignature) {
                updatePrintBtnState()
                return@post
            }
            lastRenderSignature = renderSignature
            container.removeAllViews()

            if (printers.isEmpty()) {
                val detail = if (elapsed >= 5_000) {
                    Strings.t("probing_subnet")
                } else {
                    Strings.t("same_network")
                }
                container.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(14), 0, dp(14))
                    addView(TextView(ctx).apply {
                        text = Strings.t("scanning")
                        textSize = sp(15.5f)
                        setTextColor(Color.BLACK)
                    })
                    addView(TextView(ctx).apply {
                        text = detail
                        textSize = sp(13f)
                        setTextColor(Color.BLACK)
                        setPadding(0, dp(4), 0, 0)
                    })
                })
                updatePrintBtnState()
                selectionChanged?.invoke()
                scrollHost?.refreshThumb()
                return@post
            }

            printers.forEachIndexed { index, printer ->
                if (index > 0) container.addView(HcWidgets.divider(ctx))
                container.addView(createPrinterRow(printer))
            }
            // Explain the long-press gesture for choosing the default printer.
            container.addView(TextView(ctx).apply {
                text = Strings.t("printer_default_hint")
                textSize = sp(13f)
                setTextColor(Color.BLACK)
                setPadding(0, dp(6), 0, dp(4))
            })
            embeddedView?.let { HcWidgets.setEnabledTree(it, canInteract()) }
            updatePrintBtnState()
            selectionChanged?.invoke()
            scrollHost?.refreshThumb()
        }
    }

    private fun createPrinterRow(printer: IppPrinterDiscovery.DiscoveredPrinter): LinearLayout {
        val isSelected = selectedPrinter?.key == printer.key
        val isDefault = IppPrinterDiscovery.getDefaultPrinter(ctx)?.key == printer.key

        // Separate square, unfilled rows with thin rules.
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(0, dp(10), 0, dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                if (!canInteract()) return@setOnClickListener
                selectedPrinter = printer
                refreshList(force = true)
            }
            setOnLongClickListener {
                if (!canInteract()) return@setOnLongClickListener true
                val cur = IppPrinterDiscovery.getDefaultPrinter(ctx)
                IppPrinterDiscovery.setDefaultPrinter(
                    ctx,
                    if (cur?.key == printer.key) null else printer
                )
                refreshList(force = true)
                true
            }
        }

        row.addView(HcWidgets.radioMark(ctx).also { HcWidgets.setRadioMarkChecked(it, isSelected) },
            LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(14) })

        val info = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(ctx).apply {
            text = printer.name
            textSize = sp(15.5f)
            setTextColor(Color.BLACK)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val subtitle = buildString {
            append("${printer.host}:${printer.port}${printer.path}")
            if (printer.model.isNotEmpty()) append(" · ${printer.model}")
        }
        info.addView(TextView(ctx).apply {
            text = subtitle
            textSize = sp(13f)
            setTextColor(Color.BLACK)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(info)

        // Mark the default printer with a square black outline.
        if (isDefault) {
            row.addView(TextView(ctx).apply {
                text = Strings.t("badge_default")
                textSize = sp(13f)
                setTextColor(Color.BLACK)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(2), dp(8), dp(2))
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    setStroke(HcScale.px(ctx, 2).coerceAtLeast(1), Color.BLACK)
                    cornerRadius = 0f
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(12) }
            })
        }

        return row
    }

    private fun updatePrintBtnState() {
        val enabled = selectedPrinter != null
        printBtn?.apply {
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.4f
        }
    }

    private fun showManualInput() {
        val overlay = manualOverlay ?: buildManualInput().also {
            manualOverlay = it
            parent.addView(it)
        }
        val input = manualInput ?: return
        manualConfirm?.text = Strings.t(if (embeddedView != null) "confirm" else "print")
        input.setText(IppPrinterDiscovery.getDefaultPrinter(ctx)?.let(::addressOf).orEmpty())
        input.setSelection(input.length())
        refreshManualConfirm()
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
        // Attach the address field before requesting keyboard input.
        input.post {
            if (!isManualInputShowing) return@post
            input.requestFocus()
            inputMethods()?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun dismissManualInput() {
        val overlay = manualOverlay ?: return
        manualInput?.let { input ->
            inputMethods()?.hideSoftInputFromWindow(input.windowToken, 0)
            input.clearFocus()
        }
        overlay.visibility = View.GONE
    }

    private fun inputMethods(): InputMethodManager? =
        ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    /** Match the per-page copies dialog and position the card near the top. */
    private fun buildManualInput(): FrameLayout {
        val bg = FrameLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT)
            visibility = View.GONE
            setOnClickListener { dismissManualInput() }
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            HcWidgets.applyPanelCard(this)
            layoutParams = FrameLayout.LayoutParams(
                dp(520), FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = dp(140) }
        }
        bg.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val w = right - left
            val h = bottom - top
            if (w > 0 && h > 0 && (w != oldRight - oldLeft || h != oldBottom - oldTop)) {
                val margin = if (w > h) dp(48) else dp(140)
                val lp = card.layoutParams as? FrameLayout.LayoutParams
                if (lp != null && lp.topMargin != margin) {
                    bg.post {
                        lp.topMargin = margin
                        card.layoutParams = lp
                    }
                }
            }
        }
        card.addView(TextView(ctx).apply {
            text = Strings.t("enter_printer_ip")
            textSize = sp(17f)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(28), dp(22), dp(28), dp(10))
        })
        card.addView(HcWidgets.divider(ctx, false))

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(18), dp(28), dp(16))
        }
        val input = EinkEditText(ctx).apply {
            isSingleLine = true
            textSize = sp(15.5f)
            setTextColor(Color.BLACK)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(dp(12), 0, dp(12), 0)
            // Use the same rectangular outline as the default printer marker.
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(px(2).coerceAtLeast(1), Color.BLACK)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = refreshManualConfirm()
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    submitManualInput()
                    true
                } else false
            }
        }
        body.addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
        // Show address syntax in black below the field so it remains legible on e-ink.
        body.addView(TextView(ctx).apply {
            text = Strings.t("printer_ip_hint")
            textSize = sp(13f)
            setTextColor(Color.BLACK)
            setPadding(0, dp(10), 0, 0)
        })
        card.addView(body)

        card.addView(HcWidgets.divider(ctx, false))
        val confirm = HcWidgets.textLink(ctx, "") { submitManualInput() }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(32)
        }
        card.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(28), dp(8), dp(28), dp(12))
            addView(HcWidgets.textLink(ctx, Strings.t("cancel")) { dismissManualInput() })
            addView(confirm)
        })
        bg.addView(card)
        manualInput = input
        manualConfirm = confirm
        return bg
    }

    private fun refreshManualConfirm() {
        val enabled = parseManualAddress(manualInput?.text?.toString().orEmpty()) != null
        manualConfirm?.apply {
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.4f
        }
    }

    private fun addressOf(printer: IppPrinterDiscovery.DiscoveredPrinter): String = buildString {
        if (configFor(printer).tls) append("ipps://")
        append(printer.host)
        if (printer.port != 631) append(':').append(printer.port)
        if (printer.path != "/ipp/print") append(printer.path)
    }

    private fun submitManualInput() {
        if (!isShowing || !canInteract()) return
        val config = parseManualAddress(manualInput?.text?.toString().orEmpty()) ?: return
        dismissManualInput()
        val printer = IppPrinterDiscovery.DiscoveredPrinter(
            name = config.host,
            host = config.host,
            port = config.port,
            model = Strings.t("manual_model"),
            path = config.path,
            tlsSupported = config.tls,
        )
        manualQueue = config
        AppSettings.store(ctx).edit().putString(queueKey, config.printerUri).apply()
        IppPrinterDiscovery.setDefaultPrinter(ctx, printer)
        if (embeddedView != null) {
            selectedPrinter = printer
            refreshList(force = true)
            return
        }
        val callback = onSelect
        dismiss()
        callback?.invoke(config)
    }
}


/** Reject malformed explicit ports. Silently substituting 631 could send a job to another queue. */
internal fun parseManualAddress(raw: String): IppPrintClient.PrinterConfig? {
    val address = raw.trim()
    if (address.isEmpty()) return null
    val uri = runCatching { java.net.URI(if ("://" in address) address else "ipp://$address") }.getOrNull()
        ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme !in setOf("ipp", "ipps", "http", "https")) return null
    if (uri.userInfo != null || uri.query != null || uri.fragment != null || uri.rawAuthority?.endsWith(':') == true) return null
    val host = uri.host ?: return null
    val port = when {
        uri.port == -1 -> if (scheme == "https") 443 else 631
        uri.port in 1..65535 -> uri.port
        else -> return null
    }
    val path = uri.rawPath.takeUnless { it.isNullOrBlank() || it == "/" } ?: "/ipp/print"
    return IppPrintClient.PrinterConfig(host, port, path, scheme == "ipps" || scheme == "https")
}
