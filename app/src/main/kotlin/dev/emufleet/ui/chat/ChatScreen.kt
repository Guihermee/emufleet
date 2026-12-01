package dev.emufleet.ui.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.emufleet.core.vccode.ChatController
import dev.emufleet.core.vccode.ChatMessage
import dev.emufleet.core.vccode.ChatState
import dev.emufleet.ui.theme.EmuColors

@Composable
fun ChatScreen(controller: ChatController, onBack: () -> Unit) {
    val state by controller.state.collectAsState()
    var input by remember { mutableStateOf("") }
    var modelMenu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    // Keep the newest message in view while the reply streams in.
    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.content?.length) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.size - 1)
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Header(
            state = state,
            onBack = onBack,
            modelMenu = modelMenu,
            setModelMenu = { modelMenu = it },
            onSelectModel = { id -> controller.setModel(id); modelMenu = false },
        )

        if (!state.keyConfigured) KeyBanner()

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state.keyConfigured && state.messages.isEmpty()) {
                item { EmptyHint() }
            }
            items(state.messages) { m ->
                when (m.role) {
                    "tool" -> ToolLine(m.content)
                    else -> MessageBubble(m, streaming = state.streaming && m.content.isEmpty() && m.role == "assistant")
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
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }

        InputBar(
            input = input,
            onInput = { input = it },
            enabled = state.keyConfigured,
            streaming = state.streaming,
            onSend = { controller.send(input); input = "" },
        )
    }
}

@Composable
private fun Header(
    state: ChatState,
    onBack: () -> Unit,
    modelMenu: Boolean,
    setModelMenu: (Boolean) -> Unit,
    onSelectModel: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onBack) {
            Icon(Icons.Outlined.ChevronLeft, null)
            Text("Fleet")
        }
        Spacer(Modifier.width(12.dp))
        Icon(Icons.Outlined.SmartToy, null, Modifier.size(20.dp), tint = EmuColors.Accent)
        Spacer(Modifier.width(8.dp))
        Text("AI assistant", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.weight(1f))
        Box {
            OutlinedButton(onClick = { setModelMenu(true) }) {
                Text(
                    state.model,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 220.dp),
                )
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Outlined.ArrowDropDown, null)
            }
            DropdownMenu(expanded = modelMenu, onDismissRequest = { setModelMenu(false) }) {
                if (state.models.isEmpty()) {
                    DropdownMenuItem(text = { Text("Loading models…") }, onClick = {}, enabled = false)
                }
                (if (state.models.isEmpty()) listOf(state.model) else state.models).forEach { id ->
                    DropdownMenuItem(
                        text = { Text(id, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        onClick = { onSelectModel(id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(message: ChatMessage, streaming: Boolean) {
    val user = message.role == "user"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
        Box(
            Modifier
                .widthIn(max = 560.dp)
                .background(if (user) EmuColors.AccentDim else EmuColors.SurfaceHigh, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            if (streaming) {
                Text("…", color = EmuColors.TextSecondary)
            } else {
                Text(message.content, style = MaterialTheme.typography.bodyMedium, color = EmuColors.TextPrimary)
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
    Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.SmartToy, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text("Test assistant ready", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "Ask me to plan or run a repeatable test on your devices — CHIP/WhatsApp calls, hold/resume, reboots.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 420.dp),
        )
    }
}

@Composable
private fun KeyBanner() {
    Row(
        Modifier.fillMaxWidth().background(EmuColors.AccentDim).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Key, null, Modifier.size(18.dp), tint = EmuColors.Accent)
        Spacer(Modifier.width(10.dp))
        Text(
            "No VCCode API key found. Set VCCODE_API_KEY (env var or a .env next to the app) then restart.",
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
) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = onInput,
            modifier = Modifier.weight(1f),
            placeholder = { Text("Message the AI…") },
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (enabled && !streaming && input.isNotBlank()) onSend() }),
        )
        Spacer(Modifier.width(10.dp))
        IconButton(onClick = onSend, enabled = enabled && !streaming && input.isNotBlank()) {
            Icon(Icons.AutoMirrored.Outlined.Send, "Send", tint = EmuColors.Accent)
        }
    }
}
