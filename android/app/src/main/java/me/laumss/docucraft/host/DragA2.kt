package me.laumss.docucraft.host

import android.view.View

/** Restore the host refresh mode when a slider or preview drag ends. */
internal class DragA2(
    private val ctx: PanelContext,
    private val owner: String = "slider-drag",
    private val view: () -> View?,
) {
    fun set(active: Boolean) {
        if (active) EinkRefresh.apply(ctx, view(), EinkRefresh.MODE_A2, owner) else EinkRefresh.reset(owner)
    }
}
