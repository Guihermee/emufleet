package dev.emufleet.ui.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emufleet.core.settings.appDataDir
import dev.emufleet.core.vccode.ChatController
import dev.emufleet.core.vccode.ChatMessage
import dev.emufleet.ui.theme.EmuColors
import java.awt.Cursor
import java.io.File

/** Minimum and maximum panel width in dp. */
private const val MIN_PANEL_WIDTH = 240f
private const val MAX_PANEL_WIDTH = 640f

/**
 * Compact AI assistant, rendered as a right-hand side panel next to the live device (same slot as
 * the macro panel). Owns nothing: it reads [ChatController.state] and drives [controller.send].
 * The thin strip on the left edge can be dragged to resize the panel; the width is persisted.
 */
@Composable
fun ChatPanel(controller: ChatController, onClose: () -> Unit) {
    val state by controller.state.collectAsState()
    var input by remember { mutableStateOf("") }
    var modelMenu by remember { mutableStateOf(false) }
    var historyMenu by remember { mutableStateOf(false) }
    var showSkills by remember { mutableStateOf(false) }
    var width by remember { mutableStateOf(readPanelWidth().dp) }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.content?.length) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.size - 1)
    }

    // Tool calls and outputs are collapsed into one card per run; reasoning into its own card.
    val grouped = remember(state.messages) { groupMessages(state.messages) }

    Row(Modifier.fillMaxHeight()) {
        Box(
            Modifier
                .width(8.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            change.consume()
                            width = (width.value - dragAmount.x).coerceIn(MIN_PANEL_WIDTH, MAX_PANEL_WIDTH).dp
                        },
                        onDragEnd = { savePanelWidth(width.value) },
                    )
                }
        )

        Column(Modifier.width(width).fillMaxHeight().background(MaterialTheme.colorScheme.surface)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.SmartToy, null, Modifier.size(20.dp), tint = EmuColors.Accent)
                Spacer(Modifier.width(8.dp))
                Text("AI assistant", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { controller.newChat() }) {
                    Icon(Icons.Outlined.Add, "New chat", tint = EmuColors.TextSecondary)
                }
                Box {
                    IconButton(onClick = { historyMenu = true }) {
                        Icon(Icons.Outlined.History, "Conversation history", tint = EmuColors.TextSecondary)
                    }
                    DropdownMenu(expanded = historyMenu, onDismissRequest = { historyMenu = false }) {
                        if (state.conversations.isEmpty()) {
                            DropdownMenuItem(text = { Text("No saved conversations") }, onClick = {}, enabled = false)
                        }
                        state.conversations.forEach { c ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        c.title.ifBlank { c.id },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 240.dp),
                                    )
                                },
                                onClick = { controller.openConversation(c.id); historyMenu = false },
                            )
                        }
                    }
                }
                IconButton(onClick = { showSkills = true }) {
                    Icon(Icons.Outlined.Settings, "Edit skills", tint = EmuColors.TextSecondary)
                }
                Box {
                    TextButton(onClick = { modelMenu = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text(
                            state.model,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.widthIn(max = 110.dp),
                        )
                        Spacer(Modifier.width(2.dp))
                        Icon(Icons.Outlined.ArrowDropDown, null)
                    }
                    DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                        if (state.models.isEmpty()) {
                            DropdownMenuItem(text = { Text("Loading models…") }, onClick = {}, enabled = false)
                        }
                        (if (state.models.isEmpty()) listOf(state.model) else state.models).forEach { id ->
                            DropdownMenuItem(
                                text = { Text(id, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                onClick = { controller.setModel(id); modelMenu = false },
                            )
                        }
                    }
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Outlined.Close, "Close AI assistant")
                }
            }

            if (!state.keyConfigured) KeyBanner()

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.keyConfigured && state.messages.isEmpty()) {
                    item { EmptyHint() }
                }
                items(grouped) { group ->
                    val m = group.first()
                    when (m.role) {
                        "tool" -> ToolGroupCard(group)
                        "reasoning" -> ReasoningCard(m.content)
                        else -> MessageBubble(
                            m,
                            streaming = state.streaming && m.content.isEmpty() && m.role == "assistant",
                            onCopy = ::copyToClipboard,
                        )
                    }
                }
                if (state.streaming && state.toolsEnabled) {
                    item { WorkingIndicator() }
                }
            }

            state.error?.let { error ->
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = EmuColors.Error,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }

            InputBar(
                input = input,
                onInput = { input = it },
                enabled = state.keyConfigured,
                streaming = state.streaming,
                onSend = { controller.send(input); input = "" },
                onStop = { controller.stop() },
            )
        }
    }

    if (showSkills) {
        SkillsDialog(controller.skills, onDismiss = { showSkills = false })
    }
}

