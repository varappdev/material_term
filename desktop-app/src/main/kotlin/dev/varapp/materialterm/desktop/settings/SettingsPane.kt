package dev.varapp.materialterm.desktop.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.varapp.materialterm.core.CursorShape
import dev.varapp.materialterm.desktop.Icons
import dev.varapp.materialterm.desktop.PreviewTheme
import dev.varapp.materialterm.desktop.googleSansFlexTypography
import dev.varapp.materialterm.desktop.language.Language
import dev.varapp.materialterm.desktop.monospaceFonts
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.appearance
import dev.varapp.materialterm.desktop.resources.automatic_font
import dev.varapp.materialterm.desktop.resources.background_opacity
import dev.varapp.materialterm.desktop.resources.bar
import dev.varapp.materialterm.desktop.resources.bell
import dev.varapp.materialterm.desktop.resources.bell_description
import dev.varapp.materialterm.desktop.resources.blinking
import dev.varapp.materialterm.desktop.resources.blinking_description
import dev.varapp.materialterm.desktop.resources.block
import dev.varapp.materialterm.desktop.resources.close_settings
import dev.varapp.materialterm.desktop.resources.cursor
import dev.varapp.materialterm.desktop.resources.cursor_shape
import dev.varapp.materialterm.desktop.resources.dark
import dev.varapp.materialterm.desktop.resources.font
import dev.varapp.materialterm.desktop.resources.font_size
import dev.varapp.materialterm.desktop.resources.history_rows
import dev.varapp.materialterm.desktop.resources.language
import dev.varapp.materialterm.desktop.resources.light
import dev.varapp.materialterm.desktop.resources.percent
import dev.varapp.materialterm.desktop.resources.reset_settings
import dev.varapp.materialterm.desktop.resources.settings
import dev.varapp.materialterm.desktop.resources.system
import dev.varapp.materialterm.desktop.resources.terminal
import dev.varapp.materialterm.desktop.resources.theme
import dev.varapp.materialterm.desktop.resources.underline
import java.text.NumberFormat
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Changes apply at once, so that the terminal next to it shows what they do. It needs the focus for its keys. */
@Composable
internal fun SettingsPane(
    settings: Settings,
    themes: List<ColorTheme>,
    /** Which of the [themes] to offer. */
    isDark: Boolean,
    onChange: (Settings) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MaterialTheme(typography = googleSansFlexTypography()) {
        Pane(settings, themes, isDark, onChange, onClose, modifier)
    }
}

