package dev.emufleet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.InstallDesktop
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PhonelinkOff
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.ViewModule
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.emufleet.core.avd.Avd
import dev.emufleet.core.emulator.EmulatorBackend
import dev.emufleet.core.vccode.ChatController
import dev.emufleet.domain.DeviceTools
import dev.emufleet.domain.FleetController
import dev.emufleet.domain.FleetState
import dev.emufleet.domain.Instance
import dev.emufleet.domain.InstanceStatus
import dev.emufleet.ui.chat.ChatScreen
import dev.emufleet.ui.components.InstanceActions
import dev.emufleet.ui.components.InstanceCard
import dev.emufleet.ui.components.LogPanel
import dev.emufleet.ui.components.Placeholder
import dev.emufleet.ui.components.Stat
import dev.emufleet.ui.components.Tooltip
import dev.emufleet.ui.components.pickFile
import dev.emufleet.ui.dialogs.ConfirmDialog
import dev.emufleet.ui.dialogs.ConnectDeviceDialog
import dev.emufleet.ui.dialogs.InstanceDialog
import dev.emufleet.ui.dialogs.LaunchAppDialog
import dev.emufleet.ui.dialogs.SettingsDialog
import dev.emufleet.ui.player.MultiPlayerScreen
import dev.emufleet.ui.player.PlayerScreen
import dev.emufleet.ui.theme.EmuColors

/** Which dialog is open, if any. */
private sealed interface DialogState {
    data object NewInstance : DialogState
    data class EditInstance(val avd: Avd) : DialogState
    data class LaunchApp(val targets: List<Instance>) : DialogState
    data class Delete(val instance: Instance) : DialogState
    data class Wipe(val instance: Instance) : DialogState
    data object Settings : DialogState
    data object ConnectDevice : DialogState
}

@Composable
fun App(controller: FleetController) {
    val scope = rememberCoroutineScope()
    val chatController = remember { ChatController(scope, tools = DeviceTools.specs, executor = DeviceTools.executor(controller)) }
    var openInstance by remember { mutableStateOf<String?>(null) }
    var openGrid by remember { mutableStateOf<List<String>?>(null) }
    var openChat by remember { mutableStateOf(false) }
    if (openChat) {
        ChatScreen(chatController, onBack = { openChat = false })
        return
    }
    openGrid?.let { ids ->
        MultiPlayerScreen(controller, ids, onBack = { openGrid = null })
        return
    }
    openInstance?.let { id ->
        PlayerScreen(controller, id, onBack = { openInstance = null })
        return
    }
    FleetScreen(
        controller,
        onOpenInstance = { openInstance = it },
        onOpenGrid = { ids -> openGrid = ids },
        onOpenChat = { openChat = true },
    )
}

