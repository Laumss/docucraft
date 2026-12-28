package me.laumss.docucraft.host

import android.view.View

/** A2 refresh while a slider is dragged; the host's own refresh comes back on release. */
internal class DragA2(private val ctx: PanelContext, private val view: () -> View?) {
    fun set(active: Boolean) {
        if (active) EinkRefresh.apply(ctx, view(), EinkRefresh.MODE_A2, OWNER) else EinkRefresh.reset(OWNER)
    }

    private companion object {
        const val OWNER = "slider-drag"
    }
}