@Composable
private fun Pane(
    settings: Settings,
    themes: List<ColorTheme>,
    isDark: Boolean,
    onChange: (Settings) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    Surface(
        modifier
            .onKeyEvent { event ->
                (event.key == Key.Escape).also { if (it && event.type == KeyEventType.KeyDown) onClose() }
            }
            .focusable(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = 6.dp,
    ) {
        Column {
            Row(Modifier.padding(start = 24.dp, top = 16.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val style = MaterialTheme.typography.headlineSmallEmphasized
                Text(stringResource(Res.string.settings), Modifier.weight(1f), style = style)
                FilledTonalIconButton(onClose, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Close, stringResource(Res.string.close_settings))
                }
            }
            Column(Modifier.verticalWheelScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                Group(stringResource(Res.string.appearance)) {
                    val languages = listOf(null) + Language.entries
                    Menu(
                        stringResource(Res.string.language),
                        languages,
                        settings.language,
                        { it?.label ?: stringResource(Res.string.system) },
                        position(0, 5),
                    ) { onChange(settings.copy(language = it)) }
                    val themeName = stringResource(Res.string.theme)
                    Choice(themeName, Theme.entries, settings.theme, { stringResource(it.label) }, position(1, 5)) {
                        onChange(settings.copy(theme = it))
                    }
                    FontChoice(settings.fontFamily, position(2, 5)) { onChange(settings.copy(fontFamily = it)) }
                    Number(
                        stringResource(Res.string.font_size),
                        settings.fontSize,
                        Settings.FONT_SIZES,
                        Settings.FONT_SIZE_STEP,
                        // The file may have any size, such as 11.25.
                        NumberFormat.getInstance().apply { maximumFractionDigits = 2 }.format(settings.fontSize),
                        position(3, 5),
                    ) { onChange(settings.copy(fontSize = it)) }
                    Number(
                        stringResource(Res.string.background_opacity),
                        settings.opacity,
                        Settings.OPACITIES,
                        step = 5,
                        { stringResource(Res.string.percent, it) },
                        position(4, 5),
                    ) { onChange(settings.copy(opacity = it)) }
                }
                ColorsGroup(settings, themes, isDark, onChange)
                Group(stringResource(Res.string.cursor)) {
                    val cursor = settings.cursor
                    val shapeName = stringResource(Res.string.cursor_shape)
                    Choice(shapeName, CursorShape.entries, cursor.shape, { stringResource(it.label) }, position(0, 2)) {
                        onChange(settings.copy(cursor = cursor.copy(shape = it)))
                    }
                    Toggle(
                        stringResource(Res.string.blinking),
                        stringResource(Res.string.blinking_description),
                        cursor.blinking,
                        position(1, 2),
                    ) { onChange(settings.copy(cursor = cursor.copy(blinking = it))) }
                }
                Group(stringResource(Res.string.terminal)) {
                    Choice(
                        stringResource(Res.string.history_rows),
                        Settings.HISTORY_SIZES,
                        settings.maxHistory,
                        { "%,d".format(it) },
                        position(0, 2),
                    ) { onChange(settings.copy(maxHistory = it)) }
                    Toggle(
                        stringResource(Res.string.bell),
                        stringResource(Res.string.bell_description),
                        settings.bell,
                        position(1, 2),
                    ) { onChange(settings.copy(bell = it)) }
                }
                // Always enabled, because the keyboard focus would be lost with it.
                TextButton(
                    { onChange(Settings()) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.align(Alignment.End).padding(top = 8.dp),
                ) { Text(stringResource(Res.string.reset_settings)) }
            }
        }
    }
}

private val Theme.label: StringResource get() = when (this) {
    Theme.System -> Res.string.system
    Theme.Light -> Res.string.light
    Theme.Dark -> Res.string.dark
}

private val CursorShape.label: StringResource get() = when (this) {
    CursorShape.Block -> Res.string.block
    CursorShape.Underline -> Res.string.underline
    CursorShape.Bar -> Res.string.bar
}

@Composable
internal fun Group(name: String, items: @Composable () -> Unit) {
    Text(
        name,
        Modifier.padding(start = 8.dp, top = 16.dp, bottom = 8.dp),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmallEmphasized,
    )
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) { items() }
}

/** The shapes of an item in a [Group]. */
@Composable
internal fun position(index: Int, count: Int): ListItemShapes = ListItemDefaults.segmentedShapes(index, count)

@Composable
internal fun <T> Choice(
    name: String,
    options: List<T>,
    chosen: T,
    label: @Composable (T) -> String,
    shapes: ListItemShapes,
    onChoose: (T) -> Unit,
) {
    SegmentedListItem(
        shapes,
        supportingContent = {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                options.forEachIndexed { index, option ->
                    ToggleButton(
                        checked = option == chosen,
                        onCheckedChange = { onChoose(option) },
                        modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                        shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        // The text is in the middle anyway, and narrow windows need the room.
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        },
    ) { Text(name) }
}

@Composable
private fun Toggle(name: String, description: String, isOn: Boolean, shapes: ListItemShapes, onChange: (Boolean) -> Unit) {
    val colors = ListItemDefaults.segmentedColors()
    SegmentedListItem(
        checked = isOn,
        onCheckedChange = onChange,
        // The switch shows it already.
        shapes = shapes.copy(selectedShape = shapes.shape),
        colors = colors.copy(
            selectedContainerColor = colors.containerColor,
            selectedContentColor = colors.contentColor,
            selectedSupportingContentColor = colors.supportingContentColor,
        ),
        supportingContent = { Text(description) },
        trailingContent = { Switch(isOn, onCheckedChange = null) },
        verticalAlignment = Alignment.CenterVertically,
    ) { Text(name) }
}

@Composable
internal fun Number(
    name: String,
    value: Int,
    range: IntRange,
    step: Int,
    label: @Composable (Int) -> String,
    shapes: ListItemShapes,
    onChange: (Int) -> Unit,
) = Number(name, value.toFloat(), range.first.toFloat()..range.last.toFloat(), step.toFloat(), label(value), shapes) {
    onChange(it.roundToInt())
}

/** A number from [range] in steps of [step]. */
@Composable
internal fun Number(
    name: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    label: String,
    shapes: ListItemShapes,
    onChange: (Float) -> Unit,
) {
    val state = remember {
        SliderState(value, ((range.endInclusive - range.start) / step).roundToInt() - 1, range)
    }
    state.value = value
    SegmentedListItem(
        shapes,
        // As wide for every number, because the slider gets the rest and would move under the mouse.
        trailingContent = { Text(label, Modifier.widthIn(min = 40.dp), textAlign = TextAlign.End) },
        supportingContent = {
            Slider(state, { onChange(range.start + ((it - range.start) / step).roundToInt() * step) })
        },
    ) { Text(name) }
}

@Composable
private fun FontChoice(chosen: String?, shapes: ListItemShapes, onChoose: (String?) -> Unit) {
    val installed by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { monospaceFonts } }
    val options = listOf(null) + installed
    Menu(stringResource(Res.string.font), options, chosen, { it ?: stringResource(Res.string.automatic_font) }, shapes, onChoose)
}

/** For more options than a [Choice] has room for. */
@Composable
internal fun <T> Menu(
    name: String,
    options: List<T>,
    chosen: T,
    label: @Composable (T) -> String,
    shapes: ListItemShapes,
    onChoose: (T) -> Unit,
) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        SegmentedListItem(
            onClick = { isOpen = true },
            shapes = shapes,
            supportingContent = { Text(label(chosen)) },
            trailingContent = { Icon(Icons.DropDown, contentDescription = null) },
        ) { Text(name) }
        DropdownMenuPopup(isOpen, { isOpen = false }) {
            DropdownMenuGroup(MenuDefaults.groupShapes(), Modifier.heightIn(max = 320.dp).verticalWheelScroll(rememberScrollState())) {
                options.forEachIndexed { index, option ->
                    SelectableDropdownMenuItem(
                        selected = option == chosen,
                        onClick = {
                            onChoose(option)
                            isOpen = false
                        },
                        text = { Text(label(option)) },
                        shapes = MenuDefaults.itemShape(index, options.size),
                    )
                }
            }
        }
    }
}

/** Interactive, so that the IDE's interactive mode can change the settings. */
@Composable
private fun SettingsPanePreview(isDark: Boolean, initial: Settings = Settings()) {
    PreviewTheme(isDark) {
        var settings by remember { mutableStateOf(initial) }
        SettingsPane(settings, builtInThemes.values.toList(), isDark, onChange = { settings = it }, onClose = {}, Modifier.padding(8.dp))
    }
}

@Preview(name = "Settings, light", widthDp = 400, heightDp = 900)
@Composable
private fun SettingsPaneLightPreview() = SettingsPanePreview(isDark = false)

@Preview(name = "Settings, dark", widthDp = 400, heightDp = 900)
@Composable
private fun SettingsPaneDarkPreview() = SettingsPanePreview(isDark = true)

@Preview(name = "Settings, custom colours", widthDp = 400, heightDp = 1200)
@Composable
private fun SettingsPaneCustomColorsPreview() = SettingsPanePreview(isDark = true, Settings(colorSource = ColorSource.Custom))
