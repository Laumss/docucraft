package me.laumss.docucraft.host

import android.content.Context
import android.os.Handler
import android.os.Looper

/** Enable automatic full-screen refresh during dragging to match the reader's viewport behavior. */
internal class DragFullAuto(
    private val switch: Switch,
    private val schedule: (Long, () -> Unit) -> () -> Unit,
) {
    interface Switch {
        /** Call the e-ink service's enableFullUiAuto. */
        fun fullAuto(on: Boolean): Boolean

        /** Toggle UI Regal with sendHwcCmd(1020, {9, 1 or 0}). */
        fun uiRegal(on: Boolean): Boolean
    }

    private var applied = false
    private var cancelClose: (() -> Unit)? = null

    fun begin() {
        dropClose()
        if (applied) return
        if (!switch.fullAuto(true)) return
        applied = true
        switch.uiRegal(false)
    }

    fun end() {
        if (!applied || cancelClose != null) return
        cancelClose = schedule(RELEASE_DELAY_MS) {
            cancelClose = null
            close()
        }
    }

    fun endNow() {
        dropClose()
        close()
    }

    private fun dropClose() {
        cancelClose?.invoke()
        cancelClose = null
    }

    private fun close() {
        if (!applied) return
        applied = false
        switch.fullAuto(false)
        switch.uiRegal(true)
    }

    companion object {
        /** Match the delay used when moving the reader's landscape viewport or floating window. */
        const val RELEASE_DELAY_MS = 300L

        fun onMain(ctx: Context, owner: String): DragFullAuto {
            val handler = Handler(Looper.getMainLooper())
            val switch = object : Switch {
                override fun fullAuto(on: Boolean) = EinkRefresh.setFullUiAuto(ctx, on, owner)
                override fun uiRegal(on: Boolean) = EinkRefresh.setUiRegal(ctx, on, owner)
            }
            return DragFullAuto(switch) { delayMs, action ->
                val task = Runnable { action() }
                handler.postDelayed(task, delayMs)
                val cancel: () -> Unit = { handler.removeCallbacks(task) }
                cancel
            }
        }
    }
}
