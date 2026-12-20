package dev.varapp.materialterm.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLocalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.varapp.materialterm.core.SessionState
import dev.varapp.materialterm.core.TerminalImage
import dev.varapp.materialterm.core.TerminalPalette
import dev.varapp.materialterm.core.TerminalSession
import java.io.File
import java.io.IOException
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import dev.varapp.materialterm.desktop.language.LocalLanguage
import dev.varapp.materialterm.desktop.language.localization
import dev.varapp.materialterm.desktop.language.useLanguage
import dev.varapp.materialterm.desktop.settings.ColorSource
import dev.varapp.materialterm.desktop.settings.SettingsPane
import dev.varapp.materialterm.desktop.settings.SettingsStore
import dev.varapp.materialterm.desktop.settings.Theme
import dev.varapp.materialterm.desktop.settings.closest
import dev.varapp.materialterm.desktop.window.WindowScope
import dev.varapp.materialterm.desktop.window.runWindow
import dev.varapp.materialterm.pty.PtyConnector
import dev.varapp.materialterm.ui.Terminal
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.terminal_stopped
import org.jetbrains.compose.resources.stringResource

/** Runs the command given as arguments, or the user's shell. */
fun main(args: Array<String>) {
    nameProcess()
    runWindow(id = "material-term", title = DEFAULT_TITLE, width = 900, height = 600) { App(args.toList()) }
}

/** Programs such as fastfetch take the name of the process for that of the terminal, and it would be "java". */
private fun nameProcess() {
    val name = File("/proc/self/comm")
    // Only Linux has it. It cuts names off after 15 bytes.
    if (!name.exists()) return
    try {
        name.writeText("material-term")
    } catch (_: IOException) {
        // The terminal works just as well without it.
    }
}

@Composable
private fun WindowScope.App(command: List<String>) {
    val scope = rememberCoroutineScope()
    val store = remember { SettingsStore() }
    val settings = store.settings
    SaveChanges(store)
    LaunchedEffect(store) { store.watch() }
    remember(settings.language) { useLanguage(settings.language) }
    val session = remember {
        val start = integrateShell(command.ifEmpty { PtyConnector.defaultShell() }, System.getenv(), settings.cursor.blinking)
        TerminalSession(scope, PtyConnector(start.command, environment = start.environment), inflate = ::jvmInflate)
    }
    val sessionTitle by session.title.collectAsState()
    val state by session.state.collectAsState()

    LaunchedEffect(sessionTitle) { title = sessionTitle.ifEmpty { DEFAULT_TITLE } }
    LaunchedEffect(state) { if (state == SessionState.Closed(null)) close() }
    LaunchedEffect(session) {
        session.bells.collect {
            requestAttention()
            if (store.settings.bell) withContext(Dispatchers.IO) { ringBell() }
        }
    }

    val isDark = when (settings.theme) {
        Theme.System -> isDark
        Theme.Light -> false
        Theme.Dark -> true
    }
    val customColors = settings.colors.takeIf { settings.colorSource == ColorSource.Custom }
    val theme = if (settings.colorSource == ColorSource.Theme) store.themes.closest(settings.colorTheme, isDark) else null
    val themeColors = theme?.colors(isDark)
    val colors = remember(customColors, themeColors, isDark) {
        themeColors?.toColorScheme() ?: customColors?.toColorScheme(isDark) ?: defaultColorScheme(isDark)
    }
    val palette = themeColors?.palette ?: terminalPalette(colors, if (isDark) TerminalPalette.Dark else TerminalPalette.Light)
    LaunchedEffect(session, palette) { session.setPalette(palette) }
    LaunchedEffect(session, settings.cursor) { session.setCursorStyle(settings.cursor) }
    LaunchedEffect(session, settings.maxHistory) { session.setMaxHistory(settings.maxHistory) }
    val font = remember(settings.fontFamily) { terminalFont(settings.fontFamily) }
    LaunchedEffect(session, font, settings.fontSize) { session.setFont(font.name, settings.fontSize) }

    var showsSettings by remember { mutableStateOf(false) }
    val terminalFocus = remember { FocusRequester() }
    fun toggleSettings() {
        showsSettings = !showsSettings
        // The pane takes the focus itself.
        if (!showsSettings) terminalFocus.requestFocus()
    }

    val shownColors = fadingColorScheme(colors)
    MaterialExpressiveTheme(shownColors.value) {
        CompositionLocalProvider(LocalLanguage provides settings.language, LocalLocalization provides localization()) {
            // Stands out from the windows behind it, where nothing else draws its edges.
            val border = if (needsTitleBar && !isMaximised) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null
            val shortcuts = Modifier.onPreviewKeyEvent { event ->
                val isShortcut = event.key == Key.Comma && (event.isCtrlPressed || event.isMetaPressed)
                if (isShortcut && event.type == KeyEventType.KeyDown) toggleSettings()
                isShortcut
            }
            val opacity = settings.opacity / 100f
            val background = MaterialTheme.colorScheme.surface.copy(alpha = opacity)
            // Transparent, because two translucent backgrounds on top of each other would be less so.
            Surface(
                Modifier.fillMaxSize().then(shortcuts),
                color = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = border,
            ) {
                Column(Modifier.padding(border?.width ?: 0.dp)) {
                    if (needsTitleBar) TitleBar(::toggleSettings)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        Terminal(
                            session,
                            Modifier.fillMaxSize().margin(8.dp, background),
                            fontFamily = font.family,
                            platformStyle = font.platformStyle,
                            // sp are pixels at a scale of 1, where there are 96 to an inch, and points 72.
                            fontSize = (settings.fontSize * 96 / 72).sp,
                            backgroundOpacity = opacity,
                            // Programs can choose another one, which doesn't fade.
                            backgroundColor = { if (it == colors.surface) shownColors.value.surface else it },
                            focusRequester = terminalFocus,
                            primarySelection = primarySelection,
                            onOpenLink = { scope.launch(Dispatchers.IO) { openLink(it) } },
                            imageBitmap = ::skiaImageBitmap,
                        )
                        ProgressBar(session, Modifier.align(Alignment.TopCenter).padding(horizontal = 8.dp))
                        SizeOverlay(session, Modifier.align(Alignment.Center))
                        SlidingSettings(showsSettings, store, isDark, ::toggleSettings, Modifier.align(Alignment.CenterEnd))
                    }
                    store.problem?.let { Problem(it.text()) }
                    (state as? SessionState.Closed)?.cause?.let {
                        Problem(stringResource(Res.string.terminal_stopped, it.message ?: it))
                    }
                }
            }
        }
    }
}

