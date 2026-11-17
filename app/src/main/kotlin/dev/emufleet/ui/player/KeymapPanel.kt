package dev.emufleet.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Gamepad
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emufleet.domain.keymap.GameControl
import dev.emufleet.domain.keymap.Keymap
import dev.emufleet.ui.theme.EmuColors
import java.awt.event.KeyEvent

/** Key sets a joystick can use. */
enum class DpadKeys(val label: String, val up: Int, val left: Int, val down: Int, val right: Int) {
    WASD("W A S D", KeyEvent.VK_W, KeyEvent.VK_A, KeyEvent.VK_S, KeyEvent.VK_D),
    ARROWS("Arrows", KeyEvent.VK_UP, KeyEvent.VK_LEFT, KeyEvent.VK_DOWN, KeyEvent.VK_RIGHT),
    IJKL("I J K L", KeyEvent.VK_I, KeyEvent.VK_J, KeyEvent.VK_K, KeyEvent.VK_L),
}

class KeymapPanelActions(
    val onAddTap: () -> Unit,
    val onAddDpad: () -> Unit,
    val onSelect: (String) -> Unit,
    val onDpadKeys: (String, DpadKeys) -> Unit,
    val onDpadRadius: (String, Float) -> Unit,
    val onDelete: (String) -> Unit,
    val onCancel: () -> Unit,
    val onSave: () -> Unit,
)

/** Side panel of the game controls editor. */
@Composable
fun KeymapPanel(
    draft: Keymap,
    appName: String?,
    selectedId: String?,
    actions: KeymapPanelActions,
    modifier: Modifier = Modifier,
) {
    val selected = draft.controls.firstOrNull { it.id == selectedId }

    Column(modifier.width(300.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface).padding(16.dp)) {
        Text("Game controls", style = MaterialTheme.typography.titleMedium)
        Text(
            "For: ${appName ?: "any app"}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = actions.onAddTap, modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.TouchApp, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Tap")
            }
            OutlinedButton(onClick = actions.onAddDpad, modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.Gamepad, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Joystick")
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Drag controls onto the game. Select one and press a key to assign it. Delete removes it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ------------------------------------------------------------ selected control
        if (selected != null) {
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.fillMaxWidth()
                    .background(EmuColors.AccentDim.copy(alpha = 0.35f), MaterialTheme.shapes.medium)
                    .padding(12.dp),
            ) {
                when (selected) {
                    is GameControl.Tap -> {
                        Text("Tap button", style = MaterialTheme.typography.labelLarge)
                        Text(
                            if (selected.key == 0) "Press a key now to assign it" else "Key: ${keyLabel(selected.key)} · press another key to change",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (selected.key == 0) EmuColors.Booting else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is GameControl.Dpad -> {
                        Text("Joystick", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            DpadKeys.entries.forEach { set ->
                                FilterChip(
                                    selected = selected.up == set.up && selected.left == set.left,
                                    onClick = { actions.onDpadKeys(selected.id, set) },
                                    label = { Text(set.label) },
                                )
                            }
                        }
                        Text("Size", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(
                            value = selected.radius,
                            onValueChange = { actions.onDpadRadius(selected.id, it) },
                            valueRange = MIN_RADIUS..MAX_RADIUS,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(8.dp))

        // ------------------------------------------------------------ list
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(draft.controls, key = { it.id }) { control ->
                val isSelected = control.id == selectedId
                Row(
                    Modifier.fillMaxWidth()
                        .border(1.dp, if (isSelected) EmuColors.Accent else MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                        .clickable { actions.onSelect(control.id) }
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (control is GameControl.Dpad) Icons.Outlined.Gamepad else Icons.Outlined.TouchApp,
                        null,
                        Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when (control) {
                            is GameControl.Tap -> "Tap · ${keyLabel(control.key)}"
                            is GameControl.Dpad -> "Joystick · ${control.keys.joinToString(" ") { keyLabel(it) }}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { actions.onDelete(control.id) }) { Icon(Icons.Outlined.Delete, "Delete") }
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = actions.onCancel) { Text("Cancel") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = actions.onSave) { Text("Save") }
        }
    }
}

const val MIN_RADIUS = 0.05f
const val MAX_RADIUS = 0.3f
