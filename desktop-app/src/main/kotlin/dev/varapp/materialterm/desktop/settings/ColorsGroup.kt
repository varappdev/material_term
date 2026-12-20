@file:OptIn(ExperimentalComposeUiApi::class) // To read and write a ClipEntry.

package dev.varapp.materialterm.desktop.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.asAwtTransferable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.materialkolor.dynamiccolor.ColorSpec.SpecVersion
import com.materialkolor.dynamiccolor.Variant
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import kotlinx.coroutines.launch

@Composable
internal fun ColorsGroup(settings: Settings, themes: List<ColorTheme>, isDark: Boolean, onChange: (Settings) -> Unit) {
    val colors = settings.colors
    fun change(colors: CustomColors) = onChange(settings.copy(colorSource = ColorSource.Custom, colors = colors))

    // How many there are decides on their shapes.
    val items = buildList<@Composable (ListItemShapes) -> Unit> {
        add { shapes ->
            Choice("Made from", ColorSource.entries, settings.colorSource, ColorSource::label, shapes) {
                onChange(settings.copy(colorSource = it))
            }
        }
        if (settings.colorSource == ColorSource.Theme) {
            add { shapes ->
                val names = themes.associate { it.id to it.name }
                val options = themes.filter { it.has(isDark) }.map { it.id }
                val shown = themes.closest(settings.colorTheme, isDark)?.id ?: settings.colorTheme
                Menu("Colour theme", options, shown, { names[it] ?: "$it (not found)" }, shapes) {
                    onChange(settings.copy(colorTheme = it))
                }
            }
        }
        if (settings.colorSource == ColorSource.Custom) {
            add { shapes -> Seed("Colour", colors.seed, shapes) { change(colors.copy(seed = it)) } }
            if (colors.style == Variant.CMF) {
                add { shapes -> Seed("Second colour", colors.secondSeed, shapes) { change(colors.copy(secondSeed = it)) } }
            }
            add { shapes -> Menu("Style", STYLES, colors.style, Variant::label, shapes) { change(colors.copy(style = it)) } }
            if (colors.style in CustomColors.STYLES_WITH_SPECS) {
                add { shapes ->
                    Choice("Version of Material", SPECS, colors.spec, SpecVersion::label, shapes) { change(colors.copy(spec = it)) }
                }
            }
            add { shapes ->
                Number("Contrast", colors.contrast, CustomColors.CONTRASTS, step = 10, { "$it%" }, shapes) {
                    change(colors.copy(contrast = it))
                }
            }
        }
        if (settings.colorSource != ColorSource.Theme) add { shapes -> AndroidTheme(colors, shapes, ::change) }
    }
    Group("Colours") { items.forEachIndexed { index, item -> item(position(index, items.size)) } }
}

@Composable
private fun Seed(name: String, color: Int, shapes: ListItemShapes, onChange: (Int) -> Unit) {
    val text = rememberTextFieldState(color.toHexColor())
    val latestColor by rememberUpdatedState(color)
    val latestOnChange by rememberUpdatedState(onChange)
    LaunchedEffect(text) {
        snapshotFlow { text.text.toString().parseHexColor() }.collect { if (it != null && it != latestColor) latestOnChange(it) }
    }
    LaunchedEffect(color) {
        // Leaves it as it is being typed.
        if (text.text.toString().parseHexColor() != color) text.setTextAndPlaceCursorAtEnd(color.toHexColor())
    }
    SegmentedListItem(
        shapes,
        supportingContent = {
            OutlinedTextField(
                text,
                Modifier.fillMaxWidth().padding(top = 8.dp).semantics { contentDescription = name },
                leadingIcon = {
                    val outline = MaterialTheme.colorScheme.outline
                    Box(Modifier.size(24.dp).background(Color(0xFF shl 24 or color), CircleShape).border(1.dp, outline, CircleShape))
                },
                isError = text.text.toString().parseHexColor() == null,
                lineLimits = TextFieldLineLimits.SingleLine,
            )
        },
    ) { Text(name) }
}

@Composable
private fun AndroidTheme(colors: CustomColors, shapes: ListItemShapes, onChange: (CustomColors) -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    var hasFailed by remember { mutableStateOf(false) }
    SegmentedListItem(
        shapes,
        supportingContent = {
            Column {
                Text("Run this command, copy the JSON that it prints, and paste it here.")
                Text(ANDROID_COMMAND, Modifier.padding(top = 8.dp), fontFamily = FontFamily.Monospace)
                Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        {
                            scope.launch {
                                val content = clipboard.getClipEntry()?.asAwtTransferable
                                    ?.takeIf { it.isDataFlavorSupported(DataFlavor.stringFlavor) }
                                val json = content?.getTransferData(DataFlavor.stringFlavor) as? String
                                val theme = json?.let(colors::withAndroidTheme)
                                hasFailed = theme == null
                                theme?.let(onChange)
                            }
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) { Text("Paste JSON") }
                    TextButton(
                        { scope.launch { clipboard.setClipEntry(ClipEntry(StringSelection(ANDROID_COMMAND))) } },
                        shapes = ButtonDefaults.shapes(),
                    ) { Text("Copy command") }
                }
                if (hasFailed) {
                    Text(
                        "The clipboard has no theme from Android.",
                        Modifier.padding(top = 8.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
    ) { Text("From an Android device") }
}

private const val ANDROID_COMMAND = "adb shell settings get secure theme_customization_overlay_packages"

private val ColorSource.label get() = when (this) {
    ColorSource.Material -> "Material"
    ColorSource.Theme -> "Theme"
    ColorSource.Custom -> "Your own"
}

private val SPECS = listOf(SpecVersion.SPEC_2021, SpecVersion.SPEC_2025)

private val SpecVersion.label get() = if (this == SpecVersion.SPEC_2021) "Material 3" else "Expressive"

/** From calm to colourful. */
private val STYLES = listOf(
    Variant.MONOCHROME,
    Variant.NEUTRAL,
    Variant.TONAL_SPOT,
    Variant.VIBRANT,
    Variant.EXPRESSIVE,
    Variant.RAINBOW,
    Variant.FRUIT_SALAD,
    Variant.CONTENT,
    Variant.FIDELITY,
    Variant.CMF,
)

private val Variant.label get() = when (this) {
    Variant.MONOCHROME -> "Monochrome"
    Variant.NEUTRAL -> "Neutral"
    Variant.TONAL_SPOT -> "Tonal spot"
    Variant.VIBRANT -> "Vibrant"
    Variant.EXPRESSIVE -> "Expressive"
    Variant.RAINBOW -> "Rainbow"
    Variant.FRUIT_SALAD -> "Fruit salad"
    Variant.CONTENT -> "Content"
    Variant.FIDELITY -> "Fidelity"
    Variant.CMF -> "Two colours (CMF)"
}
