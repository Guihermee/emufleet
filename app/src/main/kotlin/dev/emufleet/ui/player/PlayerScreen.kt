package dev.emufleet.ui.player

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeDown
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.InstallDesktop
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.emufleet.core.settings.appDataDir
import dev.emufleet.core.vccode.ChatController
import dev.emufleet.domain.DeviceTools
import dev.emufleet.domain.FleetController
import dev.emufleet.domain.InstanceStatus
import dev.emufleet.domain.keymap.GameControl
import dev.emufleet.domain.keymap.Keymap
import dev.emufleet.domain.macro.Macro
import dev.emufleet.domain.session.DeviceButton
import dev.emufleet.domain.session.InstanceSession
import dev.emufleet.ui.chat.ChatPanel
import dev.emufleet.ui.components.Placeholder
import dev.emufleet.ui.components.Tooltip
import dev.emufleet.ui.components.pickFile
import dev.emufleet.ui.dialogs.ConfirmDialog
import dev.emufleet.ui.dialogs.LaunchAppDialog
import dev.emufleet.ui.dialogs.TextInputDialog
import dev.emufleet.ui.theme.EmuColors
import dev.emufleet.ui.theme.color
import dev.emufleet.ui.theme.label
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface PlayerDialog {
    data class SaveRecording(val events: List<dev.emufleet.domain.macro.MacroEvent>) : PlayerDialog
    data class Rename(val macro: Macro) : PlayerDialog
    data class Delete(val macro: Macro) : PlayerDialog
    data object LaunchApp : PlayerDialog
}

/**
 * Full-window view of one instance, BlueStacks style: the live screen in the middle, a tool bar
 * on the right and an optional macro panel.
 */
