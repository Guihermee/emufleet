package dev.emufleet.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.emufleet.core.settings.appDataDir
import dev.emufleet.core.vccode.ChatController
import dev.emufleet.domain.DeviceTools
import dev.emufleet.domain.FleetController
import dev.emufleet.domain.Instance
import dev.emufleet.domain.InstanceStatus
import dev.emufleet.domain.keymap.GameControl
import dev.emufleet.domain.keymap.Keymap
import dev.emufleet.domain.macro.Macro
import dev.emufleet.domain.macro.MacroEvent
import dev.emufleet.domain.macro.mergeRecordings
import dev.emufleet.domain.session.InstanceSession
import dev.emufleet.ui.chat.ChatPanel
import dev.emufleet.ui.components.Tooltip
import dev.emufleet.ui.components.pickFile
import dev.emufleet.ui.dialogs.ConfirmDialog
import dev.emufleet.ui.dialogs.LaunchAppDialog
import dev.emufleet.ui.dialogs.TextInputDialog
import dev.emufleet.ui.theme.EmuColors
import dev.emufleet.ui.theme.color
import dev.emufleet.ui.theme.label
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private sealed interface GridDialog {
    data class SaveRecording(
        val events: List<MacroEvent>,
        val displays: Map<String, Pair<Int, Int>>,
        val deviceWidth: Int,
        val deviceHeight: Int,
    ) : GridDialog
    data class Rename(val macro: Macro) : GridDialog
    data class Delete(val macro: Macro) : GridDialog
    data class LaunchApp(val instanceId: String) : GridDialog
}

/**
 * Multi-device view: every instance in [instanceIds] side by side in a grid, each with its own
 * live screen and input. Mouse and keyboard go to the tile with the focus — click a screen to
 * take control of that device. Game controls work per tile, and a macro recorded here tags every
 * input with the device it came from, so playing it on all devices sends each tap back to its own
 * phone.
 */
