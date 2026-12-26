package me.laumss.docucraft.common

import android.content.Context
import kotlin.math.min

/** Device ids documented by sn-plugin-lib's NativePluginManager. */
enum class HcDeviceType(val sdkValue: Int) {
    A5(0),
    A6(1),
    A6X(2),
    A5X(3),
    A6X2(4),
    A5X2(5),
    UNKNOWN(-1),
    ;

    companion object {
        fun fromSdkValue(value: Int): HcDeviceType =
            entries.firstOrNull { it.sdkValue == value } ?: UNKNOWN
    }
}

data class HcDeviceProfile(
    val type: HcDeviceType,
    val screenWidth: Int,
    val screenHeight: Int,
    val uiScale: Float,
    val titleScale: Float,
    val pickerGridColumns: Int,
    val supportsA5BookFeatures: Boolean,
    /**
     * A6, A6X and A6X2 (Nomad) start with a 2×2 grid and omit the four-column layout on their
     * smaller screens.
     */
    val a6Series: Boolean = false,
)

/** Pure profile policy shared by the Android detector and unit tests. */
object HcDeviceProfiles {
    private const val DESIGN_WIDTH_PX = 1920f
    private const val FALLBACK_MIN_SCALE = 0.75f
    private const val A5X_TITLE_SCALE = 0.88f
    private const val A6_UI_SCALE = 0.86f

    fun create(sdkType: Int, screenWidth: Int, screenHeight: Int): HcDeviceProfile {
        val type = HcDeviceType.fromSdkValue(sdkType)
        val width = screenWidth.coerceAtLeast(1)
        val height = screenHeight.coerceAtLeast(1)
        val shortSide = min(width, height)
        val knownDevice = type != HcDeviceType.UNKNOWN

        return HcDeviceProfile(
            type = type,
            screenWidth = width,
            screenHeight = height,
            uiScale = when {
                type == HcDeviceType.A6X || type == HcDeviceType.A6X2 -> A6_UI_SCALE
                knownDevice -> 1f
                else -> (shortSide / DESIGN_WIDTH_PX).coerceIn(FALLBACK_MIN_SCALE, 1f)
            },
            titleScale = when {
                type == HcDeviceType.A5X -> A5X_TITLE_SCALE
                type == HcDeviceType.A6X || type == HcDeviceType.A6X2 -> A6_UI_SCALE
                knownDevice -> 1f
                else -> (shortSide / DESIGN_WIDTH_PX).coerceIn(A5X_TITLE_SCALE, 1f)
            },
            pickerGridColumns = if (shortSide >= DESIGN_WIDTH_PX) 5 else 4,
            supportsA5BookFeatures = type == HcDeviceType.A5X ||
                type == HcDeviceType.A5X2,
            a6Series = type == HcDeviceType.A6 || type == HcDeviceType.A6X ||
                type == HcDeviceType.A6X2,
        )
    }
}

object HcDevice {
    fun profile(ctx: Context): HcDeviceProfile {
        val metrics = ctx.resources.displayMetrics
        val id = runCatching {
            val sdk = Class.forName("com.ratta.supernote.pluginlib.utils.DeviceUtils", false, ctx.classLoader)
            val getType = sdk.getMethod("getDeviceType")
            val receiver = if (java.lang.reflect.Modifier.isStatic(getType.modifiers)) null
                else sdk.getField("INSTANCE").get(null)
            (getType.invoke(receiver) as Number).toInt()
        }.getOrDefault(-1)
        return HcDeviceProfiles.create(id, metrics.widthPixels, metrics.heightPixels)
    }
}