/** Home screen: the grid of instances with fleet-wide actions. */
@Composable
private fun FleetScreen(
    controller: FleetController,
    onOpenInstance: (String) -> Unit,
    onOpenGrid: (List<String>) -> Unit,
    onOpenChat: () -> Unit,
) {
    val state by controller.state.collectAsState()
    var dialog by remember { mutableStateOf<DialogState?>(null) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopBar(
            state = state,
            onNew = { dialog = DialogState.NewInstance },
            onStartAll = controller::startAll,
            onStopAll = controller::stopAll,
            onInstallAll = {
                pickFile("Install APK on all running instances", "apk")?.let { apk ->
                    controller.installApk(state.instances.map { it.id }, apk)
                }
            },
            onOpenGrid = {
                val running = state.instances.filter { it.status == InstanceStatus.RUNNING }
                if (running.isNotEmpty()) onOpenGrid(running.map { it.id })
            },
            onLaunchAll = {
                val running = state.instances.filter { it.status == InstanceStatus.RUNNING }
                if (running.isNotEmpty()) dialog = DialogState.LaunchApp(running)
            },
            onSettings = { dialog = DialogState.Settings },
            onConnect = { dialog = DialogState.ConnectDevice },
            onOpenChat = onOpenChat,
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !state.backendReady -> Placeholder(
                    icon = Icons.Outlined.PhonelinkOff,
                    title = "${state.backend.label} not found",
                    message = when (state.backend) {
                        EmulatorBackend.AVD -> "EmuFleet uses the Android Emulator from the Android SDK. Install Android Studio " +
                            "(or the SDK command-line tools) and point EmuFleet to the SDK folder."
                        EmulatorBackend.BLUESTACKS -> "EmuFleet drives a BlueStacks 5 installation you already have. Install BlueStacks 5" +
                            " (or set BLUESTACKS_HOME) and save Settings again. EmuFleet never bundles BlueStacks."
                        EmulatorBackend.ENGINE -> "EmuFleet Engine runs its own Android system with QEMU. Download the engine files" +
                            " from the EmuFleet releases, then point EmuFleet at that folder in Settings."
                        // Not selectable, so this placeholder is unreachable; it keeps the list exhaustive.
                        EmulatorBackend.PHYSICAL -> "EmuFleet talks to phones and tablets through adb. Install the Android SDK" +
                            " platform-tools and connect the device."
                    },
                ) { Button(onClick = { dialog = DialogState.Settings }) { Text("Open settings") } }

                state.instances.isEmpty() -> Placeholder(
                    icon = Icons.Outlined.ViewModule,
                    title = if (state.backend == EmulatorBackend.BLUESTACKS) "No BlueStacks instances yet" else "No virtual devices yet",
                    message = when (state.backend) {
                        EmulatorBackend.AVD -> "Create your first virtual device in Android Studio's Device Manager. " +
                            "After that, EmuFleet can clone it into as many instances as you want."
                        EmulatorBackend.BLUESTACKS -> "Create an instance in BlueStacks' Multi-instance Manager. " +
                            "EmuFleet lists the instances of bluestacks.conf automatically."
                        EmulatorBackend.ENGINE -> "Create your first instance with \"New instance\". Each one is a fresh Android 9" +
                            " device that shares the engine's system image and keeps its own data."
                        EmulatorBackend.PHYSICAL -> "Plug a phone into USB with USB debugging enabled, or connect one over Wi-Fi."
                    },
                )

                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 330.dp),
                    contentPadding = PaddingValues(20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(state.instances, key = { it.id }) { instance ->
                        InstanceCard(
                            instance = instance,
                            busy = instance.id in state.busy,
                            actions = InstanceActions(
                                onStart = { controller.start(instance.id) },
                                onStop = { controller.stop(instance.id) },
                                onOpen = { onOpenInstance(instance.id) },
                                onInstallApk = {
                                    pickFile("Install APK on ${instance.name}", "apk")?.let { controller.installApk(listOf(instance.id), it) }
                                },
                                onLaunchApp = { dialog = DialogState.LaunchApp(listOf(instance)) },
                                onEdit = { dialog = DialogState.EditInstance(instance.avd) },
                                onColdBoot = { controller.start(instance.id, coldBoot = true) },
                                onWipe = { dialog = DialogState.Wipe(instance) },
                                onDelete = { dialog = DialogState.Delete(instance) },
                            ),
                        )
                    }
                }
            }
        }

        LogPanel(state.logs, onClear = controller::clearLogs, onOpenFolder = controller::openLogFolder)
    }

    val close = { dialog = null }
    when (val d = dialog) {
        null -> Unit
        DialogState.NewInstance -> InstanceDialog(
            controller.templates(),
            editing = null,
            onDismiss = close,
            images = remember { controller.systemImages() },
        ) { templateId, name, hw, image ->
            controller.createInstance(templateId, name, hw, image); close()
        }
        is DialogState.EditInstance -> InstanceDialog(controller.templates(), editing = d.avd, onDismiss = close) { _, name, hw, _ ->
            controller.editInstance(d.avd.id, name, hw); close()
        }
        is DialogState.LaunchApp -> LaunchAppDialog(
            title = if (d.targets.size == 1) "Open app on ${d.targets.first().name}" else "Open app on ${d.targets.size} instances",
            loadPackages = { controller.userPackages(d.targets.first().id) },
            onDismiss = close,
        ) { pkg -> controller.launchApp(d.targets.map { it.id }, pkg); close() }
        is DialogState.Delete -> ConfirmDialog(
            title = "Delete ${d.instance.name}?",
            message = "This removes the virtual device and all of its data (apps, accounts, saves). It cannot be undone.",
            confirmLabel = "Delete",
            onDismiss = close,
        ) { controller.deleteInstance(d.instance.id); close() }
        is DialogState.Wipe -> ConfirmDialog(
            title = "Wipe ${d.instance.name}?",
            message = "The device starts like new: installed apps, accounts and saves on it are erased.",
            confirmLabel = "Wipe and start",
            onDismiss = close,
        ) { controller.start(d.instance.id, wipeData = true); close() }
        DialogState.Settings -> SettingsDialog(state.settings, state.sdkPath, onDismiss = close) {
            controller.updateSettings(it); close()
        }
        DialogState.ConnectDevice -> ConnectDeviceDialog(onDismiss = close) { address ->
            controller.connectDevice(address); close()
        }
    }
}

