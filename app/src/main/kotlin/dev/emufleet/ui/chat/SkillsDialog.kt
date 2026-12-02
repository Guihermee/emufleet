package dev.emufleet.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.emufleet.core.vccode.SkillStore
import dev.emufleet.ui.theme.EmuColors

/**
 * Editor for the reusable automation skills the assistant follows. Edits land on disk immediately,
 * so they apply to every chat (new and existing) without restarting.
 */
@Composable
fun SkillsDialog(store: SkillStore, onDismiss: () -> Unit) {
    var skills by remember { mutableStateOf(store.list()) }
    var selected by remember { mutableStateOf<String?>(skills.firstOrNull()) }
    var name by remember { mutableStateOf(selected.orEmpty()) }
    var content by remember { mutableStateOf(selected?.let { store.read(it) }.orEmpty()) }

    fun open(s: String?) {
        selected = s
        name = s.orEmpty()
        content = s?.let { store.read(it) }.orEmpty()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Skills da IA") },
        text = {
            Row(Modifier.width(640.dp).height(440.dp)) {
                Column(Modifier.width(220.dp).fillMaxHeight().padding(end = 12.dp)) {
                    Text("Instruções", style = MaterialTheme.typography.labelLarge, color = EmuColors.TextSecondary)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(skills) { s ->
                            TextButton(onClick = { open(s) }, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    s,
                                    maxLines = 1,
                                    style = if (s == selected) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                                    color = if (s == selected) EmuColors.Accent else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                    OutlinedButton(onClick = { open(null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Nova skill")
                    }
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Nome (sem .md)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = content,
                        onValueChange = { content = it },
                        label = { Text("Conteúdo (markdown)") },
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val n = name.trim()
                    if (n.isNotEmpty()) {
                        store.save(n, content)
                        skills = store.list()
                        selected = n
                    }
                },
            ) { Text("Salvar") }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = {
                        val s = selected
                        if (s != null && s.isNotEmpty()) {
                            store.delete(s)
                            skills = store.list()
                            open(skills.firstOrNull())
                        }
                    },
                ) { Text("Excluir", color = EmuColors.Error) }
                TextButton(onClick = onDismiss) { Text("Fechar") }
            }
        },
    )
}