@Composable
private fun MessageBubble(message: ChatMessage, streaming: Boolean, onCopy: (String) -> Unit) {
    val user = message.role == "user"
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (user) Alignment.End else Alignment.Start,
    ) {
        Box(
            Modifier
                .background(if (user) EmuColors.AccentDim else EmuColors.SurfaceHigh, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            if (streaming) {
                Text("…", color = EmuColors.TextSecondary)
            } else {
                Text(message.content, style = MaterialTheme.typography.bodyMedium, color = EmuColors.TextPrimary)
            }
        }
        if (!user && !streaming && message.content.isNotBlank()) {
            IconButton(onClick = { onCopy(message.content) }, modifier = Modifier.size(22.dp)) {
                Icon(Icons.Outlined.ContentCopy, "Copy", Modifier.size(14.dp), tint = EmuColors.TextSecondary)
            }
        }
    }
}

@Composable
private fun ToolLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = EmuColors.TextSecondary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
    )
}

/** Collapsed by default: a run of tool calls/outputs summarized as "X ações de ferramenta". */
@Composable
private fun ToolGroupCard(lines: List<ChatMessage>) {
    var expanded by remember { mutableStateOf(false) }
    val actions = lines.count { it.content.startsWith("→ ") }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(EmuColors.SurfaceHigh, RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
                null,
                Modifier.size(16.dp),
                tint = EmuColors.TextSecondary,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (actions == 1) "1 ação de ferramenta" else "$actions ações de ferramenta",
                style = MaterialTheme.typography.labelMedium,
                color = EmuColors.TextSecondary,
            )
        }
        if (expanded) {
            Column(
                Modifier.fillMaxWidth().padding(start = 24.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                lines.forEach { ToolLine(it.content) }
            }
        }
    }
}

/** The model's reasoning before a tool call, collapsed by default. */
@Composable
private fun ReasoningCard(text: String) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(EmuColors.SurfaceHigh, RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
                null,
                Modifier.size(16.dp),
                tint = EmuColors.TextSecondary,
            )
            Spacer(Modifier.width(6.dp))
            Text("Raciocínio", style = MaterialTheme.typography.labelMedium, color = EmuColors.TextSecondary)
        }
        if (expanded) {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = EmuColors.TextSecondary,
                modifier = Modifier.fillMaxWidth().padding(start = 24.dp, top = 4.dp, end = 4.dp),
            )
        }
    }
}

/** Groups consecutive `tool` messages into one run so the UI can collapse them together. */
private fun groupMessages(messages: List<ChatMessage>): List<List<ChatMessage>> {
    val out = mutableListOf<List<ChatMessage>>()
    var i = 0
    while (i < messages.size) {
        if (messages[i].role == "tool") {
            val run = mutableListOf<ChatMessage>()
            while (i < messages.size && messages[i].role == "tool") run += messages[i++]
            out += run
        } else {
            out += listOf(messages[i++])
        }
    }
    return out
}

@Composable
private fun WorkingIndicator() {
    val transition = rememberInfiniteTransition(label = "working")
    val alpha by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "workingAlpha",
    )
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(alpha)) {
        Text("●", color = EmuColors.Accent)
        Spacer(Modifier.width(8.dp))
        Text("Working…", style = MaterialTheme.typography.bodySmall, color = EmuColors.TextSecondary)
    }
}

@Composable
private fun EmptyHint() {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.SmartToy, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Text("Test assistant", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "Ask me to run a repeatable test on your devices — open an app, dial, hold, reboot.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun KeyBanner() {
    Row(
        Modifier.fillMaxWidth().background(EmuColors.AccentDim).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Key, null, Modifier.size(16.dp), tint = EmuColors.Accent)
        Spacer(Modifier.width(8.dp))
        Text(
            "No VCCode API key found. Set VCCODE_API_KEY (env var or .env) then restart.",
            style = MaterialTheme.typography.bodySmall,
            color = EmuColors.TextPrimary,
        )
    }
}

@Composable
private fun InputBar(
    input: String,
    onInput: (String) -> Unit,
    enabled: Boolean,
    streaming: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = onInput,
            modifier = Modifier.weight(1f),
            placeholder = { Text("Ask the AI…") },
            enabled = enabled,
            minLines = 1,
            maxLines = 5,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
        )
        Spacer(Modifier.width(6.dp))
        if (streaming) {
            IconButton(onClick = onStop) {
                Icon(Icons.Outlined.Stop, "Stop", tint = EmuColors.Error)
            }
        } else {
            IconButton(onClick = onSend, enabled = enabled && input.isNotBlank()) {
                Icon(Icons.AutoMirrored.Outlined.Send, "Send", tint = EmuColors.Accent)
            }
        }
    }
}

/** Copies [text] to the system clipboard (Compose Desktop runs on the JVM). */
private fun copyToClipboard(text: String) {
    runCatching {
        java.awt.Toolkit.getDefaultToolkit().systemClipboard
            .setContents(java.awt.datatransfer.StringSelection(text), null)
    }
}

/** Reads the persisted panel width in dp (defaults to 300). */
private fun readPanelWidth(): Float {
    val file = File(appDataDir(), "chat/panel-width.txt")
    return runCatching { file.readText().trim().toFloat() }.getOrDefault(300f)
}

/** Persists the panel width in dp so it survives restarts. */
private fun savePanelWidth(value: Float) {
    runCatching {
        val file = File(appDataDir(), "chat/panel-width.txt")
        file.parentFile?.mkdirs()
        file.writeText(value.toString())
    }
}
