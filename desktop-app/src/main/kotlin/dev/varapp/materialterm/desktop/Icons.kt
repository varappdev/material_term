package dev.varapp.materialterm.desktop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * From Material Symbols by Google (https://fonts.google.com/icons, Apache License 2.0), in the style Rounded and
 * filled. Only these, because the library with all of them is big and no longer maintained.
 */
internal object Icons {
    /** `do_not_disturb_on` */
    val Minimise = inCircle(
        "do_not_disturb_on",
        "M320-440h320q17 0 28.5-11.5T680-480q0-17-11.5-28.5T640-520H320q-17 0-28.5 11.5T280-480q0 17 11.5" +
            " 28.5T320-440Z",
    )

    /** `expand_circle_up` */
    val Maximise = inCircle(
        "expand_circle_up",
        "M480-507l95 95q11 11 27.5 11t28.5-11q12-12 12-28.5T631-469L508-592q-12-12-28-12t-28 12L328-468q-" +
            "12 12-11.5 28t12.5 28q12 11 28 11.5t28-11.5l95-95Z",
    )

    /** `expand_circle_down` */
    val Restore = inCircle(
        "expand_circle_down",
        "M480-453l-95-95q-11-11-27.5-11T329-548q-12 12-12 28.5t12 28.5l123 123q12 12 28 12t28-12l124-124q1" +
            "2-12 11.5-28T631-548q-12-11-28-11.5T575-548l-95 95Z",
    )

    /** `cancel` */
    val CloseInCircle = inCircle(
        "cancel",
        "M480-424l116 116q11 11 28 11t28-11q11-11 11-28t-11-28L536-480l116-116q11-11 11-28t-11-28q-11-11-" +
            "28-11t-28 11L480-536 364-652q-11-11-28-11t-28 11q-11 11-11 28t11 28l116 116-116 116q-11 11-11 28" +
            "t11 28q11 11 28 11t28-11l116-116Z",
    )

    /** `close` */
    val Close = icon(
        "close",
        "M480-424 284-228q-11 11-28 11t-28-11q-11-11-11-28t11-28l196-196-196-196q-11-11-11-28t11-28q11-11" +
            " 28-11t28 11l196 196 196-196q11-11 28-11t28 11q11 11 11 28t-11 28L536-480l196 196q11 11 11 28t-1" +
            "1 28q-11 11-28 11t-28-11L480-424Z",
    )

    /** `settings` */
    val Settings = icon(
        "settings",
        "M433-80q-27 0-46.5-18T363-142l-9-66q-13-5-24.5-12T307-235l-62 26q-25 11-50 2t-39-32l-47-82q-14-2" +
            "3-8-49t27-43l53-40q-1-7-1-13.5v-27q0-6.5 1-13.5l-53-40q-21-17-27-43t8-49l47-82q14-23 39-32t50 2l" +
            "62 26q11-8 23-15t24-12l9-66q4-26 23.5-44t46.5-18h94q27 0 46.5 18t23.5 44l9 66q13 5 24.5 12t22.5 " +
            "15l62-26q25-11 50-2t39 32l47 82q14 23 8 49t-27 43l-53 40q1 7 1 13.5v27q0 6.5-2 13.5l53 40q21 17 " +
            "27 43t-8 49l-48 82q-14 23-39 32t-50-2l-60-26q-11 8-23 15t-24 12l-9 66q-4 26-23.5 44T527-80h-94Zm" +
            "49-260q58 0 99-41t41-99q0-58-41-99t-99-41q-59 0-99.5 41T342-480q0 58 40.5 99t99.5 41Z",
    )

    /** `arrow_drop_down` */
    val DropDown = icon(
        "arrow_drop_down",
        "M459-381 314-526q-3-3-4.5-6.5T308-540q0-8 5.5-14t14.5-6h304q9 0 14.5 6t5.5 14q0 2-6 14L501-381q-" +
            "5 5-10 7t-11 2q-6 0-11-2t-10-7Z",
    )

    /** A filled circle without the [symbol]. */
    private fun inCircle(name: String, symbol: String) = icon(name, symbol + CIRCLE)

    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, viewportWidth = 960f, viewportHeight = 960f)
            // Their coordinates go from -960 to 0.
            .addGroup(translationY = 960f)
            .addPath(addPathNodes(path), fill = SolidColor(Color.Black))
            .clearGroup()
            .build()

    private const val CIRCLE =
        "M480-80q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-8" +
            "80q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Z"
}