@Composable
private fun TopBar(
    state: FleetState,
    onNew: () -> Unit,
    onStartAll: () -> Unit,
    onStopAll: () -> Unit,
    onInstallAll: () -> Unit,
    onOpenGrid: () -> Unit,
    onLaunchAll: () -> Unit,
    onSettings: () -> Unit,
    onConnect: () -> Unit,
    onOpenChat: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Logo()
        Spacer(Modifier.width(12.dp))
        Column {
            Text("EmuFleet", style = MaterialTheme.typography.titleLarge)
            Text("Android emulator fleet manager · v${dev.emufleet.BuildInfo.VERSION}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(28.dp))
        VerticalDivider(Modifier.height(32.dp), color = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.width(20.dp))
        Stat("running", "${state.runningCount}")
        Spacer(Modifier.width(16.dp))
        Stat("instances", "${state.instances.size}")

        Spacer(Modifier.weight(1f))

        val anyRunning = state.runningCount > 0
        // A physical device needs no window and no new instance: it joins the fleet over adb.
        BarAction(Icons.Outlined.Link, "Connect a device over Wi-Fi", state.backendReady, onConnect)
        BarAction(Icons.Outlined.InstallDesktop, "Install APK on all running instances", anyRunning, onInstallAll)
        BarAction(Icons.Outlined.ViewModule, "Open all running devices in one grid", anyRunning, onOpenGrid)
        BarAction(
            Icons.Outlined.Apps,
            "Open an app on all running instances",
            anyRunning && state.backend != EmulatorBackend.BLUESTACKS,
            onLaunchAll,
        )
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = onStopAll, enabled = state.activeCount > 0) {
            Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Stop all")
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = onStartAll, enabled = state.backendReady && state.activeCount < state.instances.size) {
            Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Start all")
        }
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = onNew,
            // The engine always offers its system image as a template; the SDK backend clones an AVD.
            enabled = state.backendReady && state.backend != EmulatorBackend.BLUESTACKS &&
                (state.backend == EmulatorBackend.ENGINE || state.instances.isNotEmpty()),
        ) {
            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("New instance")
        }
        Spacer(Modifier.width(4.dp))
        BarAction(Icons.Outlined.SmartToy, "AI assistant", true, onOpenChat)
        BarAction(Icons.Outlined.Settings, "Settings", true, onSettings)
    }
}

@Composable
private fun BarAction(icon: ImageVector, tooltip: String, enabled: Boolean, onClick: () -> Unit) {
    Tooltip(tooltip) { IconButton(onClick = onClick, enabled = enabled) { Icon(icon, tooltip) } }
}

/** Three stacked "phones": the fleet. */
@Composable
private fun Logo() {
    Box(Modifier.size(40.dp).background(EmuColors.AccentDim, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
            listOf(14.dp, 20.dp, 14.dp).forEach { h ->
                Box(Modifier.size(width = 7.dp, height = h).background(EmuColors.Accent, RoundedCornerShape(2.dp)))
            }
        }
    }
}
