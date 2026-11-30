package dev.emufleet.domain

import dev.emufleet.core.avd.Avd
import dev.emufleet.core.avd.AvdRepository
import dev.emufleet.core.avd.HardwareProfile
import dev.emufleet.core.sdk.Adb
import dev.emufleet.core.sdk.AndroidSdk
import dev.emufleet.core.sdk.Emulator
import dev.emufleet.core.sdk.LaunchOptions
import dev.emufleet.core.sdk.SystemImage
import dev.emufleet.core.sdk.SystemImages
import dev.emufleet.core.settings.AppSettings
import dev.emufleet.core.settings.SettingsStore
import dev.emufleet.core.settings.appDataDir
import dev.emufleet.core.grpc.EmulatorConnection
import dev.emufleet.core.grpc.EmulatorDiscovery
import dev.emufleet.domain.keymap.KeymapStore
import dev.emufleet.domain.macro.MacroController
import dev.emufleet.domain.macro.MacroStore
import dev.emufleet.domain.session.ConnectionTarget
import dev.emufleet.domain.session.InstanceSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.LocalTime

/**
 * The heart of EmuFleet: owns the list of instances, starts and stops emulators and keeps
 * [state] in sync with reality by polling `adb devices` every [POLL_INTERVAL_MS].
 *
 * The UI only reads [state] and calls the public functions; it never talks to adb directly.
 */
