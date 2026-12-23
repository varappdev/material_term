package dev.varapp.materialterm.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import dev.varapp.materialterm.core.TerminalSelection
import dev.varapp.materialterm.core.TerminalSession

/** Takes the keyboard. [modifier] puts it at the cursor, where input methods show what they compose. */
@Composable
internal expect fun InputField(
    session: TerminalSession,
    isFocused: Boolean,
    selection: () -> TerminalSelection?,
    clearSelection: () -> Unit,
    interceptor: TerminalInputInterceptor?,
    style: TextStyle,
    modifier: Modifier,
)

/** Whether the canvas of the platform can draw vertices with a colour each. */
internal expect val drawsVertices: Boolean