@Composable
fun PlayerScreen(controller: FleetController, instanceId: String, onBack: () -> Unit) {
    val state by controller.state.collectAsState()
    val instance = state.instances.firstOrNull { it.id == instanceId }
    val running = instance?.status == InstanceStatus.RUNNING
    val scope = rememberCoroutineScope()
    val chatController = remember { ChatController(scope, tools = DeviceTools.specs, executor = DeviceTools.executor(controller), historyDir = File(appDataDir(), "chat"), maxToolIterations = state.settings.maxToolIterations) }

    var session by remember { mutableStateOf<InstanceSession?>(null) }
    var connecting by remember { mutableStateOf(false) }
    LaunchedEffect(instanceId, running) {
        if (running && session == null) {
            connecting = true
            // The emulator may need a moment to publish its gRPC endpoint after booting: retry a few times.
            repeat(6) { attempt ->
                if (session == null) {
                    session = controller.openSession(instanceId, quiet = attempt < 5)
                    if (session == null) delay(1_500)
                }
            }
            connecting = false
        } else if (!running) {
            session?.close()
            session = null
        }
    }
    DisposableEffect(Unit) { onDispose { session?.close() } }

    val macros by controller.macros.macros.collectAsState()
    val playbacks by controller.macros.playbacks.collectAsState()
    var panelOpen by remember { mutableStateOf(true) }
    var showChat by remember { mutableStateOf(false) }
    /** Controls being edited, or null when not editing. Saved to the session only on "Save". */
    var draft by remember { mutableStateOf<Keymap?>(null) }
    var selectedControl by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<PlayerDialog?>(null) }
    val current = session
    val recordingSince by (current?.recordingSince ?: remember { kotlinx.coroutines.flow.MutableStateFlow<Long?>(null) }).collectAsState()

    fun toggleRecording() {
        val s = session ?: return
        if (recordingSince == null) s.startRecording() else dialog = PlayerDialog.SaveRecording(s.stopRecording())
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // ---------------------------------------------------------------- top bar
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) {
                Icon(Icons.Outlined.ChevronLeft, null)
                Text("Fleet")
            }
            Spacer(Modifier.width(8.dp))
            Text(instance?.name ?: instanceId, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(12.dp))
            instance?.let {
                Box(Modifier.size(8.dp).background(it.status.color(), CircleShape))
                Spacer(Modifier.width(6.dp))
                Text(it.status.label(), style = MaterialTheme.typography.labelMedium, color = it.status.color())
            }
            current?.let { s ->
                val fps by s.fps.collectAsState()
                Spacer(Modifier.width(12.dp))
                Text("$fps fps", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.weight(1f))
            current?.let { s -> ControlsChip(s, onEdit = { draft = s.keymap.value; s.releaseGameKeys() }) }
            Spacer(Modifier.width(12.dp))
            Text(
                "Mouse = touch  ·  Ctrl + scroll = pinch  ·  Esc = back",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            recordingSince?.let { RecordingBadge(it, onStop = ::toggleRecording) }
        }

        Row(Modifier.weight(1f).fillMaxWidth()) {
            // ------------------------------------------------------------ screen
            Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF07090C)).padding(12.dp), contentAlignment = Alignment.Center) {
                when {
                    instance == null -> Placeholder(Icons.Outlined.PowerSettingsNew, "Instance not found", "It may have been deleted.")
                    !running -> Placeholder(
                        Icons.Outlined.PowerSettingsNew,
                        "${instance.name} is ${instance.status.label().lowercase()}",
                        "The screen appears here as soon as Android finishes booting.",
                    ) {
                        if (instance.status == InstanceStatus.STOPPED) Button(onClick = { controller.start(instanceId) }) { Text("Start") }
                        else CircularProgressIndicator()
                    }
                    current != null -> {
                        ScreenView(current, focusKey = draft == null)
                        val liveKeymap by current.keymap.collectAsState()
                        val rotation by current.rotation.collectAsState()
                        val enabled by current.controlsEnabled.collectAsState()
                        val editing = draft
                        if (editing != null || enabled) {
                            KeymapOverlay(
                                keymap = editing ?: liveKeymap,
                                deviceWidth = current.screenWidth,
                                deviceHeight = current.screenHeight,
                                rotation = rotation,
                                editing = editing != null,
                                selectedId = selectedControl,
                                actions = editing?.let {
                                    KeymapEditorActions(
                                        onSelect = { selectedControl = it },
                                        onMove = { id, x, y -> draft = draft?.update(id) { c -> c.moved(x, y) } },
                                        onResize = { id, delta -> draft = draft?.update(id) { c -> (c as GameControl.Dpad).resized(c.radius + delta) } },
                                        onKey = { code -> draft = draft?.assignKey(selectedControl, code) },
                                        onDelete = { draft = draft?.without(selectedControl); selectedControl = null },
                                    )
                                },
                            )
                        }
                        val error by current.error.collectAsState()
                        error?.let { Text(it, color = EmuColors.Booting, modifier = Modifier.align(Alignment.TopCenter)) }
                    }
                    connecting -> CircularProgressIndicator()
                    else -> Placeholder(
                        Icons.Outlined.PowerSettingsNew,
                        "Cannot show this screen",
                        "This emulator was started outside EmuFleet. Stop it and start it again from here.",
                    ) { Button(onClick = { controller.stop(instanceId) }) { Text("Stop it") } }
                }
            }

            // ------------------------------------------------------------ side panel
            val editing = draft
            if (editing != null) {
                val app by (current?.foregroundPackage ?: remember { kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }).collectAsState()
                KeymapPanel(
                    draft = editing,
                    appName = app,
                    selectedId = selectedControl,
                    actions = KeymapPanelActions(
                        onAddTap = {
                            val tap = GameControl.Tap(GameControl.newId(), 0, 0.5f, 0.5f)
                            draft = editing.copy(controls = editing.controls + tap)
                            selectedControl = tap.id
                        },
                        onAddDpad = {
                            val keys = if (editing.controls.any { it is GameControl.Dpad }) DpadKeys.ARROWS else DpadKeys.WASD
                            val pad = GameControl.Dpad(GameControl.newId(), keys.up, keys.left, keys.down, keys.right, 0.18f, 0.72f, 0.13f)
                            draft = editing.copy(controls = editing.controls + pad)
                            selectedControl = pad.id
                        },
                        onSelect = { selectedControl = it },
                        onDpadKeys = { id, keys ->
                            draft = editing.update(id) { c -> (c as GameControl.Dpad).copy(up = keys.up, left = keys.left, down = keys.down, right = keys.right) }
                        },
                        onDpadRadius = { id, r -> draft = editing.update(id) { c -> (c as GameControl.Dpad).resized(r) } },
                        onDelete = { id -> draft = editing.without(id); if (selectedControl == id) selectedControl = null },
                        onCancel = { draft = null; selectedControl = null },
                        onSave = {
                            current?.saveKeymap(editing.copy(controls = editing.controls.filter { it !is GameControl.Tap || it.key != 0 }))
                            draft = null
                            selectedControl = null
                        },
                    ),
                )
            } else if (showChat) {
                ChatPanel(chatController, onClose = { showChat = false })
            } else if (panelOpen) {
                MacroPanel(
                    macros = macros,
                    playback = playbacks[instanceId],
                    recording = recordingSince != null,
                    runningInstances = state.runningCount,
                    actions = MacroPanelActions(
                        onRecord = { if (current != null) toggleRecording() },
                        onPlay = { macro, options -> controller.macros.play(macro, listOf(instanceId), options) },
                        onPlayOnAll = { macro, options ->
                            controller.macros.play(macro, state.instances.filter { it.status == InstanceStatus.RUNNING }.map { it.id }, options)
                        },
                        onStop = { controller.macros.stop(instanceId) },
                        onRename = { dialog = PlayerDialog.Rename(it) },
                        onDelete = { dialog = PlayerDialog.Delete(it) },
                    ),
                )
            }

            // ------------------------------------------------------------ tool bar
            ToolBar(
                enabled = current != null,
                recording = recordingSince != null,
                panelOpen = panelOpen,
                onButton = { button -> current?.press(button) },
                onScreenshot = {
                    scope.launch {
                        runCatching { current?.screenshot() }
                            .onSuccess { file -> file?.let { runCatching { java.awt.Desktop.getDesktop().open(it.parentFile) } } }
                    }
                },
                onInstall = { pickFile("Install APK on ${instance?.name}", "apk")?.let { controller.installApk(listOf(instanceId), it) } },
                onLaunchApp = { dialog = PlayerDialog.LaunchApp },
                canLaunchApps = instance?.managedByEmuFleet == true,
                onRecord = ::toggleRecording,
                onTogglePanel = { panelOpen = !panelOpen; showChat = false },
                onToggleChat = { showChat = !showChat; panelOpen = false },
                showChat = showChat,
                editingControls = draft != null,
                onEditControls = {
                    val s = current ?: return@ToolBar
                    if (draft == null) { s.releaseGameKeys(); draft = s.keymap.value } else { draft = null; selectedControl = null }
                },
            )
        }
    }

    // -------------------------------------------------------------------- dialogs
    val close = { dialog = null }
    when (val d = dialog) {
        null -> Unit
        is PlayerDialog.SaveRecording -> TextInputDialog(
            title = "Save macro",
            label = "Name",
            initial = "Macro ${macros.size + 1}",
            confirmLabel = "Save",
            onDismiss = close,
        ) { name ->
            current?.let { controller.macros.save(name, it.screenWidth, it.screenHeight, d.events) }
            panelOpen = true
            close()
        }
        is PlayerDialog.Rename -> TextInputDialog("Rename macro", "Name", d.macro.name, "Rename", close) { name ->
            controller.macros.rename(d.macro, name); close()
        }
        is PlayerDialog.Delete -> ConfirmDialog("Delete \"${d.macro.name}\"?", "The macro file will be removed.", "Delete", close) {
            controller.macros.delete(d.macro); close()
        }
        PlayerDialog.LaunchApp -> LaunchAppDialog(
            title = "Open app on ${instance?.name}",
            loadPackages = { controller.userPackages(instanceId) },
            onDismiss = close,
        ) { pkg -> controller.launchApp(listOf(instanceId), pkg); close() }
    }
}