@Composable
private fun Problem(text: String) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.errorContainer) {
        Text(text, Modifier.padding(12.dp))
    }
}

/** A padding that is filled with [color], but not what is inside it. */
private fun Modifier.margin(width: Dp, color: Color) = this
    .drawBehind {
        // Whole pixels, like the padding.
        val inset = width.roundToPx().toFloat()
        clipRect(inset, inset, size.width - inset, size.height - inset, ClipOp.Difference) { drawRect(color) }
    }
    .padding(width)

@Composable
private fun SlidingSettings(isVisible: Boolean, store: SettingsStore, isDark: Boolean, onClose: () -> Unit, modifier: Modifier) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        isVisible,
        modifier,
        enter = slideInHorizontally(motion.defaultSpatialSpec()) { it },
        exit = slideOutHorizontally(motion.fastSpatialSpec()) { it },
    ) {
        val focus = remember { FocusRequester() }
        // Also when it opens again before it is gone.
        val isOpening = transition.targetState == EnterExitState.Visible
        LaunchedEffect(isOpening) { if (isOpening) focus.requestFocus() }
        SettingsPane(
            store.settings,
            store.themes,
            isDark,
            onChange = { store.settings = it },
            onClose = onClose,
            Modifier.padding(8.dp).widthIn(max = 400.dp).fillMaxSize().focusRequester(focus),
        )
    }
}

@Composable
private fun SaveChanges(store: SettingsStore) {
    LaunchedEffect(store) {
        snapshotFlow { store.settings }.collectLatest {
            // A slider changes them many times in a row.
            delay(500.milliseconds)
            withContext(Dispatchers.IO) { store.save() }
        }
    }
    DisposableEffect(store) { onDispose(store::save) }
}

private const val DEFAULT_TITLE = "Material Term"

/** Gives the terminal the colours of the rest of the app. */
private fun terminalPalette(colors: ColorScheme, base: TerminalPalette): TerminalPalette {
    fun Color.rgb() = toArgb() and 0xFFFFFF
    return base.copy(
        foreground = colors.onSurface.rgb(),
        background = colors.surface.rgb(),
        cursor = colors.primary.rgb(),
        selection = colors.secondaryContainer.rgb(),
    )
}

/** Uploads raw RGBA pixels directly to a Skia bitmap, avoiding the BMP round-trip used by the common fallback. */
private fun skiaImageBitmap(image: TerminalImage): ImageBitmap {
    val bytes = ByteArray(image.width * image.height * 4)
    image.copyRgbaTo(bytes)
    val info = ImageInfo(image.width, image.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
    val bitmap = Bitmap()
    bitmap.installPixels(info, bytes, image.width * 4)
    bitmap.setImmutable()
    return bitmap.asComposeImageBitmap()
}

/** Native zlib unpacking for `o=z` transfers and PNG IDAT streams. */
private fun jvmInflate(data: ByteArray, offset: Int, length: Int, limit: Int, expected: Int): ByteArray? {
    if (length < 2 || data[offset].toInt() and 0x0F != 8 || data[offset + 1].toInt() and 0x20 != 0) return null
    val inflater = Inflater()
    return try {
        inflater.setInput(data, offset, length)
        var out = ByteArray(expected.coerceIn(minOf(limit, 1024), limit))
        var size = 0
        while (!inflater.finished() && size < limit) {
            if (size == out.size) {
                out = out.copyOf(minOf(limit.toLong(), out.size.toLong() * 2).toInt())
            }
            val count = inflater.inflate(out, size, minOf(out.size, limit) - size)
            if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
            size += count
        }
        if (size == out.size) out else out.copyOf(size)
    } catch (_: DataFormatException) {
        null
    } finally {
        inflater.end()
    }
}
