package me.laumss.docucraft.host

import java.util.concurrent.atomic.AtomicInteger

/** UI retirement and explicit task cancellation have separate semantics. */
internal class PanelJobLifetime(private val retainOnHide: Boolean) {
    private val generation = AtomicInteger(0)
    fun start(): Int = generation.incrementAndGet()
    fun cancel() { generation.incrementAndGet() }
    fun hide() { if (!retainOnHide) cancel() }
    fun isCurrent(epoch: Int, visible: Boolean): Boolean =
        generation.get() == epoch && (visible || retainOnHide)
}
