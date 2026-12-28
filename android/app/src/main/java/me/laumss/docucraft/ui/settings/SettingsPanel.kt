package me.laumss.docucraft.ui.settings

import me.laumss.docucraft.common.Strings

import me.laumss.docucraft.host.*
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.settings.GeneralPrefs
import me.laumss.docucraft.settings.ExportName
import me.laumss.docucraft.ui.widgets.choiceRow
import me.laumss.docucraft.grid.PageImages
import me.laumss.docucraft.grid.PageGridCache
import me.laumss.docucraft.common.PluginIdentity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import me.laumss.docucraft.common.AppLog as Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import com.facebook.react.bridge.ReactApplicationContext
import me.laumss.docucraft.companion.CompanionClient
import me.laumss.docucraft.ui.widgets.HcPanelBar
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.widgets.HcScrollHost
import me.laumss.docucraft.ui.widgets.HcSwitchMark
import me.laumss.docucraft.ui.widgets.HcWidgets
import me.laumss.docucraft.ui.widgets.QrLinkCard

/** Open plugin settings from DocuCraft's gear in the host plugin manager. */
class SettingsPanel(
    ctx: ReactApplicationContext,
    module: PanelSurfaceHost,
    host: PanelHost,
) : Panel(ctx, module, host) {

    override val workflow = PanelWorkflow.SETTINGS
    override val entrySection: Int get() = PanelRoute.SETTINGS_SECTION

    private var panelBar: HcPanelBar.Handle? = null
    private val general get() = AppSettings.load(ctx).general
    private fun update(change: GeneralPrefs.() -> GeneralPrefs) {
        val current = AppSettings.load(ctx)
        current.copy(general = current.general.change()).save(ctx)
    }

    private var pcValue: TextView? = null
    private var pcStatus: TextView? = null
    private var pcBindBtn: TextView? = null
    private var pcRows: List<View> = emptyList()
    private var binding = false

    private val tabPages = ArrayList<View>()
    private var currentTab = 0
    private var pagesSummary: TextView? = null
    private var pagesList: LinearLayout? = null
    private var clearAllBtn: TextView? = null
    private var pagesGeneration = 0
    private var aboutVersion: TextView? = null
    /** After an incomplete deletion, show a warning beneath the refreshed total. */
    private var pagesNotice: String? = null

    override fun buildContent(): View {
        val root = object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    hide()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply { setBackgroundColor(Color.WHITE) }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        panelBar = HcPanelBar.buildTabs(
            ctx = ctx,
            labels = listOf(t("settings_tab_general"), t("settings_tab_pages"), t("settings_tab_about")),
            onSelect = { selectTab(it) },
            onClose = { hide() },
            onAction = {},
        ).also { column.addView(it.view) }
        val pages = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        tabPages.clear()
        for (page in listOf(buildGeneralPage(), buildPagesPage(), buildAboutPage())) {
            page.layoutParams = FrameLayout.LayoutParams(-1, -1)
            pages.addView(page)
            tabPages.add(page)
        }
        column.addView(pages)
        root.addView(column)
        selectTab(currentTab)
        return root
    }

    private fun selectTab(index: Int) {
        currentTab = index.coerceIn(0, tabPages.lastIndex.coerceAtLeast(0))
        panelBar?.setActiveTab(currentTab)
        tabPages.forEachIndexed { i, v -> v.visibility = if (i == currentTab) View.VISIBLE else View.GONE }
        if (currentTab == 1) reloadSavedPages()
        if (currentTab == 2) refreshAboutVersion()
    }

    private fun buildGeneralPage(): View {
        val scroll = HcScrollHost(ctx)
        val content = scroll.content.apply { setPadding(dp(28), dp(20), dp(28), dp(28)) }

        val current = general
        val rules = ExportName.values()
        content.addView(row(t("settings_export_name"), hintText(t("settings_name_hint")), null))
        content.addView(choiceRow(ctx, rules.map { t(it.label) }, rules.indexOf(current.exportName)) { index ->
            update { copy(exportName = rules[index]) }
        })
        content.addView(row(t("settings_export_folder"), null, null))
        content.addView(choiceRow(ctx, listOf(t("settings_folder_source"), t("settings_folder_export")),
            if (current.exportFolder) 1 else 0) { index ->
            update { copy(exportFolder = index == 1) }
        })
        content.addView(switchRow(t("settings_multi_document"), t("settings_multi_hint"), current.multiDocument) { on ->
            update { copy(multiDocument = on) }
        })
        content.addView(HcWidgets.colHeader(ctx, t("settings_sec_pages")))
        content.addView(switchRow(
            t("settings_page_images"),
            t("settings_page_images_hint"),
            general.pageImages,
        ) { on ->
            update { copy(pageImages = on) }
            module.onPageImagesSettingChanged(on)
        })

        with(content) {
            content.addView(gap())
            content.addView(HcWidgets.colHeader(ctx, t("settings_sec_remote")))
            content.addView(switchRow(
                t("settings_remote_imgui"),
                t("settings_remote_imgui_hint"),
                general.enableCompanion,
            ) { on ->
                update { copy(enableCompanion = on) }
                Log.i(TAG, "remote imgui ${if (on) "on" else "off"}")
                refreshPc()
            })
            val value = hintText("")
            pcValue = value
            val bind = HcWidgets.outlinedButton(ctx, t("bind_pc")) { bindPc() }
            pcBindBtn = bind
            val pcRow = row(t("settings_pc"), value, bind)
            val status = hintText("").apply { visibility = View.GONE }
            pcStatus = status
            content.addView(pcRow)
            content.addView(status)
            pcRows = listOf(pcRow, status)
            refreshPc()
        }
        return scroll.view
    }

    /** Groups are separated by space, not rules. */
    private fun gap() = Space(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(24)) }

    // Page images

    private fun buildPagesPage(): View {
        val scroll = HcScrollHost(ctx)
        val content = scroll.content.apply { setPadding(dp(28), dp(20), dp(28), dp(28)) }
        val summary = TextView(ctx).apply {
            textSize = sp(15.5f)
            setTextColor(Color.BLACK)
            text = t("pages_loading")
        }
        pagesSummary = summary
        val clear = HcWidgets.outlinedButton(ctx, t("pages_clear_all")) { onClearAll() }
        clearAllBtn = clear
        content.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(summary, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(clear)
        })
        content.addView(hintText(t("pages_hint")))
        content.addView(gap())
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        pagesList = list
        content.addView(list)
        return scroll.view
    }

    /** Walk saved images and compute their total size in the background. */
    private fun reloadSavedPages() {
        val gen = ++pagesGeneration
        pagesSummary?.text = t("pages_loading")
        Thread({
            me.laumss.docucraft.common.PluginIdentity.claim()
            val saved = runCatching { PageImages.list(ctx) }
                .onFailure { Log.w(TAG, "list page images: ${it.message}") }
                .getOrDefault(emptyList())
            handler.post { if (gen == pagesGeneration && rootView != null) showSavedPages(saved) }
        }, "hc-page-images-list").apply { isDaemon = true }.start()
    }

    private fun showSavedPages(saved: List<PageImages.Saved>) {
        val list = pagesList ?: return
        list.removeAllViews()
        val total = saved.sumOf { it.bytes }
        val summary = if (saved.isEmpty()) t("pages_summary_empty")
            else t("pages_summary", saved.size, formatBytes(total))
        pagesSummary?.text = pagesNotice?.let { "$summary\n$it" } ?: summary
        pagesNotice = null
        clearAllBtn?.let {
            it.text = t("pages_clear_all")
            it.tag = null
            HcWidgets.setEnabled(it, saved.any { s -> !s.running })
        }
        for (item in saved) list.addView(savedRow(item))
    }

    private fun savedRow(item: PageImages.Saved): View {
        val detail = buildString {
            append(t("pages_item_detail", item.pages, formatBytes(item.bytes)))
            if (item.running) append(" · ").append(t("pages_item_running"))
        }
        val value = hintText(detail)
        val delete = HcWidgets.outlinedButton(ctx, t("pages_delete")) {}
        delete.setOnClickListener { armOrRun(delete, t("pages_delete"), t("pages_delete_confirm")) { deleteSaved(listOf(item)) } }
        HcWidgets.setEnabled(delete, !item.running)
        return row(item.name, value, delete).apply {
            (getChildAt(0) as? LinearLayout)?.getChildAt(0)?.let { title ->
                (title as? TextView)?.apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
            }
        }
    }

    /** Require a second tap to confirm deletion. */
    private fun armOrRun(button: TextView, label: String, confirmLabel: String, action: () -> Unit) {
        if (button.tag == "armed") {
            button.tag = null
            button.text = label
            action()
            return
        }
        button.tag = "armed"
        button.text = confirmLabel
        handler.postDelayed({
            if (button.tag == "armed") {
                button.tag = null
                button.text = label
            }
        }, 3_000L)
    }

    private fun onClearAll() {
        val btn = clearAllBtn ?: return
        armOrRun(btn, t("pages_clear_all"), t("pages_clear_all_confirm")) {
            Thread({
                me.laumss.docucraft.common.PluginIdentity.claim()
                val saved = runCatching { PageImages.list(ctx) }.getOrDefault(emptyList())
                handler.post { deleteSaved(saved.filter { !it.running }) }
            }, "hc-page-images-list").apply { isDaemon = true }.start()
        }
    }

    /** Delete directories in the background, then invalidate grid caches and recheck availability. */
    private fun deleteSaved(items: List<PageImages.Saved>) {
        if (items.isEmpty()) return
        // Request FILE:DELETE from the host before deleting anything.
        module.ensureDeletePermission { granted ->
            if (!granted) {
                pagesNotice = t("pages_need_delete")
                if (rootView != null) reloadSavedPages()
                return@ensureDeletePermission
            }
            runDelete(items)
        }
    }

    private fun runDelete(items: List<PageImages.Saved>) {
        Thread({
            me.laumss.docucraft.common.PluginIdentity.claim()
            val failed = items.filterNot { PageImages.delete(it) }
            handler.post {
                items.forEach { PageGridCache.forget(it.id) }
                module.onPageImagesDeleted()
                pagesNotice = if (failed.isNotEmpty()) t("pages_delete_failed") else null
                if (rootView != null) reloadSavedPages()
            }
        }, "hc-page-images-delete").apply { isDaemon = true }.start()
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1L shl 20 -> String.format(java.util.Locale.US, "%.0f MB", bytes / (1024.0 * 1024))
        else -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    }

    // About section

    private fun buildAboutPage(): View {
        val scroll = HcScrollHost(ctx)
        val content = scroll.content.apply { setPadding(dp(28), dp(24), dp(28), dp(28)) }
        content.addView(TextView(ctx).apply {
            text = "DocuCraft"
            textSize = sp(22f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.BLACK)
        })
        aboutVersion = TextView(ctx).apply {
            textSize = sp(14f)
            setTextColor(Color.parseColor("#777777"))
            setPadding(0, dp(4), 0, 0)
        }.also { content.addView(it) }
        refreshAboutVersion()
        content.addView(QrLinkCard.build(
            ctx,
            payload = AboutInfo.DISCORD_URL,
            title = t("about_discord_title"),
            desc = t("about_discord_desc"),
            link = AboutInfo.DISCORD_URL.removePrefix("https://"),
        ))
        if (AboutInfo.FEEDBACK_EMAIL.isNotEmpty()) {
            content.addView(QrLinkCard.build(
                ctx,
                payload = AboutInfo.feedbackMailto(),
                title = t("about_feedback_title"),
                desc = t("about_feedback_desc"),
                link = AboutInfo.FEEDBACK_EMAIL,
            ))
        }
        content.addView(buildThanksCard())
        content.addView(buildSamplesCard())
        content.addView(buildLicenseCard())
        return scroll.view
    }

    private fun buildThanksCard(): View = buildInfoCard(
        title = t("about_thanks_title"),
        entries = listOf(
            "PrettyAct1381" to t("about_thanks_prettyact"),
            "No_Ratio_2483" to t("about_thanks_noratio"),
            "🌜WM🌛" to t("about_thanks_wm"),
        ),
    )

    private fun buildSamplesCard(): View = buildInfoCard(
        title = t("about_samples_title"),
        entries = listOf(
            t("about_sample_paper_title") to t("about_sample_paper_desc"),
            t("about_sample_comic_title") to t("about_sample_comic_desc"),
        ),
    )

    private fun buildLicenseCard(): View = buildInfoCard(
        title = t("about_license_title"),
        entries = listOf(
            t("about_mupdf_title") to t("about_mupdf_desc"),
        ),
    )

    private fun buildInfoCard(title: String, entries: List<Pair<String, String>>): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#BBBBBB"))
                cornerRadius = dp(6).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) }
        }
        card.addView(TextView(ctx).apply {
            text = title
            textSize = sp(18f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.BLACK)
        })
        for ((name, note) in entries) {
            card.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, 0)
                addView(TextView(ctx).apply {
                    text = name
                    textSize = sp(14.5f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(Color.BLACK)
                })
                addView(TextView(ctx).apply {
                    text = note
                    textSize = sp(13.5f)
                    setTextColor(Color.parseColor("#666666"))
                    setPadding(0, dp(2), 0, 0)
                    setLineSpacing(dp(2).toFloat(), 1f)
                })
            })
        }
        return card
    }

    /** Read the installed version from the plugin's PluginConfig.json. */
    private fun refreshAboutVersion() {
        fun show() {
            val version = AboutInfo.versionLabel()
            aboutVersion?.text = if (version.isNotEmpty()) t("about_version", version) else t("about_tagline")
        }
        show()
        if (AboutInfo.versionName.isNotEmpty()) return
        module.sdkBridge.getPluginDirPath { dir, _ ->
            Thread({
                PluginIdentity.claim()
                AboutInfo.loadVersion(dir)
                handler.post { if (rootView != null) show() }
            }, "hc-about-version").apply { isDaemon = true }.start()
        }
    }

    private fun hintText(text: String): TextView = TextView(ctx).apply {
        this.text = text
        textSize = sp(13.5f)
        setTextColor(Color.parseColor("#555555"))
        setPadding(0, dp(4), 0, 0)
    }

    /** Keep the title and description on the left and [action] on the right. */
    private fun row(title: String, value: TextView?, action: View?): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(20) }
                addView(TextView(ctx).apply {
                    text = title
                    textSize = sp(15.5f)
                    setTextColor(Color.BLACK)
                })
                if (value != null) addView(value)
            })
            if (action != null) addView(action)
        }

    private fun switchRow(title: String, hint: String, initial: Boolean, onChange: (Boolean) -> Unit): View {
        val toggle = HcSwitchMark(ctx).apply {
            checked = initial
            layoutParams = LinearLayout.LayoutParams(HcScale.px(ctx, 120), HcScale.px(ctx, 60))
        }
        return row(title, hintText(hint), toggle).apply {
            setOnClickListener {
                toggle.checked = !toggle.checked
                onChange(toggle.checked)
            }
        }
    }

    private fun refreshPc() {
        val enabled = general.enableCompanion
        pcRows.forEach { it.visibility = if (enabled) View.VISIBLE else View.GONE }
        val peer = CompanionClient.getBoundPeer(ctx)
        pcValue?.text = peer?.name ?: t("settings_pc_none")
        pcBindBtn?.let {
            it.text = if (peer != null) t("settings_pc_rebind") else t("bind_pc")
            HcWidgets.setEnabled(it, enabled && !binding)
        }
    }

    private fun setPcStatus(text: String) {
        pcStatus?.text = text
        pcStatus?.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun bindPc() {
        if (binding || !general.enableCompanion) return
        binding = true
        refreshPc()
        setPcStatus(t("searching_pc"))
        module.ensureInternetPermission { granted ->
            if (!granted || rootView == null || !general.enableCompanion) {
                binding = false
                if (!granted) setPcStatus(t("perm_internet"))
                refreshPc()
                return@ensureInternetPermission
            }
            pair()
        }
    }

    private fun pair() {
        Thread {
            PluginIdentity.claim()
            val result = try {
                val peer = CompanionClient.bindFirstAvailable(ctx) { message ->
                    handler.post { setPcStatus(message) }
                }
                t("bound", peer.name)
            } catch (e: Throwable) {
                Log.e("HcCompanion", "bind failed: ${e.message}", e)
                e.message ?: t("pair_needed")
            }
            handler.post {
                binding = false
                if (rootView == null) return@post
                setPcStatus(result)
                refreshPc()
            }
        }.apply { isDaemon = true }.start()
    }

    override fun clearContent(preserveDocumentSource: Boolean) {
        panelBar = null
        pagesGeneration++
        tabPages.clear()
        pagesSummary = null
        pagesList = null
        clearAllBtn = null
        aboutVersion = null
        pcValue = null
        pcStatus = null
        pcBindBtn = null
        pcRows = emptyList()
    }

    override fun onCurrentFilePath(requestId: Int, path: String) {}
    override fun onCurrentFileError(requestId: Int, msg: String, fromPicker: Boolean) {}
    override fun loadSettings() {}
    override fun saveSettings() {}
    override fun applyBusyChrome() {}
    override fun refreshActiveScrollThumb() {}

}
