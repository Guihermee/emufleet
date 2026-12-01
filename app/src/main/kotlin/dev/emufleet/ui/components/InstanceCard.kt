package dev.emufleet.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.InstallDesktop
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emufleet.core.physical.PhysicalDevice
import dev.emufleet.domain.Instance
import dev.emufleet.domain.InstanceStatus
import dev.emufleet.ui.theme.EmuColors
import dev.emufleet.ui.theme.color
import dev.emufleet.ui.theme.label

/** Everything a card can ask the screen to do. */
data class InstanceActions(
    val onStart: () -> Unit,
    val onStop: () -> Unit,
    val onOpen: () -> Unit,
    val onInstallApk: () -> Unit,
    val onLaunchApp: () -> Unit,
    val onEdit: () -> Unit,
    val onColdBoot: () -> Unit,
    val onWipe: () -> Unit,
    val onDelete: () -> Unit,
)

@Composable
fun InstanceCard(
    instance: Instance,
    busy: Boolean,
    actions: InstanceActions,
    modifier: Modifier = Modifier,
) {
    val status = instance.status
    val running = status == InstanceStatus.RUNNING
    val wireless = PhysicalDevice.isWireless(instance.serial.orEmpty())
    val borderColor by animateColorAsState(if (running) EmuColors.AccentDim else MaterialTheme.colorScheme.outline)

    Card(
        modifier = modifier.border(1.dp, borderColor, MaterialTheme.shapes.large),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(16.dp)) {
            // Header: device icon, name, API level, menu
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).background(status.color().copy(alpha = 0.15f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (instance.avd.screen.isTablet) Icons.Outlined.TabletAndroid else Icons.Outlined.PhoneAndroid, null, tint = status.color())
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(instance.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            when {
                                instance.isPhysical ->
                                    append(if (wireless) "Wi-Fi device" else "USB device")
                                instance.managedByEmuFleet ->
                                    append(if (instance.avd.screen.isTablet) "Tablet" else "Phone")
                                else -> append("BlueStacks")
                            }
                            if (instance.avd.apiLevel.isNotBlank()) append(" · Android API ${instance.avd.apiLevel}")
                            if (instance.avd.hasPlayStore) append(" · Play Store")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (instance.managedByEmuFleet) OverflowMenu(instance, actions)
            }

            Spacer(Modifier.height(14.dp))
            StatusPill(status, instance.serial)

            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // A physical device has no RAM, cores or storage of ours to report: what matters
                // is how it is attached.
                if (instance.isPhysical) {
                    Spec(Icons.Outlined.PhoneAndroid, if (wireless) "Wi-Fi" else "USB")
                } else {
                    Spec(Icons.Outlined.Storage, "${instance.avd.ramMb / 1024.0}".removeSuffix(".0") + " GB")
                    Spec(Icons.Outlined.Memory, "${instance.avd.cores} cores")
                    // BlueStacks does not expose its internal storage; the config has no such value.
                    if (instance.managedByEmuFleet) Spec(Icons.Outlined.SdStorage, "${instance.avd.storageGb} GB")
                }
                if (instance.avd.width > 0) Spec(Icons.Outlined.AspectRatio, "${instance.avd.width}×${instance.avd.height}")
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(12.dp))

            // Actions
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (status) {
                    InstanceStatus.STOPPED -> if (instance.isPhysical) {
                        // Nothing here can power a phone on: the button only asks adb to look again.
                        Button(onClick = actions.onStart) {
                            Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Reconnect")
                        }
                    } else Button(onClick = actions.onStart) {
                        Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Start")
                    }
                    InstanceStatus.STOPPING -> Button(onClick = {}, enabled = false) { Text("Stopping…") }
                    InstanceStatus.RUNNING -> {
                        Button(onClick = actions.onOpen) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open")
                        }
                        if (!instance.isPhysical || wireless) {
                            Spacer(Modifier.width(8.dp))
                            val label = if (instance.isPhysical) "Disconnect" else "Stop"
                            Tooltip(label) {
                                IconButton(onClick = actions.onStop) { Icon(Icons.Outlined.Stop, label) }
                            }
                        }
                    }
                    else -> Button(
                        onClick = actions.onStop,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Stop")
                    }
                }
                Spacer(Modifier.weight(1f))
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                ActionIcon(Icons.Outlined.InstallDesktop, "Install APK", running && !busy, actions.onInstallApk)
                ActionIcon(Icons.Outlined.Apps, "Open app", running, actions.onLaunchApp)
            }
        }
    }
}

@Composable
private fun StatusPill(status: InstanceStatus, serial: String?) {
    val transitioning = status == InstanceStatus.STARTING || status == InstanceStatus.BOOTING || status == InstanceStatus.STOPPING
    val pulse = rememberInfiniteTransition()
    val alpha by pulse.animateFloat(1f, 0.3f, infiniteRepeatable(tween(700), RepeatMode.Reverse))

    Row(
        Modifier.background(status.color().copy(alpha = 0.12f), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).alpha(if (transitioning) alpha else 1f).background(status.color(), CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(status.label(), style = MaterialTheme.typography.labelMedium, color = status.color())
        if (serial != null) {
            Text("  ·  $serial", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Spec(icon: ImageVector, text: String) {
    Row(
        Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActionIcon(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    Tooltip(description) {
        IconButton(onClick = onClick, enabled = enabled) {
            Icon(icon, contentDescription = description)
        }
    }
}

@Composable
private fun OverflowMenu(instance: Instance, actions: InstanceActions) {
    var open by remember { mutableStateOf(false) }
    val stopped = instance.status == InstanceStatus.STOPPED
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, "More actions") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MenuItem(Icons.Outlined.Edit, "Edit", true) { open = false; actions.onEdit() }
            MenuItem(Icons.Outlined.AcUnit, "Cold boot", stopped) { open = false; actions.onColdBoot() }
            MenuItem(Icons.Outlined.CleaningServices, "Wipe data and start", stopped) { open = false; actions.onWipe() }
            HorizontalDivider()
            MenuItem(Icons.Outlined.Delete, "Delete", stopped, danger = true) { open = false; actions.onDelete() }
        }
    }
}

@Composable
private fun MenuItem(icon: ImageVector, text: String, enabled: Boolean, danger: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    DropdownMenuItem(
        text = { Text(text, color = if (enabled) color else color.copy(alpha = 0.38f)) },
        leadingIcon = { Icon(icon, null, tint = if (enabled) color else color.copy(alpha = 0.38f)) },
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
}
