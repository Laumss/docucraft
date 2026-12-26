package me.laumss.docucraft.host

import android.content.Context
import kotlin.math.roundToInt
import me.laumss.docucraft.common.HcDevice

/** Shared conversion from panel design units to Android dimensions. */
object HcScale {
    private const val DESIGN_DENSITY = 1.875f
    private const val CONTENT_SCALE = 1.25f

    /** Scale for values authored on the 1920×2560 design canvas. */
    fun canvasScale(ctx: Context): Float {
        val dm = ctx.resources.displayMetrics
        return dm.density / DESIGN_DENSITY * HcDevice.profile(ctx).uiScale
    }

    /** Content scale applied to dp/sp values authored for the panel. */
    fun contentFactor(ctx: Context): Float =
        CONTENT_SCALE * HcDevice.profile(ctx).uiScale

    /** Design pixels rendered as physical pixels. */
    fun px(ctx: Context, designPx: Number): Int =
        (designPx.toFloat() * canvasScale(ctx)).roundToInt()

    /** Design pixels rendered as TextView sp values. */
    fun noteSp(ctx: Context, designPx: Number): Float =
        designPx.toFloat() / DESIGN_DENSITY * HcDevice.profile(ctx).uiScale

    /** Panel title sp value, including its profile-specific working size. */
    fun titleSp(ctx: Context, value: Float): Float =
        value * HcDevice.profile(ctx).titleScale

    fun dp(ctx: Context, v: Int): Int {
        val dm = ctx.resources.displayMetrics
        return (v * dm.density * contentFactor(ctx)).roundToInt()
    }

    fun dp(ctx: Context, v: Float): Int {
        val dm = ctx.resources.displayMetrics
        return (v * dm.density * contentFactor(ctx)).roundToInt()
    }

    fun sp(ctx: Context, v: Float): Float = v * contentFactor(ctx)
}