@Composable
internal fun RecordingBadge(since: Long, onStop: () -> Unit) {
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(since) {
        while (true) { elapsed = (System.currentTimeMillis() - since) / 1000; delay(250) }
    }
    val pulse = rememberInfiniteTransition()
    val alpha by pulse.animateFloat(1f, 0.25f, infiniteRepeatable(tween(600), RepeatMode.Reverse))
    Row(
        Modifier.background(EmuColors.Error.copy(alpha = 0.15f), CircleShape).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).alpha(alpha).background(EmuColors.Error, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text("REC  %02d:%02d".format(elapsed / 60, elapsed % 60), color = EmuColors.Error, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = onStop,
            colors = ButtonDefaults.buttonColors(containerColor = EmuColors.Error),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
            modifier = Modifier.height(32.dp),
        ) {
            Icon(Icons.Outlined.Stop, null, Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Stop recording")
        }
    }
}

@Composable
internal fun ToolBar(
    enabled: Boolean,
    recording: Boolean,
    panelOpen: Boolean,
    onButton: (DeviceButton) -> Unit,
    onScreenshot: () -> Unit,
    onInstall: () -> Unit,
    onLaunchApp: () -> Unit,
    /** False for backends without a "start this app" command (BlueStacks). */
    canLaunchApps: Boolean,
    onRecord: () -> Unit,
    onTogglePanel: () -> Unit,
    onToggleChat: (() -> Unit)? = null,
    showChat: Boolean = false,
    editingControls: Boolean,
    onEditControls: () -> Unit,
) {
    Column(
        Modifier.width(60.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Tool(Icons.AutoMirrored.Outlined.ArrowBack, "Back (Esc)", enabled) { onButton(DeviceButton.BACK) }
        Tool(Icons.Outlined.Home, "Home", enabled) { onButton(DeviceButton.HOME) }
        Tool(Icons.Outlined.CropSquare, "Recent apps", enabled) { onButton(DeviceButton.RECENTS) }
        Divider()
        Tool(Icons.AutoMirrored.Outlined.VolumeUp, "Volume up", enabled) { onButton(DeviceButton.VOLUME_UP) }
        Tool(Icons.AutoMirrored.Outlined.VolumeDown, "Volume down", enabled) { onButton(DeviceButton.VOLUME_DOWN) }
        Tool(Icons.Outlined.PowerSettingsNew, "Power (lock screen)", enabled) { onButton(DeviceButton.POWER) }
        Divider()
        Tool(Icons.Outlined.CameraAlt, "Screenshot (saved to Pictures/EmuFleet)", enabled, onClick = onScreenshot)
        Tool(Icons.Outlined.InstallDesktop, "Install APK", enabled, onClick = onInstall)
        Tool(Icons.Outlined.Apps, "Open app", enabled && canLaunchApps, onClick = onLaunchApp)
        Divider()
        Tool(
            Icons.Outlined.FiberManualRecord,
            if (recording) "Stop recording" else "Record macro",
            enabled,
            tint = if (recording) EmuColors.Error else null,
            onClick = onRecord,
        )
        Tool(Icons.AutoMirrored.Outlined.PlaylistPlay, if (panelOpen) "Hide macros" else "Show macros", true, active = panelOpen, onClick = onTogglePanel)
        onToggleChat?.let {
            Tool(Icons.Outlined.SmartToy, if (showChat) "Hide AI assistant" else "Show AI assistant", true, active = showChat, onClick = it)
        }
        Divider()
        Tool(Icons.Outlined.SportsEsports, "Game controls (keyboard mapping)", enabled, active = editingControls, onClick = onEditControls)
    }
}

@Composable
private fun Divider() = HorizontalDivider(Modifier.width(32.dp).padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outline)

@Composable
private fun Tool(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tint: Color? = null,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Tooltip(label) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            colors = if (active) IconButtonDefaults.iconButtonColors(containerColor = EmuColors.AccentDim) else IconButtonDefaults.iconButtonColors(),
        ) {
            Icon(icon, label, tint = tint ?: if (active) EmuColors.Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f))
        }
    }
}

