package dev.emufleet.ui.dialogs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import dev.emufleet.core.avd.DevicePreset
import dev.emufleet.core.avd.HardwareProfile
import dev.emufleet.core.avd.Screen
import dev.emufleet.core.emulator.EmulatorBackend
import dev.emufleet.core.sdk.SystemImage
import dev.emufleet.core.sdk.GpuMode
import dev.emufleet.core.settings.AppSettings
import dev.emufleet.ui.components.pickFile
import dev.emufleet.ui.theme.EmuColors

private val RAM_OPTIONS = listOf(1024, 2048, 3072, 4096, 6144, 8192)
private val STORAGE_OPTIONS = listOf(8, 16, 32, 64)
/** New instances get at least this much storage: big games do not fit in the old 6 GB default. */
private const val DEFAULT_NEW_STORAGE_GB = 16
private val MAX_CORES = Runtime.getRuntime().availableProcessors().coerceIn(2, 16)

/**
 * Create a new instance from a template, or edit an existing one.
 * When [editing] is not null, the template picker is hidden.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InstanceDialog(
    templates: List<Avd>,
    editing: Avd?,
    onDismiss: () -> Unit,
    images: List<SystemImage> = emptyList(),
    onConfirm: (templateId: String, name: String, hardware: HardwareProfile, image: SystemImage?) -> Unit,
) {
    var template by remember { mutableStateOf(editing ?: templates.firstOrNull()) }
    var name by remember { mutableStateOf(editing?.displayName ?: "Instance ${templates.size + 1}") }
    var ram by remember { mutableStateOf(editing?.ramMb ?: template?.ramMb ?: 2048) }
    var cores by remember { mutableStateOf((editing?.cores ?: template?.cores ?: 2).coerceAtMost(MAX_CORES)) }
    // Android version: preselect the one the template runs.
    var image by remember { mutableStateOf(images.firstOrNull { sameDir(it.sysDir, template?.sysDir) } ?: images.firstOrNull()) }
    val currentStorage = editing?.storageGb
    var storage by remember {
        mutableStateOf(editing?.storageGb ?: maxOf(template?.storageGb ?: 0, DEFAULT_NEW_STORAGE_GB))
    }
    val initialScreen = (editing ?: template)?.screen ?: DevicePreset.PHONE.screen
    var preset by remember { mutableStateOf(DevicePreset.of(initialScreen)) }
    var customWidth by remember { mutableStateOf(initialScreen.width.toString()) }
    var customHeight by remember { mutableStateOf(initialScreen.height.toString()) }
    var customDensity by remember { mutableStateOf(initialScreen.density.toString()) }
    val screen: Screen? = preset?.screen ?: run {
        val w = customWidth.toIntOrNull()
        val h = customHeight.toIntOrNull()
        val d = customDensity.toIntOrNull()
        if (w != null && h != null && d != null) Screen(w, h, d).takeIf { it.isValid() } else null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing == null) "New instance" else "Edit ${editing.displayName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.width(420.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                if (editing == null) {
                    Labeled("Android version") {
                        Dropdown(
                            items = images,
                            selected = image,
                            label = { it.label },
                            onSelect = { image = it },
                        )
                        Text(
                            if (images.size <= 1) {
                                "Only one Android version is installed. Download more in Android Studio → Tools → SDK Manager → " +
                                    "SDK Platforms → Show Package Details (pick a \"Google Play x86_64\" system image). " +
                                    "They appear here automatically."
                            } else {
                                "More versions: Android Studio → Tools → SDK Manager → SDK Platforms → Show Package Details."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Labeled("Copy settings from") {
                        Dropdown(
                            items = templates,
                            selected = template,
                            label = { "${it.displayName}  ·  API ${it.apiLevel}" },
                            onSelect = {
                                template = it
                                ram = it.ramMb
                                cores = it.cores.coerceAtMost(MAX_CORES)
                                images.firstOrNull { img -> sameDir(img.sysDir, it.sysDir) }?.let { img -> image = img }
                            },
                        )
                    }
                    Text(
                        "The new instance boots as a fresh device with its own data.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Labeled("Device") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        DevicePreset.entries.forEach { p ->
                            FilterChip(
                                selected = preset == p,
                                onClick = {
                                    preset = p
                                    // Tablets need more memory to run games smoothly.
                                    if (p.screen.isTablet && ram < 4096) ram = 4096
                                },
                                label = { Text(p.label) },
                            )
                        }
                        FilterChip(selected = preset == null, onClick = { preset = null }, label = { Text("Custom") })
                    }
                    val chosen = preset
                    if (chosen != null) {
                        Text(
                            chosen.description + if (chosen.screen.isLandscape) " · landscape" else " · portrait",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NumberField("Width", customWidth, { customWidth = it }, Modifier.weight(1f))
                            NumberField("Height", customHeight, { customHeight = it }, Modifier.weight(1f))
                            NumberField("DPI", customDensity, { customDensity = it }, Modifier.weight(1f))
                        }
                        Text(
                            if (screen == null) {
                                "Sizes from ${Screen.MIN_SIDE} to ${Screen.MAX_SIDE} px, DPI from ${Screen.MIN_DENSITY} to ${Screen.MAX_DENSITY}."
                            } else {
                                "Width larger than height starts in landscape. Android will treat it as a " +
                                    (if (screen.isTablet) "tablet." else "phone.")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (screen == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (editing != null && screen != null && screen != editing.screen) {
                        Text(
                            "The new screen is used the next time this instance starts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Labeled("Memory") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RAM_OPTIONS.forEach { option ->
                            FilterChip(selected = ram == option, onClick = { ram = option }, label = { Text("${option / 1024.0}".removeSuffix(".0") + " GB") })
                        }
                    }
                }

                Labeled("Storage (apps and games)") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        STORAGE_OPTIONS.forEach { option ->
                            FilterChip(
                                selected = storage == option,
                                onClick = { storage = option },
                                // An existing instance can only grow.
                                enabled = currentStorage == null || option >= currentStorage,
                                label = { Text("$option GB") },
                            )
                        }
                    }
                    when {
                        currentStorage != null && storage != currentStorage -> Text(
                            "Android only uses the new size ($storage GB) after ⋮ → Wipe data and start, which erases " +
                                "this instance (apps, accounts, saves). A restart or cold boot is not enough.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EmuColors.Booting,
                        )
                        currentStorage != null && currentStorage !in STORAGE_OPTIONS -> Text(
                            "Currently $currentStorage GB.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        else -> Text(
                            "Space on your PC is only used as the device fills up.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
                onClick = { template?.let { onConfirm(it.id, name.trim(), HardwareProfile(ram, cores, screen, storage), image) } },
                enabled = name.isNotBlank() && template != null && screen != null,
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

/**
 * Connects to a phone or tablet that is reachable over the network (`adb connect`). Devices on USB
 * need nothing here: adb reports them on its own.
 */