@Composable
fun MultiPlayerScreen(controller: FleetController, instanceIds: List<String>, onBack: () -> Unit) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    val chatController = remember { ChatController(scope, tools = DeviceTools.specs, executor = DeviceTools.executor(controller), historyDir = File(appDataDir(), "chat"), maxToolIterations = state.settings.maxToolIterations) }

    // Which devices are on the grid, in the order they appear. The user chooses them with the
    // right-click menu and the add button; a device that stops stays as a paused tile.
    var order by remember { mutableStateOf(instanceIds) }
    var addOpen by remember { mutableStateOf(false) }
    val instances = order.mapNotNull { id -> state.instances.firstOrNull { it.id == id } }
    val runningIds = instances.filter { it.status == InstanceStatus.RUNNING }.map { it.id }

    val sessions = remember { mutableStateMapOf<String, InstanceSession>() }
    val opening = remember { mutableMapOf<String, Job>() }

    // One live session per running device, retrying while it finishes booting; stop the ones gone.
    LaunchedEffect(runningIds) {
        runningIds.forEach { id ->
            if (sessions[id] == null && opening[id]?.isActive != true) {
                opening[id] = scope.launch {
                    try {
                        repeat(6) { attempt ->
                            if (sessions[id] == null) {
                                val session = controller.openSession(id, quiet = attempt < 5)
                                if (session == null) delay(1_500)
                                else if (isActive) sessions[id] = session
                                else session.close()
                            }
                        }
                    } finally {
                        opening.remove(id)
                    }
                }
            }
        }
        sessions.keys.filter { it !in runningIds }.forEach { id -> sessions.remove(id)?.close() }
    }
    DisposableEffect(Unit) {
        onDispose {
            sessions.values.forEach { it.close() }
            sessions.clear()
        }
    }

    var focusedId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(runningIds) { if (focusedId !in runningIds) focusedId = runningIds.firstOrNull() }
    val focusedInstance = instances.firstOrNull { it.id == focusedId }
    val focusedSession = focusedId?.let { sessions[it] }

    fun addToGrid(ids: Collection<String>) {
        order = order + ids.filter { it !in order }
        if (focusedId == null) focusedId = ids.firstOrNull()
    }

    fun removeFromGrid(id: String) {
        order = order.filterNot { it == id }
        if (focusedId == id) focusedId = null
    }

    fun moveInGrid(id: String, delta: Int) {
        val from = order.indexOf(id)
        val to = from + delta
        if (from < 0 || to !in order.indices) return
        order = order.toMutableList().also { list ->
            list[from] = list[to]
            list[to] = id
        }
    }

    val macros by controller.macros.macros.collectAsState()
    val playbacks by controller.macros.playbacks.collectAsState()
    var panelOpen by remember { mutableStateOf(false) }
    var showChat by remember { mutableStateOf(false) }
    /** Controls being edited, or null when not editing. Saved to the focused device only on "Save". */
    var draft by remember { mutableStateOf<Keymap?>(null) }
    var selectedControl by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<GridDialog?>(null) }
    /** Shared start time of the group recording, or null when not recording. */
    var recordingAt by remember { mutableStateOf<Long?>(null) }

    fun toggleRecording() {
        val open = sessions.values.toList()
        val since = recordingAt
        if (since == null) {
            if (open.isEmpty()) return
            val at = System.currentTimeMillis()
            open.forEach { it.startRecording(at, tagDevice = true) }
            recordingAt = at
        } else {
            val events = mergeRecordings(open.map { it.stopRecording(normalize = false) })
            recordingAt = null
            val first = open.firstOrNull() ?: return
            if (events.isEmpty()) return
            dialog = GridDialog.SaveRecording(
                events = events,
                displays = open.associate { it.macroDevice to (it.screenWidth to it.screenHeight) },
                deviceWidth = first.screenWidth,
                deviceHeight = first.screenHeight,
            )
        }
    }

    val noApp = remember { MutableStateFlow<String?>(null) }
    val app by (focusedSession?.foregroundPackage ?: noApp).collectAsState()
    val editorActions = if (draft != null) {
        KeymapEditorActions(
            onSelect = { selectedControl = it },
            onMove = { id, x, y -> draft = draft?.update(id) { c -> c.moved(x, y) } },
            onResize = { id, delta -> draft = draft?.update(id) { c -> (c as GameControl.Dpad).resized(c.radius + delta) } },
            onKey = { code -> draft = draft?.assignKey(selectedControl, code) },
            onDelete = { draft = draft?.without(selectedControl); selectedControl = null },
        )
    } else {
        null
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
            Text("${instances.size} devices", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(12.dp))
            Text(
                "${sessions.size} live · click a screen to control it",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Tooltip("Add devices to the grid") {
                IconButton(onClick = { addOpen = true }) { Icon(Icons.Outlined.Add, "Add device") }
            }
            Spacer(Modifier.width(8.dp))
            focusedSession?.let { session ->
                ControlsChip(session, onEdit = { draft = session.keymap.value; session.releaseGameKeys() })
                Spacer(Modifier.width(12.dp))
            }
            Text(
                "Esc = back on the focused device",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            recordingAt?.let { since -> RecordingBadge(since, onStop = ::toggleRecording) }
        }

        Row(Modifier.weight(1f).fillMaxWidth()) {
            // ------------------------------------------------------------ grid of screens
            Box(Modifier.weight(1f).fillMaxHeight().padding(8.dp)) {
                if (instances.isEmpty()) {
                    Column(
                        Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("No devices on the grid", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Add any phone, tablet or emulator from your fleet — running or stopped.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = { addOpen = true }) {
                            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Add device")
                        }
                    }
                } else {
                    MultiGrid(count = instances.size, modifier = Modifier.fillMaxSize()) { index ->
                        val instance = instances[index]
                        DeviceTile(
                            instance = instance,
                            session = sessions[instance.id],
                            focused = focusedId == instance.id,
                            editing = draft != null && focusedId == instance.id,
                            draft = draft,
                            selectedId = selectedControl,
                            editorActions = editorActions,
                            onFocus = { if (focusedId != instance.id) focusedId = instance.id },
                            index = index,
                            count = instances.size,
                            onMoveLeft = { moveInGrid(instance.id, -1) },
                            onMoveRight = { moveInGrid(instance.id, +1) },
                            onRemove = { removeFromGrid(instance.id) },
                        )
                    }
                }
            }

            // ------------------------------------------------------------ side panel
            val editing = draft
            if (editing != null) {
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
                            focusedSession?.saveKeymap(editing.copy(controls = editing.controls.filter { it !is GameControl.Tap || it.key != 0 }))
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
                    playback = focusedId?.let { playbacks[it] } ?: playbacks.values.firstOrNull(),
                    recording = recordingAt != null,
                    runningInstances = sessions.size,
                    actions = MacroPanelActions(
                        onRecord = ::toggleRecording,
                        // Recorded here, every event knows its device: play the macro on every
                        // screen open in the grid and each one replays only its own inputs.
                        onPlay = { macro, options -> controller.macros.play(macro, sessions.keys.toList(), options) },
                        onPlayOnAll = { macro, options ->
                            controller.macros.play(macro, state.instances.filter { it.status == InstanceStatus.RUNNING }.map { it.id }, options)
                        },
                        onStop = { controller.macros.stopAll() },
                        onRename = { dialog = GridDialog.Rename(it) },
                        onDelete = { dialog = GridDialog.Delete(it) },
                    ),
                )
            }

            // ------------------------------------------------------------ tool bar (focused device)
            ToolBar(
                enabled = focusedSession != null,
                recording = recordingAt != null,
                panelOpen = panelOpen,
                onButton = { button -> focusedSession?.press(button) },
                onScreenshot = {
                    scope.launch {
                        runCatching { focusedSession?.screenshot() }
                            .onSuccess { file -> file?.let { runCatching { java.awt.Desktop.getDesktop().open(it.parentFile) } } }
                    }
                },
                onInstall = {
                    focusedInstance?.let { target ->
                        pickFile("Install APK on ${target.name}", "apk")?.let { controller.installApk(listOf(target.id), it) }
                    }
                },
                onLaunchApp = { focusedInstance?.let { dialog = GridDialog.LaunchApp(it.id) } },
                canLaunchApps = focusedInstance?.managedByEmuFleet == true,
                onRecord = ::toggleRecording,
                onTogglePanel = { panelOpen = !panelOpen; showChat = false },
                onToggleChat = { showChat = !showChat; panelOpen = false },
                showChat = showChat,
                editingControls = draft != null,
                onEditControls = {
                    val session = focusedSession ?: return@ToolBar
                    if (draft == null) {
                        session.releaseGameKeys()
                        draft = session.keymap.value
                    } else {
                        draft = null
                        selectedControl = null
                    }
                },
            )
        }
    }

    // -------------------------------------------------------------------- dialogs
    val close = { dialog = null }
    when (val d = dialog) {
        null -> Unit
        is GridDialog.SaveRecording -> TextInputDialog(
            title = "Save macro",
            label = "Name",
            initial = "Macro ${macros.size + 1}",
            confirmLabel = "Save",
            onDismiss = close,
        ) { name ->
            controller.macros.save(name, d.deviceWidth, d.deviceHeight, d.events, d.displays)
            panelOpen = true
            close()
        }
        is GridDialog.Rename -> TextInputDialog("Rename macro", "Name", d.macro.name, "Rename", close) { name ->
            controller.macros.rename(d.macro, name); close()
        }
        is GridDialog.Delete -> ConfirmDialog("Delete \"${d.macro.name}\"?", "The macro file will be removed.", "Delete", close) {
            controller.macros.delete(d.macro); close()
        }
        is GridDialog.LaunchApp -> LaunchAppDialog(
            title = "Open app on ${state.instances.firstOrNull { it.id == d.instanceId }?.name ?: d.instanceId}",
            loadPackages = { controller.userPackages(d.instanceId) },
            onDismiss = close,
        ) { pkg -> controller.launchApp(listOf(d.instanceId), pkg); close() }
    }

    if (addOpen) {
        AddDevicesDialog(
            candidates = state.instances.filter { it.id !in order },
            onDismiss = { addOpen = false },
            onAdd = { ids -> addToGrid(ids); addOpen = false },
        )
    }
}