// ------------------------------------------------------------------------ game controls helpers

/** Shows how many controls the app in front has, and turns them on or off. */
@Composable
internal fun ControlsChip(session: InstanceSession, onEdit: () -> Unit) {
    val keymap by session.keymap.collectAsState()
    val enabled by session.controlsEnabled.collectAsState()
    if (keymap.controls.isEmpty()) {
        TextButton(onClick = onEdit) {
            Icon(Icons.Outlined.SportsEsports, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Set up game controls", style = MaterialTheme.typography.labelMedium)
        }
        return
    }
    Tooltip(if (enabled) "Keyboard controls are on. Click to turn off (to type normally)." else "Click to turn keyboard controls on") {
        Row(
            Modifier
                .background(if (enabled) EmuColors.AccentDim else MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                .clickable { session.setControlsEnabled(!enabled) }
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.SportsEsports, null, Modifier.size(16.dp), tint = if (enabled) EmuColors.Accent else MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text(
                "${keymap.controls.size} controls · ${if (enabled) "ON" else "OFF"}",
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) EmuColors.Accent else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun Keymap.update(id: String, change: (GameControl) -> GameControl): Keymap =
    copy(controls = controls.map { if (it.id == id) change(it) else it })

internal fun Keymap.without(id: String?): Keymap = copy(controls = controls.filter { it.id != id })

/** Gives [code] to the selected tap button; any other tap that used it loses it. */
internal fun Keymap.assignKey(selectedId: String?, code: Int): Keymap {
    val selected = controls.firstOrNull { it.id == selectedId } as? GameControl.Tap ?: return this
    return copy(controls = controls.map {
        when {
            it.id == selected.id -> selected.copy(key = code)
            it is GameControl.Tap && it.key == code -> it.copy(key = 0)
            else -> it
        }
    })
}

internal fun GameControl.Dpad.resized(radius: Float) = copy(radius = radius.coerceIn(MIN_RADIUS, MAX_RADIUS))
