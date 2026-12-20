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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.materialkolor.dynamiccolor.ColorSpec.SpecVersion
import com.materialkolor.dynamiccolor.Variant
import dev.varapp.materialterm.desktop.PreviewTheme
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.android_instructions
import dev.varapp.materialterm.desktop.resources.android_theme
import dev.varapp.materialterm.desktop.resources.color
import dev.varapp.materialterm.desktop.resources.color_source
import dev.varapp.materialterm.desktop.resources.color_theme
import dev.varapp.materialterm.desktop.resources.colors
import dev.varapp.materialterm.desktop.resources.content
import dev.varapp.materialterm.desktop.resources.contrast
import dev.varapp.materialterm.desktop.resources.copy_command
import dev.varapp.materialterm.desktop.resources.expressive
import dev.varapp.materialterm.desktop.resources.fidelity
import dev.varapp.materialterm.desktop.resources.from_material
import dev.varapp.materialterm.desktop.resources.from_own
import dev.varapp.materialterm.desktop.resources.from_theme
import dev.varapp.materialterm.desktop.resources.fruit_salad
import dev.varapp.materialterm.desktop.resources.material_3
import dev.varapp.materialterm.desktop.resources.material_3_expressive
import dev.varapp.materialterm.desktop.resources.material_version
import dev.varapp.materialterm.desktop.resources.missing_theme
import dev.varapp.materialterm.desktop.resources.monochrome
import dev.varapp.materialterm.desktop.resources.neutral
import dev.varapp.materialterm.desktop.resources.no_android_theme
import dev.varapp.materialterm.desktop.resources.paste_json
import dev.varapp.materialterm.desktop.resources.percent
import dev.varapp.materialterm.desktop.resources.rainbow
import dev.varapp.materialterm.desktop.resources.second_color
import dev.varapp.materialterm.desktop.resources.style
import dev.varapp.materialterm.desktop.resources.tonal_spot
import dev.varapp.materialterm.desktop.resources.two_colors
import dev.varapp.materialterm.desktop.resources.vibrant
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ColorsGroup(settings: Settings, themes: List<ColorTheme>, isDark: Boolean, onChange: (Settings) -> Unit) {
    val colors = settings.colors
    fun change(colors: CustomColors) = onChange(settings.copy(colorSource = ColorSource.Custom, colors = colors))

    // How many there are decides on their shapes.
    val items = buildList<@Composable (ListItemShapes) -> Unit> {
        add { shapes ->
            val name = stringResource(Res.string.color_source)
            Choice(name, ColorSource.entries, settings.colorSource, { stringResource(it.label) }, shapes) {
                onChange(settings.copy(colorSource = it))
            }
        }
        if (settings.colorSource == ColorSource.Theme) {
            add { shapes ->
                val names = themes.associate { it.id to it.name }
                val options = themes.filter { it.has(isDark) }.map { it.id }
                val shown = themes.closest(settings.colorTheme, isDark)?.id ?: settings.colorTheme
                Menu(
                    stringResource(Res.string.color_theme),
                    options,
                    shown,
                    { names[it] ?: stringResource(Res.string.missing_theme, it) },
                    shapes,
                ) { onChange(settings.copy(colorTheme = it)) }
            }
        }
        if (settings.colorSource == ColorSource.Custom) {
            add { shapes -> Seed(stringResource(Res.string.color), colors.seed, shapes) { change(colors.copy(seed = it)) } }
            if (colors.style == Variant.CMF) {
                add { shapes ->
                    Seed(stringResource(Res.string.second_color), colors.secondSeed, shapes) {
                        change(colors.copy(secondSeed = it))
                    }
                }
            }
            add { shapes ->
                Menu(stringResource(Res.string.style), STYLES, colors.style, { stringResource(it.label) }, shapes) {
                    change(colors.copy(style = it))
                }
            }
            if (colors.style in CustomColors.STYLES_WITH_SPECS) {
                add { shapes ->
                    val name = stringResource(Res.string.material_version)
                    Choice(name, SPECS, colors.spec, { stringResource(it.label) }, shapes) {
                        change(colors.copy(spec = it))
                    }
                }
            }
            add { shapes ->
                Number(
                    stringResource(Res.string.contrast),
                    colors.contrast,
                    CustomColors.CONTRASTS,
                    step = 10,
                    { stringResource(Res.string.percent, it) },
                    shapes,
                ) { change(colors.copy(contrast = it)) }
            }
        }
        if (settings.colorSource != ColorSource.Theme) add { shapes -> AndroidTheme(colors, shapes, ::change) }
    }
    Group(stringResource(Res.string.colors)) { items.forEachIndexed { index, item -> item(position(index, items.size)) } }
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
                Text(stringResource(Res.string.android_instructions))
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
                    ) { Text(stringResource(Res.string.paste_json)) }
                    TextButton(
                        { scope.launch { clipboard.setClipEntry(ClipEntry(StringSelection(ANDROID_COMMAND))) } },
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(stringResource(Res.string.copy_command)) }
                }
                if (hasFailed) {
                    Text(
                        stringResource(Res.string.no_android_theme),
                        Modifier.padding(top = 8.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
    ) { Text(stringResource(Res.string.android_theme)) }
}

private const val ANDROID_COMMAND = "adb shell settings get secure theme_customization_overlay_packages"

private val ColorSource.label: StringResource get() = when (this) {
    ColorSource.Material -> Res.string.from_material
    ColorSource.Theme -> Res.string.from_theme
    ColorSource.Custom -> Res.string.from_own
}

private val SPECS = listOf(SpecVersion.SPEC_2021, SpecVersion.SPEC_2025)

private val SpecVersion.label: StringResource get() =
    if (this == SpecVersion.SPEC_2021) Res.string.material_3 else Res.string.material_3_expressive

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

private val Variant.label: StringResource get() = when (this) {
    Variant.MONOCHROME -> Res.string.monochrome
    Variant.NEUTRAL -> Res.string.neutral
    Variant.TONAL_SPOT -> Res.string.tonal_spot
    Variant.VIBRANT -> Res.string.vibrant
    Variant.EXPRESSIVE -> Res.string.expressive
    Variant.RAINBOW -> Res.string.rainbow
    Variant.FRUIT_SALAD -> Res.string.fruit_salad
    Variant.CONTENT -> Res.string.content
    Variant.FIDELITY -> Res.string.fidelity
    Variant.CMF -> Res.string.two_colors
}

@Composable
private fun ColorsGroupPreview(initial: Settings) {
    PreviewTheme {
        var settings by remember { mutableStateOf(initial) }
        Column(Modifier.padding(16.dp)) {
            ColorsGroup(settings, builtInThemes.values.toList(), isDark = false) { settings = it }
        }
    }
}

@Preview(name = "Colours from a theme", widthDp = 400)
@Composable
private fun ThemeColorsPreview() = ColorsGroupPreview(Settings(colorSource = ColorSource.Theme))

@Preview(name = "Custom colours", widthDp = 400)
@Composable
private fun CustomColorsPreview() = ColorsGroupPreview(Settings(colorSource = ColorSource.Custom))
