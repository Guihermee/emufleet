package dev.emufleet.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.ViewModule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emufleet.domain.macro.Macro
import dev.emufleet.domain.macro.Playback
import dev.emufleet.domain.macro.PlaybackOptions
import dev.emufleet.ui.components.Tooltip
import dev.emufleet.ui.theme.EmuColors

private val REPEAT_OPTIONS = listOf(1 to "1×", 5 to "5×", 10 to "10×", 0 to "∞")
private val INTERVAL_OPTIONS = listOf(0L to "0s", 1_000L to "1s", 3_000L to "3s", 10_000L to "10s")
private val SPEED_OPTIONS = listOf(0.5 to "0.5×", 1.0 to "1×", 2.0 to "2×", 4.0 to "4×")

/** Callbacks of the macro panel. */
class MacroPanelActions(
    val onRecord: () -> Unit,
    val onPlay: (Macro, PlaybackOptions) -> Unit,
    val onPlayOnAll: (Macro, PlaybackOptions) -> Unit,
    val onStop: () -> Unit,
    val onRename: (Macro) -> Unit,
    val onDelete: (Macro) -> Unit,
)

/** Side panel listing saved macros, with repeat / interval / speed options and playback status. */
@Composable
fun MacroPanel(
    macros: List<Macro>,
    playback: Playback?,
    recording: Boolean,
    runningInstances: Int,
    actions: MacroPanelActions,
    modifier: Modifier = Modifier,
) {
    var options by remember { mutableStateOf(PlaybackOptions(repeat = 0)) }

    Column(modifier.width(300.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface).padding(16.dp)) {
        Text("Macros", style = MaterialTheme.typography.titleMedium)
        Text(
            "Record your taps once and replay them as many times as you want.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))

        Button(
            onClick = actions.onRecord,
            enabled = !recording,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = EmuColors.Error, contentColor = MaterialTheme.colorScheme.onError),
        ) {
            Icon(Icons.Outlined.FiberManualRecord, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (recording) "Recording…" else "Record new macro")
        }

        if (playback != null) {
            Spacer(Modifier.height(12.dp))
            PlaybackCard(playback, actions.onStop)
        }

        Spacer(Modifier.height(16.dp))
        OptionRow("Repeat", REPEAT_OPTIONS, options.repeat) { options = options.copy(repeat = it) }
        OptionRow("Pause between runs", INTERVAL_OPTIONS, options.intervalMs) { options = options.copy(intervalMs = it) }
        OptionRow("Speed", SPEED_OPTIONS, options.speed) { options = options.copy(speed = it) }

        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(8.dp))

        if (macros.isEmpty()) {
            Text(
                "No macros yet. Press record, use the device as usual, then stop.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(macros, key = { it.id }) { macro ->
                MacroRow(macro, runningInstances, options, actions)
            }
        }
    }
}

@Composable
private fun PlaybackCard(playback: Playback, onStop: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(EmuColors.AccentDim.copy(alpha = 0.5f), MaterialTheme.shapes.medium)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Playing", style = MaterialTheme.typography.labelSmall, color = EmuColors.Accent)
            Text(playback.macroName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val total = if (playback.totalRuns == 0) "∞" else playback.totalRuns.toString()
            Text("Run ${playback.run} of $total", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(onClick = onStop) {
            Icon(Icons.Outlined.Stop, null, Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Stop")
        }
    }
}

@Composable
private fun <T> OptionRow(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { (value, text) ->
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(text) })
        }
    }
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun MacroRow(macro: Macro, runningInstances: Int, options: PlaybackOptions, actions: MacroPanelActions) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(macro.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${macro.actionCount} actions · ${"%.1f".format(macro.durationMs / 1000.0)}s",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Tooltip("Play on this instance") {
            IconButton(onClick = { actions.onPlay(macro, options) }) {
                Box(Modifier.size(30.dp).background(EmuColors.Accent, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.PlayArrow, "Play", tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
            DropdownMenu(menu, { menu = false }) {
                MenuEntry(Icons.Outlined.ViewModule, "Play on all running ($runningInstances)", runningInstances > 1) {
                    menu = false; actions.onPlayOnAll(macro, options)
                }
                MenuEntry(Icons.Outlined.Edit, "Rename", true) { menu = false; actions.onRename(macro) }
                MenuEntry(Icons.Outlined.Delete, "Delete", true) { menu = false; actions.onDelete(macro) }
            }
        }
    }
}

@Composable
private fun MenuEntry(icon: ImageVector, text: String, enabled: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, null) }, onClick = onClick, enabled = enabled)
}