class FleetController(
    private val scope: CoroutineScope,
    private val settingsStore: SettingsStore = SettingsStore(),
    private val avdHome: File = AndroidSdk.avdHome(),
) {
    private val _state = MutableStateFlow(FleetState(settings = settingsStore.load()))
    val state: StateFlow<FleetState> = _state.asStateFlow()

    private val avdRepository = AvdRepository(avdHome)
    private val logDir = File(appDataDir(), "logs")

    private var sdk: AndroidSdk? = null
    private var adb: Adb? = null
    private var emulator: Emulator? = null

    /** gRPC connections to running emulators, keyed by adb serial. */
    private val connections = mutableMapOf<String, EmulatorConnection>()
    private val connectionLock = Mutex()

    /** Game controls (keyboard mapping), one file per app. */
    private val keymaps = KeymapStore(File(appDataDir(), "keymaps"))

    /** Saved macros and macro playback on any running instance. */
    val macros = MacroController(
        scope = scope,
        store = MacroStore(File(appDataDir(), "macros")),
        targetFor = { id -> targetFor(id) },
        log = { log(LogLevel.INFO, it) },
    )

    /** Launches started by us that adb does not report yet. Keyed by AVD id. */
    private val pendingLaunches = mutableMapOf<String, PendingLaunch>()
    /** Instances we asked to stop and that may still be visible to adb. */
    private val stopping = mutableSetOf<String>()
    /** Cache of `serial -> AVD id`, since asking the emulator console is slow. */
    private val serialToAvd = mutableMapOf<String, String>()
    private val bootedSerials = mutableSetOf<String>()
    private val unauthorizedSince = mutableMapOf<String, Long>()
    private val warnedSerials = mutableSetOf<String>()
    private val trackingLock = Mutex()
    private var pollJob: Job? = null

    private data class PendingLaunch(val port: Int, val process: Process, val startedAt: Long, val logFile: File)

    // ---------------------------------------------------------------- setup

    fun initialize() {
        configureTools(_state.value.settings)
        pollJob?.cancel()
        pollJob = scope.launch(Dispatchers.IO) {
            adb?.startServer()
            while (isActive) {
                runCatching { refresh() }.onFailure { log(LogLevel.ERROR, "Refresh failed: ${it.message}") }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private fun configureTools(settings: AppSettings) {
        sdk = AndroidSdk.locate(settings.sdkPath)
        adb = sdk?.let { Adb(it.adb) }
        emulator = sdk?.let { Emulator(it.emulator) }
        _state.update { it.copy(sdkFound = sdk != null, sdkPath = sdk?.root?.absolutePath) }
        if (sdk == null) {
            log(LogLevel.ERROR, "Android SDK not found. Set its path in Settings.")
        } else {
            log(LogLevel.INFO, "Using Android SDK at ${sdk!!.root}")
        }
    }

    fun updateSettings(settings: AppSettings) {
        settingsStore.save(settings)
        _state.update { it.copy(settings = settings) }
        configureTools(settings)
        log(LogLevel.SUCCESS, "Settings saved")
    }

    // ---------------------------------------------------------------- polling

    /** Rebuilds the instance list from the AVD files and the devices adb can see. */
    suspend fun refresh() = trackingLock.withLock {
        val avds = avdRepository.list()
        val adb = adb
        val devices = adb?.devices().orEmpty().filter { it.isEmulator }

        // Forget serials that disappeared, then identify the new ones.
        val liveSerials = devices.map { it.serial }.toSet()
        serialToAvd.keys.retainAll(liveSerials)
        closeConnectionsExcept(liveSerials)
        bootedSerials.retainAll(liveSerials)
        if (adb != null) {
            devices.filter { it.serial !in serialToAvd && it.isOnline }.forEach { device ->
                adb.avdName(device.serial)?.let { serialToAvd[device.serial] = it }
            }
            devices.filter { it.isOnline && it.serial !in bootedSerials && it.serial in serialToAvd }.forEach { device ->
                if (adb.isBootCompleted(device.serial)) {
                    bootedSerials += device.serial
                    log(LogLevel.SUCCESS, "${avds.firstOrNull { it.id == serialToAvd[device.serial] }?.displayName ?: device.serial} is ready")
                }
            }
        }
        // A device stuck in "authorizing"/"unauthorized" usually means its quick-boot snapshot has an old adb key.
        val now = System.currentTimeMillis()
        devices.filter { it.state == "authorizing" || it.state == "unauthorized" }.forEach { device ->
            val since = unauthorizedSince.getOrPut(device.serial) { now }
            if (now - since > AUTH_WARNING_MS && warnedSerials.add(device.serial)) {
                log(LogLevel.WARNING, "${device.serial} is stuck in \"${device.state}\". Stop it and use Cold boot from the ⋮ menu.")
            }
        }
        unauthorizedSince.keys.retainAll(devices.filter { !it.isOnline }.map { it.serial }.toSet())
        warnedSerials.retainAll(liveSerials)

        // Emulators that are still offline cannot answer "avd name"; match them by the port we gave them.
        devices.filter { it.serial !in serialToAvd }.forEach { device ->
            pendingLaunches.entries.firstOrNull { it.value.port == device.consolePort }?.let { serialToAvd[device.serial] = it.key }
        }
        val avdToSerial = serialToAvd.entries.associate { (serial, avd) -> avd to serial }

        val instances = avds.map { avd ->
            val serial = avdToSerial[avd.id]
            val pending = pendingLaunches[avd.id]
            val status = when {
                serial != null && avd.id in stopping -> InstanceStatus.STOPPING
                serial != null && serial in bootedSerials -> InstanceStatus.RUNNING
                serial != null -> InstanceStatus.BOOTING
                avd.id in stopping -> InstanceStatus.STOPPED
                pending != null && pending.process.isAlive && now - pending.startedAt < LAUNCH_TIMEOUT_MS -> InstanceStatus.STARTING
                else -> InstanceStatus.STOPPED
            }
            if (serial != null) pendingLaunches.remove(avd.id)
            if (serial == null) stopping.remove(avd.id)
            if (status == InstanceStatus.STOPPED && pending != null) {
                pendingLaunches.remove(avd.id)
                val reason = if (pending.process.isAlive) "did not appear in adb in time" else "exited with code ${pending.process.exitValue()}"
                log(LogLevel.ERROR, "${avd.displayName} $reason. See ${pending.logFile}")
            }
            Instance(avd = avd, status = status, serial = serial)
        }
        _state.update { it.copy(instances = instances) }
    }

    private fun instance(id: String): Instance? = _state.value.instances.firstOrNull { it.id == id }

    // ---------------------------------------------------------------- lifecycle

    fun start(id: String, coldBoot: Boolean = false, wipeData: Boolean = false) {
        scope.launch(Dispatchers.IO) { startInternal(id, coldBoot, wipeData) }
    }

    private suspend fun startInternal(id: String, coldBoot: Boolean = false, wipeData: Boolean = false) {
        val emulator = emulator ?: return log(LogLevel.ERROR, "Android SDK not configured")
        trackingLock.withLock {
            val current = instance(id) ?: return
            if (current.status.isActive || id in pendingLaunches) return

            val usedPorts = (serialToAvd.keys.mapNotNull { it.removePrefix("emulator-").toIntOrNull() } +
                pendingLaunches.values.map { it.port }).toSet()
            val port = Emulator.firstFreePort(usedPorts)
                ?: return log(LogLevel.ERROR, "No free emulator port left (limit is ${Emulator.CONSOLE_PORTS.count()} instances)")

            val settings = _state.value.settings
            val options = LaunchOptions(
                headless = settings.embedScreens,
                grpcPort = Emulator.grpcPortFor(port),
                gpuMode = settings.gpuMode,
                coldBoot = coldBoot,
                wipeData = wipeData,
            )
            val logFile = File(logDir, "${current.id}.log")
            val process = runCatching { emulator.start(current.id, port, options, logFile) }
                .getOrElse { return log(LogLevel.ERROR, "Could not start ${current.name}: ${it.message}") }

            pendingLaunches[id] = PendingLaunch(port, process, System.currentTimeMillis(), logFile)
            stopping.remove(id)
            _state.update { s -> s.copy(instances = s.instances.map { if (it.id == id) it.copy(status = InstanceStatus.STARTING) else it }) }
            val extra = when {
                wipeData -> " (wiping data)"
                coldBoot -> " (cold boot)"
                else -> ""
            }
            log(LogLevel.INFO, "Starting ${current.name} on port $port$extra")
        }
    }

    fun stop(id: String) {
        scope.launch(Dispatchers.IO) {
            val instance = instance(id) ?: return@launch
            trackingLock.withLock {
                stopping += id
                val pending = pendingLaunches.remove(id)
                if (instance.serial == null) {
                    // Not visible to adb yet: kill the process we started.
                    pending?.process?.destroy()
                }
            }
            _state.update { s -> s.copy(instances = s.instances.map { if (it.id == id) it.copy(status = InstanceStatus.STOPPING) else it }) }
            instance.serial?.let { adb?.killEmulator(it) }
            log(LogLevel.INFO, "Stopping ${instance.name}")
        }
    }

    /** Starts every stopped instance, waiting [AppSettings.staggerSeconds] between each one. */
    fun startAll() {
        scope.launch(Dispatchers.IO) {
            val toStart = _state.value.instances.filter { !it.status.isActive }
            if (toStart.isEmpty()) return@launch log(LogLevel.INFO, "All instances are already running")
            log(LogLevel.INFO, "Starting ${toStart.size} instance(s)")
            toStart.forEachIndexed { index, instance ->
                if (index > 0) delay(_state.value.settings.staggerSeconds * 1_000L)
                startInternal(instance.id)
            }
        }
    }

    fun stopAll() {
        _state.value.instances.filter { it.status.isActive }.forEach { stop(it.id) }
    }

    // ---------------------------------------------------------------- apps

    /** Installs [apk] on every given instance that is running, in parallel. */
    fun installApk(ids: Collection<String>, apk: File) {
        val adb = adb ?: return
        val targets = _state.value.instances.filter { it.id in ids && it.status == InstanceStatus.RUNNING && it.serial != null }
        if (targets.isEmpty()) return log(LogLevel.WARNING, "No running instance to install ${apk.name} on")
        targets.forEach { instance ->
            scope.launch(Dispatchers.IO) {
                withBusy(instance.id) {
                    log(LogLevel.INFO, "Installing ${apk.name} on ${instance.name}…")
                    val result = adb.install(instance.serial!!, apk)
                    if (result.isSuccess && "Success" in result.output) {
                        log(LogLevel.SUCCESS, "Installed ${apk.name} on ${instance.name}")
                    } else {
                        log(LogLevel.ERROR, "Install failed on ${instance.name}: ${result.output.lines().lastOrNull().orEmpty()}")
                    }
                }
            }
        }
    }

    suspend fun userPackages(id: String): List<String> {
        val serial = instance(id)?.serial ?: return emptyList()
        return adb?.userPackages(serial).orEmpty()
    }

    fun launchApp(ids: Collection<String>, packageName: String) {
        val adb = adb ?: return
        _state.value.instances.filter { it.id in ids && it.status == InstanceStatus.RUNNING }.forEach { instance ->
            scope.launch(Dispatchers.IO) {
                val result = adb.launchApp(instance.serial!!, packageName)
                if (result.isSuccess && "No activities found" !in result.output) {
                    log(LogLevel.SUCCESS, "Opened $packageName on ${instance.name}")
                } else {
                    log(LogLevel.ERROR, "Could not open $packageName on ${instance.name}")
                }
            }
        }
    }

    // ---------------------------------------------------------------- live control (gRPC)

    /**
     * Returns a gRPC connection to a running instance, creating it on first use. Returns null if
     * the emulator was not started by EmuFleet (no gRPC token) or is not ready yet.
     */
    suspend fun connection(id: String): EmulatorConnection? = connectionLock.withLock {
        val serial = instance(id)?.takeIf { it.status == InstanceStatus.RUNNING }?.serial ?: return null
        connections[serial]?.let { return it }
        val port = serial.removePrefix("emulator-").toIntOrNull() ?: return null
        val endpoint = EmulatorDiscovery.find(port)?.takeIf { it.token != null } ?: return null
        EmulatorConnection(endpoint).also { connections[serial] = it }
    }

    private suspend fun targetFor(id: String): ConnectionTarget? {
        val avd = instance(id)?.avd ?: return null
        val connection = connection(id) ?: return null
        return ConnectionTarget(connection, avd.width.takeIf { it > 0 } ?: 1080, avd.height.takeIf { it > 0 } ?: 1920)
    }

    /**
     * Opens a live session (screen + input) for the player screen. The caller must close it.
     * With [quiet], a failure is not logged (used while retrying).
     */
    suspend fun openSession(id: String, quiet: Boolean = false): InstanceSession? {
        val instance = instance(id) ?: return null
        val adb = adb ?: return null
        val connection = connection(id)
        if (connection == null) {
            if (!quiet) log(LogLevel.WARNING, "Cannot reach the screen of ${instance.name}. If it was started outside EmuFleet, restart it from here.")
            return null
        }
        return InstanceSession(instance, connection, adb, keymaps).also { it.start() }
    }

    private fun closeConnectionsExcept(liveSerials: Set<String>) {
        connections.keys.filter { it !in liveSerials }.forEach { serial ->
            connections.remove(serial)?.let { runCatching { it.close() } }
        }
    }

    // ---------------------------------------------------------------- instance management

    /** Android system images installed in the SDK, newest first. */
    fun systemImages(): List<SystemImage> = sdk?.let { SystemImages.installed(it.root) }.orEmpty()

    fun createInstance(templateId: String, name: String, hardware: HardwareProfile, image: SystemImage? = null) {
        scope.launch(Dispatchers.IO) {
            val template = avdRepository.find(templateId) ?: return@launch log(LogLevel.ERROR, "Template not found")
            runCatching { avdRepository.clone(template, name, hardware, image) }
                .onSuccess { log(LogLevel.SUCCESS, "Created instance ${it.displayName}") }
                .onFailure { log(LogLevel.ERROR, "Could not create instance: ${it.message}") }
            refresh()
        }
    }

    fun editInstance(id: String, name: String, hardware: HardwareProfile) {
        scope.launch(Dispatchers.IO) {
            val avd = avdRepository.find(id) ?: return@launch
            runCatching { avdRepository.updateHardware(avd, hardware, name) }
                .onSuccess { log(LogLevel.SUCCESS, "Updated ${it.displayName}. Restart it to apply hardware changes.") }
                .onFailure { log(LogLevel.ERROR, "Could not update ${avd.displayName}: ${it.message}") }
            refresh()
        }
    }

    fun deleteInstance(id: String) {
        scope.launch(Dispatchers.IO) {
            val instance = instance(id) ?: return@launch
            if (instance.status.isActive) return@launch log(LogLevel.WARNING, "Stop ${instance.name} before deleting it")
            runCatching { avdRepository.delete(instance.avd) }
                .onSuccess { log(LogLevel.SUCCESS, "Deleted ${instance.name}") }
                .onFailure { log(LogLevel.ERROR, "Could not delete ${instance.name}: ${it.message}") }
            refresh()
        }
    }

    fun templates(): List<Avd> = _state.value.instances.map { it.avd }

    fun openLogFolder() {
        logDir.mkdirs()
        runCatching { java.awt.Desktop.getDesktop().open(logDir) }
    }

    fun clearLogs() = _state.update { it.copy(logs = emptyList()) }

    // ---------------------------------------------------------------- helpers

    private suspend fun withBusy(id: String, block: suspend () -> Unit) {
        _state.update { it.copy(busy = it.busy + id) }
        try {
            block()
        } finally {
            _state.update { it.copy(busy = it.busy - id) }
        }
    }

    private fun log(level: LogLevel, message: String) {
        _state.update { it.copy(logs = (it.logs + LogEntry(LocalTime.now(), level, message)).takeLast(MAX_LOGS)) }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 2_000L
        private const val LAUNCH_TIMEOUT_MS = 3 * 60_000L
        private const val MAX_LOGS = 300
        private const val AUTH_WARNING_MS = 60_000L
    }
}
