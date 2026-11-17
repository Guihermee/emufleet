package dev.emufleet.ui.dialogs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.emufleet.core.avd.Avd
import dev.emufleet.core.avd.HardwareProfile
import dev.emufleet.core.sdk.GpuMode
import dev.emufleet.core.settings.AppSettings
import dev.emufleet.ui.components.pickFile

private val RAM_OPTIONS = listOf(1024, 2048, 3072, 4096, 6144, 8192)
private val MAX_CORES = Runtime.getRuntime().availableProcessors().coerceIn(2, 16)

/**
 * Create a new instance from a template, or edit an existing one.
 * When [editing] is not null, the template picker is hidden.
 */
@Composable
fun InstanceDialog(
    templates: List<Avd>,
    editing: Avd?,
    onDismiss: () -> Unit,
    onConfirm: (templateId: String, name: String, hardware: HardwareProfile) -> Unit,
) {
    var template by remember { mutableStateOf(editing ?: templates.firstOrNull()) }
    var name by remember { mutableStateOf(editing?.displayName ?: "Instance ${templates.size + 1}") }
    var ram by remember { mutableStateOf(editing?.ramMb ?: template?.ramMb ?: 2048) }
    var cores by remember { mutableStateOf((editing?.cores ?: template?.cores ?: 2).coerceAtMost(MAX_CORES)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing == null) "New instance" else "Edit ${editing.displayName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.width(420.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                if (editing == null) {
                    Labeled("Based on") {
                        Dropdown(
                            items = templates,
                            selected = template,
                            label = { "${it.displayName}  ·  API ${it.apiLevel}" },
                            onSelect = { template = it; ram = it.ramMb; cores = it.cores.coerceAtMost(MAX_CORES) },
                        )
                    }
                    Text(
                        "The new instance uses the same system image and screen as the template, " +
                            "and boots as a fresh device with its own data.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Labeled("Memory") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RAM_OPTIONS.forEach { option ->
                            FilterChip(selected = ram == option, onClick = { ram = option }, label = { Text("${option / 1024.0}".removeSuffix(".0") + " GB") })
                        }
                    }
                }

                Labeled("CPU cores: $cores") {
                    Slider(
                        value = cores.toFloat(),
                        onValueChange = { cores = it.toInt() },
                        valueRange = 1f..MAX_CORES.toFloat(),
                        steps = MAX_CORES - 2,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { template?.let { onConfirm(it.id, name.trim(), HardwareProfile(ram, cores)) } },
                enabled = name.isNotBlank() && template != null,
            ) { Text(if (editing == null) "Create" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Lists the user-installed apps of an instance and opens the chosen one on the selected instances. */
@Composable
fun LaunchAppDialog(
    title: String,
    loadPackages: suspend () -> List<String>,
    onDismiss: () -> Unit,
    onLaunch: (packageName: String) -> Unit,
) {
    var packages by remember { mutableStateOf<List<String>?>(null) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { packages = loadPackages() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.width(420.dp)) {
                OutlinedTextField(
                    query, { query = it },
                    label = { Text("Package name") },
                    placeholder = { Text("com.example.game") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                val list = packages
                when {
                    list == null -> Box(Modifier.fillMaxWidth().height(120.dp), Alignment.Center) { CircularProgressIndicator() }
                    list.isEmpty() -> Text("No installed apps found. Install an APK first.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(list.filter { query.isBlank() || it.contains(query, ignoreCase = true) }) { pkg ->
                            Text(
                                pkg,
                                modifier = Modifier.fillMaxWidth().clickable { onLaunch(pkg) }.padding(vertical = 10.dp, horizontal = 4.dp),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onLaunch(query.trim()) }, enabled = query.isNotBlank()) { Text("Open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun SettingsDialog(current: AppSettings, detectedSdk: String?, onDismiss: () -> Unit, onSave: (AppSettings) -> Unit) {
    var settings by remember { mutableStateOf(current) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.width(460.dp)) {
                PathField(
                    label = "Android SDK folder",
                    value = settings.sdkPath,
                    placeholder = detectedSdk ?: "Detect automatically",
                    onChange = { settings = settings.copy(sdkPath = it) },
                    onBrowse = { pickFile("Select adb.exe inside platform-tools", "exe")?.let { settings = settings.copy(sdkPath = it.parentFile.parent) } },
                )
                Labeled("Graphics") {
                    Dropdown(GpuMode.entries, settings.gpuMode, { it.label }) { settings = settings.copy(gpuMode = it) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Show screens inside EmuFleet", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Emulators run without their own window. Turn off to also get the classic emulator window.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(settings.embedScreens, { settings = settings.copy(embedScreens = it) })
                }
                Labeled("Delay between instances on \"Start all\": ${settings.staggerSeconds}s") {
                    Slider(
                        value = settings.staggerSeconds.toFloat(),
                        onValueChange = { settings = settings.copy(staggerSeconds = it.toInt()) },
                        valueRange = 0f..30f,
                    )
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(settings) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ConfirmDialog(title: String, message: String, confirmLabel: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------ small building blocks

@Composable
private fun Labeled(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
private fun <T> Dropdown(items: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(selected?.let(label) ?: "Select…", modifier = Modifier.weight(1f))
            Text("▾")
        }
        DropdownMenu(open, { open = false }) {
            items.forEach { item ->
                DropdownMenuItem(text = { Text(label(item)) }, onClick = { onSelect(item); open = false })
            }
        }
    }
}

@Composable
private fun PathField(label: String, value: String, placeholder: String, onChange: (String) -> Unit, onBrowse: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value, onChange,
            label = { Text(label) },
            placeholder = { Text(placeholder, maxLines = 1) },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = onBrowse) { Text("Browse") }
    }
}

/** Asks for one line of text, e.g. a macro name. */
@Composable
fun TextInputDialog(
    title: String,
    label: String,
    initial: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value, { value = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.width(360.dp))
        },
        confirmButton = { Button(onClick = { onConfirm(value.trim()) }, enabled = value.isNotBlank()) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
