package dev.emufleet.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.emufleet.domain.LogEntry
import dev.emufleet.ui.theme.MonoStyle
import dev.emufleet.ui.theme.color
import java.time.format.DateTimeFormatter

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")

/** Collapsible activity log at the bottom of the window. */
@Composable
fun LogPanel(logs: List<LogEntry>, onClear: () -> Unit, onOpenFolder: () -> Unit) {
    var expanded by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()
    LaunchedEffect(logs.size) { if (logs.isNotEmpty()) listState.animateScrollToItem(logs.lastIndex) }

    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Terminal, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text("Activity", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(8.dp))
            logs.lastOrNull()?.takeIf { !expanded }?.let {
                Text(it.message, style = MonoStyle, color = it.level.color(), maxLines = 1)
            }
            Spacer(Modifier.weight(1f))
            Tooltip("Open emulator log files") {
                IconButton(onClick = onOpenFolder) { Icon(Icons.Outlined.FolderOpen, "Open logs folder", Modifier.size(18.dp)) }
            }
            Tooltip("Clear") {
                IconButton(onClick = onClear) { Icon(Icons.Outlined.DeleteSweep, "Clear log", Modifier.size(18.dp)) }
            }
            Icon(if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess, null)
        }
        AnimatedVisibility(expanded) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().height(150.dp).background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                items(logs) { entry ->
                    Row {
                        Text(entry.time.format(timeFormat), style = MonoStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Text(entry.message, style = MonoStyle, color = entry.level.color())
                    }
                }
            }
        }
    }
}
