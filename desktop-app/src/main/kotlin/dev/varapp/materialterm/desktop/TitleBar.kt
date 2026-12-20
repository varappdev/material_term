package dev.varapp.materialterm.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.close
import dev.varapp.materialterm.desktop.resources.maximise
import dev.varapp.materialterm.desktop.resources.minimise
import dev.varapp.materialterm.desktop.resources.restore
import dev.varapp.materialterm.desktop.resources.settings
import dev.varapp.materialterm.desktop.window.WindowScope
import org.jetbrains.compose.resources.stringResource

/** For desktops that leave the title bar to the windows. */
@Composable
internal fun WindowScope.TitleBar(onOpenSettings: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val isFocused = LocalWindowInfo.current.isWindowFocused
    Surface(
        Modifier.fillMaxWidth().height(40.dp),
        color = if (isFocused) colors.surfaceContainerHigh else colors.surfaceContainerLow,
        contentColor = if (isFocused) colors.onSurface else colors.onSurfaceVariant,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxHeight().movesWindow().padding(horizontal = 16.dp), Alignment.CenterStart) {
                Text(
                    if (wantsAttention) "🔔 $title" else title,
                    style = googleSansFlexTypography().titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TitleBarButton(stringResource(Res.string.settings), Icons.Settings, onOpenSettings)
            TitleBarButton(stringResource(Res.string.minimise), Icons.Minimise, ::minimise)
            if (isMaximised) {
                TitleBarButton(stringResource(Res.string.restore), Icons.Restore, ::toggleMaximised)
            } else {
                TitleBarButton(stringResource(Res.string.maximise), Icons.Maximise, ::toggleMaximised)
            }
            TitleBarButton(stringResource(Res.string.close), Icons.CloseInCircle, ::close)
            Box(Modifier.size(6.dp))
        }
    }
}

@Composable
private fun TitleBarButton(name: String, icon: ImageVector, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    Box(
        Modifier
            .size(32.dp)
            // The keyboard is for the terminal.
            .focusProperties { canFocus = false }
            .clickable(interactions, indication = null, role = Role.Button, onClick = onClick),
        Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = name,
            tint = if (isHovered) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Preview(name = "Title bar", widthDp = 600)
@Composable
private fun TitleBarPreview() = PreviewTheme { PreviewWindowScope().TitleBar(onOpenSettings = {}) }

@Preview(name = "Title bar, maximised, wanting attention", widthDp = 600)
@Composable
private fun TitleBarAttentionPreview() = PreviewTheme(isDark = true) {
    PreviewWindowScope(isDark = true, isMaximised = true, wantsAttention = true).TitleBar(onOpenSettings = {})
}
