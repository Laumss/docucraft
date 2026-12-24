package me.laumss.docucraft.ui.widgets

data class VerticalSpacingChoice(
    val lineHeight: Float,
    val paraSpacingEm: Float,
    val labelKey: String,
)

object VerticalSpacing {
    val choices = listOf(
        VerticalSpacingChoice(1.50f, 0.70f, "v_space_tight"),
        VerticalSpacingChoice(1.80f, 1.20f, "v_space_medium"),
        VerticalSpacingChoice(2.00f, 1.70f, "v_space_loose"),
    )

    fun indexOf(lineHeight: Float, paraSpacingEm: Float): Int {
        return choices.indices.minByOrNull { index ->
            val choice = choices[index]
            kotlin.math.abs(choice.lineHeight - lineHeight) +
                kotlin.math.abs(choice.paraSpacingEm - paraSpacingEm)
        } ?: 1
    }
}
