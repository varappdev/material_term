package dev.varapp.materialterm.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import dev.varapp.materialterm.core.TerminalSelection
import dev.varapp.materialterm.core.TerminalSession

@Composable
internal actual fun InputField(
    session: TerminalSession,
    isFocused: Boolean,
    selection: () -> TerminalSelection?,
    clearSelection: () -> Unit,
    interceptor: TerminalInputInterceptor?,
    style: TextStyle,
    modifier: Modifier,
) = TextFieldInput(session, isFocused, selection, clearSelection, style, modifier)

internal actual val drawsVertices: Boolean get() = true