@Composable
fun ConnectDeviceDialog(onDismiss: () -> Unit, onConnect: (String) -> Unit) {
    var address by remember { mutableStateOf("") }
    val target = address.trim()
    val valid = Regex("""^[\w.\-]+:\d{1,5}$""").matches(target)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect a device over Wi-Fi") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.width(440.dp)) {
                Text(
                    "On the phone, turn on Developer options and Wireless debugging, then type the address it shows. " +
                        "Phones on USB already appear in the fleet — nothing to do for them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Labeled("Address") {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("192.168.0.10:5555") },
                        isError = target.isNotEmpty() && !valid,
                    )
                }
            }
        },
        confirmButton = { Button(onClick = { onConnect(target) }, enabled = valid) { Text("Connect") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun SettingsDialog(current: AppSettings, detectedSdk: String?, onDismiss: () -> Unit, onSave: (AppSettings) -> Unit) {
    var settings by remember { mutableStateOf(current) }
    var unlimited by remember { mutableStateOf(current.maxToolIterations <= 0) }
    var lastFinite by remember { mutableStateOf(current.maxToolIterations.coerceIn(10, 200)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.width(460.dp)) {
                Labeled("Emulator backend") {
                    Dropdown(EmulatorBackend.entries.filter { it != EmulatorBackend.PHYSICAL }, settings.backend, { it.label }) { settings = settings.copy(backend = it) }
                }
                if (settings.backend == EmulatorBackend.AVD) {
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
                } else if (settings.backend == EmulatorBackend.ENGINE) {
                    PathField(
                        label = "Engine folder",
                        value = settings.engineRoot,
                        placeholder = "Leave empty to use the default EmuFleet folder",
                        onChange = { settings = settings.copy(engineRoot = it) },
                        // The engine keeps QEMU in `qemu/`, so picking its exe gives the folder above it.
                        onBrowse = { pickFile("Select qemu-system-x86_64.exe in the engine's qemu folder", "exe")?.let { settings = settings.copy(engineRoot = it.parentFile.parent) } },
                    )
                    Text(
                        "The engine is EmuFleet's own emulator: QEMU plus a bundled Android system. Instances are " +
                            "separate disks on top of one shared system image, so a new instance costs a few kilobytes. " +
                            "Nothing is installed on the machine and BlueStacks is not used.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "EmuFleet drives the BlueStacks 5 you already have: it lists the instances of bluestacks.conf, " +
                            "starts and stops them and controls their screens. BlueStacks is not bundled or modified. " +
                            "Screens are captured from the BlueStacks window, so they keep working while it stays open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Labeled("Delay between instances on \"Start all\": ${settings.staggerSeconds}s") {
                    Slider(
                        value = settings.staggerSeconds.toFloat(),
                        onValueChange = { settings = settings.copy(staggerSeconds = it.toInt()) },
                        valueRange = 0f..30f,
                    )
                }
                Labeled(if (unlimited) "AI tool steps per turn: sem limite" else "AI tool steps per turn: ${settings.maxToolIterations}") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Sem limite (∞)", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "A IA continua até concluir ou até você apertar Parar no chat.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = unlimited,
                            onCheckedChange = { checked ->
                                unlimited = checked
                                settings = if (checked) {
                                    lastFinite = settings.maxToolIterations.coerceIn(10, 200)
                                    settings.copy(maxToolIterations = 0)
                                } else {
                                    settings.copy(maxToolIterations = lastFinite)
                                }
                            },
                        )
                    }
                    if (!unlimited) {
                        Slider(
                            value = settings.maxToolIterations.coerceIn(10, 200).toFloat(),
                            onValueChange = { settings = settings.copy(maxToolIterations = it.toInt()) },
                            valueRange = 10f..200f,
                        )
                    }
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

/** Compares two `image.sysdir.1` values, ignoring slash direction and the trailing separator. */
private fun sameDir(a: String?, b: String?): Boolean {
    fun norm(s: String?) = s.orEmpty().replace('/', '\\').trimEnd('\\').lowercase()
    return a != null && b != null && norm(a) == norm(b)
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { new -> onChange(new.filter(Char::isDigit).take(4)) },
        label = { Text(label) },
        singleLine = true,
        modifier = modifier,
    )
}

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