/** Picks any fleet device — physical or virtual, running or stopped — to put on the grid. */
@Composable
private fun AddDevicesDialog(
    candidates: List<Instance>,
    onDismiss: () -> Unit,
    onAdd: (List<String>) -> Unit,
) {
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add devices to the grid") },
        text = {
            if (candidates.isEmpty()) {
                Text("Every device in the fleet is already on the grid.")
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(candidates, key = { it.id }) { instance ->
                        val checked = instance.id in picked
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { picked = if (checked) picked - instance.id else picked + instance.id }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    instance.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${instance.status.label()} · ${if (instance.isPhysical) "physical" else "virtual"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = instance.status.color(),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(picked.toList()) }, enabled = picked.isNotEmpty()) {
                Text(if (picked.size <= 1) "Add" else "Add ${picked.size}")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Lays [count] tiles out in a grid with every tile visible, as square as it gets. */
@Composable
private fun MultiGrid(count: Int, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
    val columns = when {
        count <= 1 -> 1
        count <= 4 -> 2
        count <= 9 -> 3
        else -> 4
    }
    val rows = (count + columns - 1) / columns
    Column(modifier) {
        repeat(rows) { row ->
            Row(Modifier.weight(1f).fillMaxWidth()) {
                repeat(columns) { column ->
                    val index = row * columns + column
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        if (index < count) content(index)
                    }
                }
            }
        }
    }
}

/** One device in the grid: its live screen, game-control overlay and a header with its state. */
@Composable
private fun DeviceTile(
    instance: Instance,
    session: InstanceSession?,
    focused: Boolean,
    editing: Boolean,
    draft: Keymap?,
    selectedId: String?,
    editorActions: KeymapEditorActions?,
    onFocus: () -> Unit,
    index: Int,
    count: Int,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onRemove: () -> Unit,
) {
    // Right-click anywhere on the tile opens the grid menu at the pointer.
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                        menuAt = event.changes.first().position
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        },
    ) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(4.dp)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) EmuColors.Accent else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                shape = RoundedCornerShape(10.dp),
            ),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).background(instance.status.color(), CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(
                instance.name,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            session?.let { live ->
                val fps by live.fps.collectAsState()
                Text("$fps fps", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
            }
            Text(
                if (focused) "keyboard" else instance.status.label(),
                style = MaterialTheme.typography.labelSmall,
                color = if (focused) EmuColors.Accent else instance.status.color(),
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF07090C)), contentAlignment = Alignment.Center) {
            val current = session
            if (current == null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (instance.status == InstanceStatus.RUNNING) {
                        CircularProgressIndicator(Modifier.size(28.dp))
                    } else {
                        Text(
                            "${instance.name} is ${instance.status.label().lowercase()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                val rotation by current.rotation.collectAsState()
                val liveKeymap by current.keymap.collectAsState()
                val enabled by current.controlsEnabled.collectAsState()
                ScreenView(
                    session = current,
                    focusKey = !editing,
                    autoRequestFocus = focused && !editing,
                    onFocused = onFocus,
                )
                if (editing && draft != null && editorActions != null) {
                    KeymapOverlay(
                        keymap = draft,
                        deviceWidth = current.screenWidth,
                        deviceHeight = current.screenHeight,
                        rotation = rotation,
                        editing = true,
                        selectedId = selectedId,
                        actions = editorActions,
                    )
                } else if (enabled && liveKeymap.controls.isNotEmpty()) {
                    KeymapOverlay(
                        keymap = liveKeymap,
                        deviceWidth = current.screenWidth,
                        deviceHeight = current.screenHeight,
                        rotation = rotation,
                        editing = false,
                        selectedId = null,
                        actions = null,
                    )
                }
                val error by current.error.collectAsState()
                error?.let {
                    Text(
                        it,
                        color = EmuColors.Booting,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.TopCenter).padding(6.dp),
                    )
                }
            }
        }
    }
        menuAt?.let { at ->
            // Anchored at the pointer, so the menu drops from where the user right-clicked.
            Box(Modifier.offset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }) {
                DropdownMenu(expanded = true, onDismissRequest = { menuAt = null }) {
                    DropdownMenuItem(
                        text = { Text(instance.name, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                        onClick = {},
                        enabled = false,
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Move left") },
                        onClick = { menuAt = null; onMoveLeft() },
                        enabled = index > 0,
                    )
                    DropdownMenuItem(
                        text = { Text("Move right") },
                        onClick = { menuAt = null; onMoveRight() },
                        enabled = index < count - 1,
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Remove from grid") },
                        onClick = { menuAt = null; onRemove() },
                    )
                }
            }
        }
    }
}
