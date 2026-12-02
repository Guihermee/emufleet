package dev.emufleet.domain

import dev.emufleet.core.avd.Avd
import dev.emufleet.core.avd.AvdRepository
import dev.emufleet.core.avd.HardwareProfile
import dev.emufleet.core.bluestacks.BlueStacksInstall
import dev.emufleet.core.bluestacks.BlueStacksInstance
import dev.emufleet.core.bluestacks.BlueStacksTransport
import dev.emufleet.core.bluestacks.BlueStacksWindow
import dev.emufleet.core.bluestacks.InstanceWindow
import dev.emufleet.core.emulator.EmulatorBackend
import dev.emufleet.core.emulator.EmulatorTransport
import dev.emufleet.core.emulator.ScreenStreamTransport
import dev.emufleet.core.emulator.ScreencapTransport
import dev.emufleet.core.physical.PhysicalDevice
import dev.emufleet.core.engine.EngineBootstrap
import dev.emufleet.core.engine.EngineInstall
import dev.emufleet.core.engine.EngineInstanceStore
import dev.emufleet.core.engine.EngineLauncher
import dev.emufleet.core.engine.EnginePorts
import dev.emufleet.core.engine.EngineSpec
import dev.emufleet.core.grpc.EmulatorConnection
import dev.emufleet.core.grpc.EmulatorDiscovery
import dev.emufleet.core.sdk.Adb
import dev.emufleet.core.sdk.AndroidSdk
import dev.emufleet.core.sdk.DisplayState
import dev.emufleet.core.sdk.Emulator
import dev.emufleet.core.sdk.LaunchOptions
import dev.emufleet.core.sdk.SystemImage
import dev.emufleet.core.sdk.SystemImages
import dev.emufleet.core.process.ProcessRunner
import dev.emufleet.core.settings.AppSettings
import dev.emufleet.core.settings.SettingsStore
import dev.emufleet.core.settings.appDataDir
import dev.emufleet.domain.keymap.KeymapStore
import dev.emufleet.domain.macro.MacroController
import dev.emufleet.domain.macro.MacroEvent
import dev.emufleet.domain.macro.MacroStore
import dev.emufleet.domain.macro.PlaybackOptions
import dev.emufleet.domain.macro.TouchAction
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
import java.net.ServerSocket
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Collections

/**
 * The heart of EmuFleet: owns the list of instances, starts and stops emulators and keeps
 * [state] in sync with reality by polling every [POLL_INTERVAL_MS].
 *
 * Two emulator backends are supported and only the selected one is polled:
 *
 * - [EmulatorBackend.AVD] drives the Android SDK emulator through `adb` and its gRPC API;
 * - [EmulatorBackend.BLUESTACKS] lists the instances of an installed BlueStacks 5, starts them with
 *   `HD-Player.exe` and controls their windows (see [BlueStacksTransport]).
 *
 * The UI only reads [state] and calls the public functions; it never talks to adb directly.
 */
class FleetController(
    private val scope: CoroutineScope,
    private val settingsStore: SettingsStore = SettingsStore(),
    private val avdHome: File = AndroidSdk.avdHome(),
    /** How to find BlueStacks; injectable so tests do not need a real installation. */
    private val locateBlueStacks: () -> BlueStacksInstall? = { BlueStacksInstall.locate() },
) : DeviceOps {
    private val _state = MutableStateFlow(
        settingsStore.load().let { FleetState(settings = it, backend = it.backend) }
    )
    val state: StateFlow<FleetState> = _state.asStateFlow()

    private val avdRepository = AvdRepository(avdHome)
    private val logDir = File(appDataDir(), "logs")

    private var sdk: AndroidSdk? = null
    private var adb: Adb? = null
    private var emulator: Emulator? = null
    private var blueStacks: BlueStacksInstall? = null

    /** gRPC connections to running emulators, keyed by adb serial. */
    private val connections = mutableMapOf<String, EmulatorConnection>()
    private val connectionLock = Mutex()

    /** BlueStacks windows and transports, keyed by process id and instance name. */
    private val blueStacksResources = Any()
    private val blueStacksWindows = mutableMapOf<Long, BlueStacksWindow>()
    private val blueStacksTransports = mutableMapOf<String, BlueStacksTransport>()
    /** BlueStacks adb serials already connected, so `adb connect` runs once per instance. */
    private val connectedSerials = mutableSetOf<String>()
    /** BlueStacks instances we launched, and when; used for the STARTING status. */
    private val blueStacksStarting = mutableMapOf<String, Long>()
    /** BlueStacks instances we asked to stop, until their window disappears. */
    private val blueStacksStopping = mutableSetOf<String>()

    /** The engine's files, when that backend is selected. */
    private var engine: EngineInstall? = null
    private var engineStore: EngineInstanceStore? = null
    /** QEMU processes of the engine instances, with the ports each one was given. */
    private val engines = mutableMapOf<String, EngineRuntime>()
    /** Engine instances whose Android finished booting and answers adb. */
    private val engineReady = mutableSetOf<String>()
    /** Engine instances we asked to stop, until their process exits. */
    private val engineStopping = mutableSetOf<String>()
    /** Screen transports of the engine instances, keyed by instance id. */
    private val engineTransports = mutableMapOf<String, ScreencapTransport>()
    /** What each connected phone or tablet reported about itself, read once per connection. */
    private val physicalDevices = mutableMapOf<String, PhysicalDevice>()
    /** Screen transports of the physical devices, keyed by instance id. */
    private val physicalTransports = mutableMapOf<String, EmulatorTransport>()
    private val runner = ProcessRunner()

    /** Game controls (keyboard mapping), one file per app. */
    private val keymaps = KeymapStore(File(appDataDir(), "keymaps"))

    /** Saved macros and macro playback on any running instance. */
    val macros = MacroController(
        scope = scope,
        store = MacroStore(File(appDataDir(), "macros")),
        targetFor = { id -> targetFor(id) },
        deviceFor = { id -> instance(id)?.macroDevice },
        log = { log(LogLevel.INFO, it) },
    )

    /** AI macro recording: the device identities being recorded, the start time, and captured events. */
    private val recordingDevices = mutableSetOf<String>()
    private var recordingStart = 0L
    private val recordedEvents = Collections.synchronizedList(mutableListOf<MacroEvent>())

    /** Launches started by us that adb does not report yet. Keyed by AVD id. */
    private val pendingLaunches = mutableMapOf<String, PendingLaunch>()
    /** Instances we asked to stop and that may still be visible to adb. */
    private val stopping = mutableSetOf<String>()
    /** Cache of `serial -> AVD id`, since asking the emulator console is slow. */
    private val serialToAvd = mutableMapOf<String, String>()
    private val bootedSerials = mutableSetOf<String>()
    private val unauthorizedSince = mutableMapOf<String, Long>()
    private val warnedSerials = mutableSetOf<String>()
    /** Physical-device warnings already shown, keyed `kind:serial`, so a replug warns again. */
    private val physicalWarnings = mutableSetOf<String>()
    private val trackingLock = Mutex()
    private var pollJob: Job? = null

    private data class PendingLaunch(val port: Int, val process: Process, val startedAt: Long, val logFile: File)

    /** A running engine instance: its QEMU process, the ports it owns and where it logs. */
    private class EngineRuntime(
        val spec: EngineSpec,
        val ports: EnginePorts,
        val handle: ProcessHandle,
        val logFile: File,
    )

    // ---------------------------------------------------------------- setup

    fun initialize() {
        configureTools(_state.value.settings)
        pollJob?.cancel()
        pollJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                runCatching { refresh() }.onFailure { log(LogLevel.ERROR, "Refresh failed: ${it.message}") }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private fun configureTools(settings: AppSettings) {
        sdk = AndroidSdk.locate(settings.sdkPath)
        blueStacks = if (settings.backend == EmulatorBackend.BLUESTACKS) locateBlueStacks() else null
        engine = if (settings.backend == EmulatorBackend.ENGINE) EngineInstall.locate(settings.engineRoot) else null
        engineStore = engine?.let { EngineInstanceStore(it) }
        // Each backend brings its own adb: BlueStacks ships one, and the engine can carry one too,
        // so neither of them needs an Android SDK on the machine.
        adb = sdk?.let { Adb(it.adb) }
            ?: blueStacks?.adb?.takeIf { it.isFile }?.let { Adb(it) }
            ?: engine?.adb?.let { Adb(it) }
        emulator = sdk?.let { Emulator(it.emulator) }

        val ready = when (settings.backend) {
            EmulatorBackend.AVD -> sdk != null
            EmulatorBackend.BLUESTACKS -> blueStacks != null
            EmulatorBackend.ENGINE -> engine?.isReady == true && adb != null
            // Never selected: physical devices are listed next to the chosen backend, not as one.
            EmulatorBackend.PHYSICAL -> false
        }
        _state.update {
            it.copy(
                backend = settings.backend,
                backendReady = ready,
                sdkFound = sdk != null,
                sdkPath = sdk?.root?.absolutePath,
            )
        }
        when {
            settings.backend == EmulatorBackend.AVD && sdk == null ->
                log(LogLevel.ERROR, "Android SDK not found. Set its path in Settings.")
            settings.backend == EmulatorBackend.BLUESTACKS && blueStacks == null ->
                log(LogLevel.ERROR, "BlueStacks 5 not found. Install it, or set BLUESTACKS_HOME, then save Settings.")
            settings.backend == EmulatorBackend.ENGINE -> {
                val problem = engine?.problem()
                when {
                    problem != null -> log(LogLevel.ERROR, "EmuFleet Engine is incomplete: $problem")
                    adb == null -> log(
                        LogLevel.ERROR,
                        "EmuFleet Engine needs adb: install the Android SDK platform-tools, or place adb.exe in ${engine!!.root}",
                    )
                    else -> log(LogLevel.INFO, "Using the EmuFleet Engine at ${engine!!.root}")
                }
            }
            settings.backend == EmulatorBackend.BLUESTACKS ->
                log(LogLevel.INFO, "Using BlueStacks at ${blueStacks!!.root}")
            sdk != null ->
                log(LogLevel.INFO, "Using Android SDK at ${sdk!!.root}")
        }
    }

    fun updateSettings(settings: AppSettings) {
        val previous = _state.value.backend
        settingsStore.save(settings)
        _state.update { it.copy(settings = settings) }
        configureTools(settings)
        if (settings.backend != previous) {
            // Resources of the backend being left are no longer usable.
            runCatching { closeConnectionsExcept(emptySet()) }
            releaseBlueStacks()
            // Engine instances are whole virtual machines; leaving them orphaned would keep their
            // disks locked, so they are shut down before the window moves to another backend.
            if (previous == EmulatorBackend.ENGINE) scope.launch(Dispatchers.IO) { stopAllEngines() }
            scope.launch(Dispatchers.IO) { runCatching { refresh() } }
        }
        log(LogLevel.SUCCESS, "Settings saved")
    }

    // ---------------------------------------------------------------- polling

    /** Rebuilds the instance list from the selected backend. */
    suspend fun refresh() = trackingLock.withLock {
        when (_state.value.backend) {
            EmulatorBackend.AVD -> refreshAvd()
            EmulatorBackend.BLUESTACKS -> refreshBlueStacks()
            EmulatorBackend.ENGINE -> refreshEngine()
            // Physical devices are never a backend of their own; see the call below.
            EmulatorBackend.PHYSICAL -> Unit
        }
        // A phone on the desk is not an alternative to the emulators: it is listed next to them,
        // whatever backend the fleet is running on.
        refreshPhysical()
    }

    /** AVD mode: AVD files on disk plus the emulators `adb devices` reports. */
    private suspend fun refreshAvd() {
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
            Instance(avd = avd, status = status, serial = serial, backend = EmulatorBackend.AVD)
        }
        // Phones are listed next to the emulators; keep them so polling never makes one vanish.
        _state.update { s -> s.copy(instances = instances + s.instances.filter { it.isPhysical }) }
    }

    /**
     * BlueStacks mode: instances from `bluestacks.conf`, status from their windows.
     *
     * The command line of a player is unreadable (Windows hides it for a process BlueStacks started
     * itself), so an instance counts as running when its window is on screen, and as starting when
     * its adb port is open but the window is still loading.
     */
    private suspend fun refreshBlueStacks() {
        val install = blueStacks
        if (install == null) {
            _state.update { s -> s.copy(instances = s.instances.filter { it.isPhysical }, backendReady = false) }
            return
        }
        val now = System.currentTimeMillis()
        val configs = install.instances()
        val windows = BlueStacksWindow.instanceWindows()
        val windowByInstance = matchWindows(configs, windows)

        val instances = configs.map { config ->
            val window = windowByInstance[config.name]
            val stopping = config.name in blueStacksStopping
            val startingSince = blueStacksStarting[config.name]
            val status = when {
                window != null && stopping -> InstanceStatus.STOPPING
                window != null -> InstanceStatus.RUNNING
                stopping -> InstanceStatus.STOPPED
                config.isAdbListening() -> InstanceStatus.STARTING
                startingSince != null && now - startingSince < LAUNCH_TIMEOUT_MS -> InstanceStatus.STARTING
                else -> InstanceStatus.STOPPED
            }
            when (status) {
                InstanceStatus.STOPPED -> {
                    blueStacksStarting.remove(config.name)
                    blueStacksStopping.remove(config.name)
                }
                InstanceStatus.RUNNING -> blueStacksStarting.remove(config.name)
                else -> Unit
            }
            Instance(config.toAvd(), status, config.adbSerial, EmulatorBackend.BLUESTACKS)
        }
        blueStacksStarting.keys.retainAll(configs.map { it.name }.toSet())
        releaseBlueStacks(
            liveInstances = instances.filter { it.status.isActive }.map { it.id }.toSet(),
            liveProcesses = windows.map { it.pid }.toSet(),
        )
        // Phones are listed next to the emulators; keep them so polling never makes one vanish.
        _state.update { s -> s.copy(instances = instances + s.instances.filter { it.isPhysical }, backendReady = true) }
        connectAdb(instances)
    }

    /**
     * Pairs each configured instance with the window showing it. BlueStacks titles the window with
     * the instance's display name; when names were changed after the window opened, the screen size
     * is the next best hint.
     */
    private fun matchWindows(
        configs: List<BlueStacksInstance>,
        windows: List<InstanceWindow>,
    ): Map<String, InstanceWindow> {
        val matched = mutableMapOf<String, InstanceWindow>()
        val free = windows.toMutableList()
        configs.forEach { config ->
            val exact = free.firstOrNull { it.title.equals(config.displayName, ignoreCase = true) } ?: return@forEach
            matched[config.name] = exact
            free.remove(exact)
        }
        configs.filter { it.name !in matched }.forEach { config ->
            val bySize = free.firstOrNull { it.width == config.width && it.height == config.height } ?: return@forEach
            matched[config.name] = bySize
            free.remove(bySize)
        }
        if (configs.size == 1 && free.size == 1) matched[configs.single().name] = free.single()
        return matched
    }

    /**
     * Engine mode: instances from the engine folder, status from the QEMU process behind each one.
     *
     * The process is the source of truth: an instance whose QEMU exited is stopped even if adb still
     * lists a stale transport. A QEMU left over from an earlier EmuFleet session holds the instance's
     * disk, so it is shut down and reported instead of being silently adopted without its ports.
     */
    private suspend fun refreshEngine() {
        val install = engine
        val store = engineStore
        if (install == null || store == null) {
            _state.update { s -> s.copy(instances = s.instances.filter { it.isPhysical }, backendReady = false) }
            return
        }
        val specs = store.list()
        val adb = adb
        val devices = adb?.devices().orEmpty()
        val leftovers = if (specs.any { it.id !in engines }) liveEngineHandles(install, specs.map { it.id }) else emptyMap()

        val instances = specs.map { spec ->
            val runtime = engines[spec.id]
            leftovers[spec.id]?.let { handle ->
                handle.destroy()
                log(LogLevel.WARNING, "${spec.name} was still running from a previous session; stopped it so it can start again")
            }
            val alive = runtime?.handle?.isAlive == true
            val serial = runtime?.ports?.serialName
            val online = serial != null && devices.any { it.serial == serial && it.isOnline }
            val status = when {
                alive && spec.id in engineReady && online -> InstanceStatus.RUNNING
                alive && online -> InstanceStatus.BOOTING
                alive -> InstanceStatus.STARTING
                else -> InstanceStatus.STOPPED
            }
            if (!alive) {
                val wasTracked = runtime != null
                val wasStopping = spec.id in engineStopping
                engines.remove(spec.id)
                engineReady -= spec.id
                engineStopping -= spec.id
                engineTransports.remove(spec.id)?.let { runCatching { it.close() } }
                if (wasTracked && serial != null) runCatching { adb?.disconnect(serial) }
                if (wasTracked && !wasStopping) {
                    log(LogLevel.ERROR, "${spec.name} stopped unexpectedly. See ${runtime.logFile}")
                }
            }
            Instance(
                avd = spec.toAvd(install),
                status = status,
                serial = serial,
                backend = EmulatorBackend.ENGINE,
            )
        }

        // Booting takes a while; asking once per poll is enough and keeps the refresh cheap.
        if (adb != null) {
            instances.filter { it.status == InstanceStatus.BOOTING }.forEach { instance ->
                val serial = instance.serial ?: return@forEach
                if (runCatching { adb.isBootCompleted(serial) }.getOrDefault(false)) {
                    engineReady += instance.id
                    log(LogLevel.SUCCESS, "${instance.name} is ready")
                }
            }
        }

        // Phones are listed next to the emulators; keep them so polling never makes one vanish.
        _state.update { s -> s.copy(instances = instances + s.instances.filter { it.isPhysical }, backendReady = true) }
    }

    /** QEMU processes still holding an instance's disk, keyed by instance id. */
    private fun liveEngineHandles(install: EngineInstall, ids: Collection<String>): Map<String, ProcessHandle> {
        if (ids.isEmpty()) return emptyMap()
        val found = mutableMapOf<String, ProcessHandle>()
        ProcessHandle.allProcesses().forEach { handle ->
            val commandLine = runCatching { handle.info().commandLine().orElse("") }.getOrDefault("")
            if (commandLine.isEmpty() || "qemu-system" !in commandLine) return@forEach
            // Our command line is `-drive file=<disk>,format=qcow2,...`, so the comma ends the name.
            ids.firstOrNull { "${install.overlay(it).name}," in commandLine }
                ?.let { found.putIfAbsent(it, handle) }
        }
        return found
    }

    /**
     * BlueStacks instances are reached over TCP (`127.0.0.1:5555`). adb is how EmuFleet injects touch,
     * keys and text, so each running instance has to be connected before the player opens.
     */
    /**
     * Adds the phones and tablets `adb devices` reports to the fleet, whether they came over USB or
     * through `adb connect`.
     *
     * Serials that already belong to another instance are skipped: the engine reaches its guests on
     * `127.0.0.1:<port>`, which does not look like an emulator serial but is one.
     */
    private suspend fun refreshPhysical() {
        val adb = adb ?: return
        // Only emulators are skipped here: phones are rebuilt from their own list below.
        val known = _state.value.instances.filterNot { it.isPhysical }.mapNotNull { it.serial }.toSet()
        val devices = runCatching { adb.devices() }.getOrDefault(emptyList())
            .filterNot { it.isEmulator || it.serial in known }

        val live = devices.map { it.serial }.toSet()
        physicalDevices.keys.retainAll(live)
        // A Wi-Fi serial carries a colon of its own, so only the first one separates the key.
        physicalWarnings.retainAll { key -> key.substringAfter(':') in live }
        closePhysicalExcept(live)

        val instances = devices.map { device ->
            // Reading the device takes four adb round trips, so it is kept until it disappears.
            val info = physicalDevices[device.serial]
                ?: runCatching { PhysicalDevice.describe(adb, device.serial) }
                    .onFailure { error ->
                        if (physicalWarnings.add("describe:${device.serial}")) {
                            log(LogLevel.WARNING, "Could not read ${device.serial}: ${error.message ?: error::class.simpleName}")
                        }
                    }
                    .getOrNull()
                ?: PhysicalDevice.unknown(device.serial)
            if (device.isOnline) physicalDevices[device.serial] = info

            when {
                device.state == "unauthorized" && physicalWarnings.add("usb:${device.serial}") ->
                    log(
                        LogLevel.WARNING,
                        "${info.model} (${device.serial}) is waiting for authorization. " +
                            "Accept the \"Allow USB debugging\" prompt on the device.",
                    )
                device.state == "offline" && physicalWarnings.add("offline:${device.serial}") ->
                    log(LogLevel.WARNING, "${info.model} (${device.serial}) is offline. Replug it or run adb reconnect.")
            }

            val status = when {
                !device.isOnline -> InstanceStatus.STOPPED
                runCatching { adb.isBootCompleted(device.serial) }.getOrDefault(false) -> InstanceStatus.RUNNING
                else -> InstanceStatus.BOOTING
            }
            Instance(
                avd = info.toAvd(),
                status = status,
                serial = device.serial,
                backend = EmulatorBackend.PHYSICAL,
            )
        }
        // Replace only the phones: the emulators in the list come from the backend refresh.
        _state.update { s -> s.copy(instances = s.instances.filterNot { it.isPhysical } + instances) }
    }

    /** Drops the transports of devices that are no longer connected. */
    private fun closePhysicalExcept(live: Set<String>) {
        val ids = live.map { "device:$it" }.toSet()
        physicalTransports.keys.filter { it !in ids }.forEach { id ->
            physicalTransports.remove(id)?.let { runCatching { it.close() } }
        }
    }

    /**
     * Connects to a device over Wi-Fi, the way `adb connect` does, and lists it with the others.
     * USB devices are already reachable the moment they are plugged in, so only TCP addresses come
     * through here.
     */
    fun connectDevice(address: String) {
        val target = address.trim()
        if (!PhysicalDevice.isWireless(target)) {
            return log(LogLevel.WARNING, "Type the address as host:port, for example 192.168.0.10:5555")
        }
        val adb = adb ?: return log(LogLevel.ERROR, "Android SDK not configured")
        scope.launch(Dispatchers.IO) {
            val connected = runCatching { adb.connect(target) }.getOrDefault(false)
            if (connected) {
                log(LogLevel.SUCCESS, "Connected to $target")
            } else {
                log(
                    LogLevel.WARNING,
                    "Could not connect to $target. Enable wireless debugging on the device " +
                        "(Developer options → Wireless debugging) and check the port.",
                )
            }
            refresh()
        }
    }

    private suspend fun connectAdb(instances: List<Instance>) {
        val adb = adb ?: return
        instances.filter { it.status == InstanceStatus.RUNNING }.forEach { instance ->
            val serial = instance.serial ?: return@forEach
            if (serial in connectedSerials) return@forEach
            val connected = runCatching { adb.connect(serial) }.getOrDefault(false)
            if (connected) {
                connectedSerials += serial
            } else if (warnedSerials.add("adb:$serial")) {
                log(LogLevel.WARNING, "Could not reach ${instance.name} on $serial: app detection and the app list need adb.")
            }
        }
        connectedSerials.retainAll(instances.filter { it.status.isActive }.mapNotNull { it.serial }.toSet())
    }

    private fun instance(id: String): Instance? = _state.value.instances.firstOrNull { it.id == id }

    // ---------------------------------------------------------------- lifecycle

    fun start(id: String, coldBoot: Boolean = false, wipeData: Boolean = false) {
        scope.launch(Dispatchers.IO) { startInternal(id, coldBoot, wipeData) }
    }

    private suspend fun startInternal(id: String, coldBoot: Boolean = false, wipeData: Boolean = false) {
        val target = instance(id) ?: return
        when (target.backend) {
            EmulatorBackend.AVD -> startAvd(id, coldBoot, wipeData)
            EmulatorBackend.BLUESTACKS -> startBlueStacks(id, coldBoot, wipeData)
            EmulatorBackend.ENGINE -> startEngine(id, wipeData)
            // A physical device is already on; "start" means making sure adb can reach it.
            EmulatorBackend.PHYSICAL -> connectPhysical(target)
        }
    }

    private suspend fun startAvd(id: String, coldBoot: Boolean, wipeData: Boolean) {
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

    private suspend fun startBlueStacks(id: String, coldBoot: Boolean, wipeData: Boolean) {
        val install = blueStacks ?: return log(LogLevel.ERROR, "BlueStacks not found")
        trackingLock.withLock {
            val current = instance(id) ?: return
            if (current.status.isActive) return
            if (coldBoot || wipeData) log(LogLevel.WARNING, "BlueStacks boots its own way: cold boot and data wipe are ignored")
            // Touch, keys and text are injected through adb, which BlueStacks leaves off by default.
            if (runCatching { install.enableAdbAccess() }.getOrDefault(false)) {
                log(LogLevel.INFO, "Enabled ADB access for BlueStacks in ${install.conf.name} (needed to control the instance)")
            }
            val logFile = File(logDir, "bluestacks-$id.log")
            runCatching { install.start(id, logFile) }
                .getOrElse { return log(LogLevel.ERROR, "Could not start ${current.name}: ${it.message}") }
            blueStacksStarting[id] = System.currentTimeMillis()
            blueStacksStopping.remove(id)
            _state.update { s -> s.copy(instances = s.instances.map { if (it.id == id) it.copy(status = InstanceStatus.STARTING) else it }) }
            log(LogLevel.INFO, "Starting ${current.name} in BlueStacks")
        }
    }

    /**
     * Starts one engine instance: creates its overlay disk on first use, launches QEMU, then
     * provisions the guest through the serial console (network, adb port, screen size).
     *
     * The guest only answers after the kernel is up, so this coroutine waits — the lock is released
     * before waiting, which is what lets a "Start all" run instances in sequence while others boot.
     */
    private suspend fun startEngine(id: String, wipeData: Boolean) {
        val install = engine ?: return log(LogLevel.ERROR, "EmuFleet Engine is not configured")
        val store = engineStore ?: return log(LogLevel.ERROR, "EmuFleet Engine is not configured")

        val runtime = trackingLock.withLock {
            val spec = store.find(id) ?: return@withLock null
            if (engines[id]?.handle?.isAlive == true) return@withLock null
            if (wipeData) {
                if (id in engineReady) {
                    log(LogLevel.WARNING, "Stop ${spec.name} before wiping it")
                    return@withLock null
                }
                store.wipe(id)
                log(LogLevel.INFO, "Wiped the disk of ${spec.name}")
            }
            launchEngine(install, spec)
        } ?: return

        val spec = runtime.spec
        val result = EngineBootstrap().provision(runtime.ports.serial, spec)
        if (!result.ok || !runtime.handle.isAlive) {
            if (runtime.handle.isAlive) runtime.handle.destroy()
            log(LogLevel.ERROR, "${spec.name} did not start: ${result.detail}. See ${runtime.logFile}")
            return
        }

        val adbClient = adb ?: return
        val serial = runtime.ports.serialName
        if (!connectRetry(adbClient, serial)) {
            log(LogLevel.WARNING, "${spec.name} booted but adb could not reach $serial")
            return
        }
        var booted = false
        val deadline = System.currentTimeMillis() + BOOT_WAIT_MS
        while (!booted && System.currentTimeMillis() < deadline && runtime.handle.isAlive) {
            booted = runCatching { adbClient.isBootCompleted(serial) }.getOrDefault(false)
            if (!booted) delay(2_000)
        }
        when {
            booted -> {
                engineReady += id
                log(LogLevel.SUCCESS, "${spec.name} is ready")
            }
            runtime.handle.isAlive ->
                log(LogLevel.WARNING, "${spec.name} is taking too long to boot. See ${runtime.logFile}")
        }
    }

    /** Creates the overlay if needed and launches QEMU. Returns null (and logs) when it cannot. */
    private suspend fun launchEngine(install: EngineInstall, spec: EngineSpec): EngineRuntime? {
        val overlay = install.overlay(spec.id)
        if (!overlay.isFile) {
            val created = runner.run(EngineLauncher.overlayCommand(install, overlay), OVERLAY_TIMEOUT_SECONDS)
            if (!created.isSuccess) {
                log(
                    LogLevel.ERROR,
                    "Could not create the disk of ${spec.name}: ${created.output.lines().lastOrNull().orEmpty()}",
                )
                return null
            }
        }
        val ports = freePorts()
        val logFile = File(logDir, "engine-${spec.id}.log")
        val process = runCatching { runner.launch(EngineLauncher.command(install, spec, overlay, ports), logFile) }
            .getOrElse {
                log(LogLevel.ERROR, "Could not start ${spec.name}: ${it.message}")
                return null
            }
        val runtime = EngineRuntime(spec, ports, process.toHandle(), logFile)
        engines[spec.id] = runtime
        engineReady -= spec.id
        engineStopping -= spec.id
        _state.update { s ->
            s.copy(instances = s.instances.map { if (it.id == spec.id) it.copy(status = InstanceStatus.STARTING) else it })
        }
        log(LogLevel.INFO, "Starting ${spec.name} (adb ${ports.serialName})")
        return runtime
    }

    /** Two ports QEMU can bind right now: the serial console and the forwarded adb. */
    private fun freePorts(): EnginePorts {
        val console = ServerSocket(0)
        val adb = ServerSocket(0)
        return try {
            EnginePorts(serial = console.localPort, adb = adb.localPort)
        } finally {
            runCatching { console.close() }
            runCatching { adb.close() }
        }
    }

    /** adb needs a moment after adbd restarts, so the connection is retried. */
    private suspend fun connectRetry(adb: Adb, serial: String): Boolean {
        repeat(10) {
            if (runCatching { adb.connect(serial) }.getOrDefault(false)) return true
            delay(1_500)
        }
        return false
    }

    /** Powers the guest off and, if it does not leave on its own, ends the QEMU process. */
    private suspend fun stopEngine(instance: Instance) {
        val runtime = engines[instance.id]
        trackingLock.withLock { engineStopping += instance.id }
        _state.update { s ->
            s.copy(instances = s.instances.map { if (it.id == instance.id) it.copy(status = InstanceStatus.STOPPING) else it })
        }
        log(LogLevel.INFO, "Stopping ${instance.name}")

        val handle = runtime?.handle
        if (handle == null) {
            trackingLock.withLock { engineStopping -= instance.id }
            log(LogLevel.WARNING, "${instance.name} is not running")
            return
        }
        val serial = runtime.ports.serialName
        val adbClient = adb
        if (adbClient != null) runCatching { adbClient.shell(serial, "reboot", "-p", timeout = 10) }

        val deadline = System.currentTimeMillis() + STOP_TIMEOUT_MS
        while (handle.isAlive && System.currentTimeMillis() < deadline) delay(500)
        if (handle.isAlive) handle.destroy()
        val forced = System.currentTimeMillis() + 5_000
        while (handle.isAlive && System.currentTimeMillis() < forced) delay(200)
        if (handle.isAlive) handle.destroyForcibly()

        engines.remove(instance.id)
        engineReady -= instance.id
        engineStopping -= instance.id
        engineTransports.remove(instance.id)?.let { runCatching { it.close() } }
        if (adbClient != null) runCatching { adbClient.disconnect(serial) }
        log(LogLevel.SUCCESS, "Stopped ${instance.name}")
    }

    /**
     * "Starting" a physical device only means making sure adb can reach it: the hardware runs
     * whether EmuFleet does or not, and a USB device is reachable the moment it is plugged in.
     */
    private suspend fun connectPhysical(instance: Instance) {
        val adb = adb ?: return
        val serial = instance.serial ?: return
        if (PhysicalDevice.isWireless(serial)) {
            val connected = runCatching { adb.connect(serial) }.getOrDefault(false) ||
                runCatching { adb.devices().any { it.serial == serial && it.isOnline } }.getOrDefault(false)
            if (connected) {
                log(LogLevel.SUCCESS, "${instance.name} is reachable on $serial")
            } else {
                log(LogLevel.WARNING, "${instance.name} did not answer on $serial")
            }
        }
        refresh()
    }

    /**
     * Letting go of a physical device closes its screen transport; a Wi-Fi connection is also
     * disconnected, so the device stops being listed until it is connected again.
     */
    private suspend fun stopPhysical(instance: Instance) {
        physicalTransports.remove(instance.id)?.let { runCatching { it.close() } }
        val serial = instance.serial
        if (serial != null && PhysicalDevice.isWireless(serial)) {
            runCatching { adb?.disconnect(serial) }
            physicalDevices.remove(serial)
            log(LogLevel.INFO, "Disconnected ${instance.name} ($serial)")
        } else if (serial != null) {
            log(LogLevel.INFO, "Closed ${instance.name}. Unplug it to remove it from the fleet.")
        }
        refresh()
    }

    /** Shuts down every engine instance, used when the backend is switched away from. */
    private suspend fun stopAllEngines() {
        engines.keys.toList().forEach { id ->
            val current = instance(id)
            if (current != null) {
                stopEngine(current)
            } else {
                engines.remove(id)?.handle?.destroy()
                engineReady -= id
                engineStopping -= id
            }
        }
    }

    fun stop(id: String) {
        scope.launch(Dispatchers.IO) {
            val instance = instance(id) ?: return@launch
            when (instance.backend) {
                EmulatorBackend.AVD -> stopAvd(instance)
                EmulatorBackend.BLUESTACKS -> stopBlueStacks(instance)
                EmulatorBackend.ENGINE -> stopEngine(instance)
                EmulatorBackend.PHYSICAL -> stopPhysical(instance)
            }
        }
    }

    private suspend fun stopAvd(instance: Instance) {
        trackingLock.withLock {
            stopping += instance.id
            val pending = pendingLaunches.remove(instance.id)
            if (instance.serial == null) {
                // Not visible to adb yet: kill the process we started.
                pending?.process?.destroy()
            }
        }
        _state.update { s -> s.copy(instances = s.instances.map { if (it.id == instance.id) it.copy(status = InstanceStatus.STOPPING) else it }) }
        instance.serial?.let { adb?.killEmulator(it) }
        log(LogLevel.INFO, "Stopping ${instance.name}")
    }

    private suspend fun stopBlueStacks(instance: Instance) {
        trackingLock.withLock {
            blueStacksStopping += instance.id
            blueStacksStarting.remove(instance.id)
        }
        _state.update { s -> s.copy(instances = s.instances.map { if (it.id == instance.id) it.copy(status = InstanceStatus.STOPPING) else it }) }
        log(LogLevel.INFO, "Stopping ${instance.name}")
        releaseBlueStacksInstance(instance.id)
        val install = blueStacks ?: return
        val config = install.instance(instance.id) ?: return
        val window = matchWindows(install.instances(), BlueStacksWindow.instanceWindows())[instance.id]
        if (window == null) {
            trackingLock.withLock { blueStacksStopping.remove(instance.id) }
            if (config.isAdbListening()) {
                log(LogLevel.WARNING, "Could not find the window of ${instance.name}. Close it from BlueStacks.")
            } else {
                log(LogLevel.WARNING, "${instance.name} is not running")
            }
            return
        }
        // BlueStacks saves its data when the player exits, so this is its own "Quit".
        runCatching { BlueStacksInstall.stopProcess(window.pid) }
            .onSuccess { log(LogLevel.SUCCESS, "Stopped ${instance.name}") }
            .onFailure { log(LogLevel.ERROR, "Could not stop ${instance.name}: ${it.message}") }
    }

    /** Starts every stopped instance, waiting [AppSettings.staggerSeconds] between each one. */
    fun startAll() {
        scope.launch(Dispatchers.IO) {
            // A phone that is not answering is not "stopped" — nothing here can boot it.
            val toStart = _state.value.instances.filter { !it.status.isActive && !it.isPhysical }
            if (toStart.isEmpty()) return@launch log(LogLevel.INFO, "All instances are already running")
            log(LogLevel.INFO, "Starting ${toStart.size} instance(s)")
            toStart.forEachIndexed { index, instance ->
                if (index > 0) delay(_state.value.settings.staggerSeconds * 1_000L)
                startInternal(instance.id)
            }
        }
    }

    fun stopAll() {
        _state.value.instances.filter { it.status.isActive && !it.isPhysical }.forEach { stop(it.id) }
    }

    // ---------------------------------------------------------------- apps

    /** Installs [apk] on every given instance that is running, in parallel. */
    fun installApk(ids: Collection<String>, apk: File) {
        if (_state.value.backend == EmulatorBackend.BLUESTACKS) {
            installApkBlueStacks(ids, apk)
            return
        }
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

    private fun installApkBlueStacks(ids: Collection<String>, apk: File) {
        val install = blueStacks ?: return log(LogLevel.ERROR, "BlueStacks not found")
        val targets = _state.value.instances.filter { it.id in ids && it.status == InstanceStatus.RUNNING }
        if (targets.isEmpty()) return log(LogLevel.WARNING, "No running instance to install ${apk.name} on")
        targets.forEach { instance ->
            scope.launch(Dispatchers.IO) {
                withBusy(instance.id) {
                    log(LogLevel.INFO, "Installing ${apk.name} on ${instance.name}…")
                    val result = runCatching { install.installApk(instance.id, apk) }.getOrElse {
                        return@withBusy log(LogLevel.ERROR, "Install failed on ${instance.name}: ${it.message}")
                    }
                    if (result.isSuccess) {
                        log(LogLevel.SUCCESS, "Installed ${apk.name} on ${instance.name}")
                    } else {
                        log(LogLevel.ERROR, "Install failed on ${instance.name}: ${result.output.lines().lastOrNull().orEmpty()}")
                    }
                }
            }
        }
    }

    suspend fun userPackages(id: String): List<String> {
        val instance = instance(id) ?: return emptyList()
        val adb = adb ?: return emptyList()
        val serial = instance.serial ?: return emptyList()
        return runCatching {
            when (instance.backend) {
                EmulatorBackend.AVD -> adb.userPackages(serial)
                // Older BlueStacks builds answer only `dumpsys`; the newer ones take `pm` as well.
                EmulatorBackend.BLUESTACKS -> adb.userPackages(serial).ifEmpty { adb.dumpedUserPackages(serial) }
                EmulatorBackend.ENGINE -> adb.userPackages(serial)
                EmulatorBackend.PHYSICAL -> adb.userPackages(serial)
            }
        }.getOrElse {
            log(LogLevel.WARNING, "Could not list apps on ${instance.name}: ${it.message}")
            emptyList()
        }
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

    // ---------------------------------------------------------------- AI device tools (DeviceOps)

    override fun listDevices(): List<DeviceInfo> =
        _state.value.instances.mapIndexed { i, inst ->
            DeviceInfo(i + 1, inst.id, inst.name, inst.status.name, inst.serial, inst.isPhysical)
        }

    override suspend fun deviceInfo(device: String): String {
        val target = resolveDevice(device) ?: return "No device matches \"$device\"."
        val serial = target.serial
        val adb = this.adb
        if (serial == null || adb == null) {
            return "${target.name}: ${target.status.name.lowercase()}${if (serial == null) " (not connected to adb yet)" else ""}"
        }
        val booted = runCatching { adb.isBootCompleted(serial) }.getOrDefault(false)
        val display = runCatching { adb.displayState(serial) }.getOrNull()
        return buildString {
            append("${target.name} (id=${target.id}, serial=$serial, status=${target.status.name.lowercase()})")
            append("\nbootCompleted=$booted")
            if (display != null) append("\nrotation=${display.rotation}, foreground=${display.foregroundPackage ?: "none"}")
        }
    }

    override suspend fun tap(device: String, x: Int, y: Int): String {
        val result = deviceCommand(device) { serial, adb ->
            val r = adb.tap(serial, x, y)
            if (r.isSuccess) "Tapped ($x, $y)" else "adb error: ${r.output.take(300)}"
        }
        if (result.startsWith("Tapped")) recordingTag(device)?.let { tag ->
            val t = System.currentTimeMillis() - recordingStart
            recordedEvents += MacroEvent.Touch(t, TouchAction.DOWN, x, y, tag)
            recordedEvents += MacroEvent.Touch(t + 80, TouchAction.UP, x, y, tag)
        }
        return result
    }

    override suspend fun typeText(device: String, text: String): String {
        val result = deviceCommand(device) { serial, adb ->
            val r = adb.inputText(serial, text)
            if (r.isSuccess) "Typed ${text.length} chars" else "adb error: ${r.output.take(300)}"
        }
        if (result.startsWith("Typed")) recordingTag(device)?.let { tag ->
            recordedEvents += MacroEvent.Text(System.currentTimeMillis() - recordingStart, text, tag)
        }
        return result
    }

    override suspend fun keyEvent(device: String, keycode: String): String {
        val result = deviceCommand(device) { serial, adb ->
            val r = adb.keyEvent(serial, keycode)
            if (r.isSuccess) "Sent $keycode" else "adb error: ${r.output.take(300)}"
        }
        if (result.startsWith("Sent")) recordingTag(device)?.let { tag ->
            val t = System.currentTimeMillis() - recordingStart
            val key = macroKeyName(keycode)
            val upper = keycode.trim().uppercase()
            when {
                key != null -> recordedEvents += MacroEvent.Key(t, key, tag)
                upper == "KEYCODE_CALL" || upper == "KEYCODE_ENDCALL" ->
                    recordedEvents += MacroEvent.Shell(t, "input keyevent $upper", tag)
            }
        }
        return result
    }

    override suspend fun launchApp(device: String, packageName: String): String {
        val result = deviceCommand(device) { serial, adb ->
            val r = adb.launchApp(serial, packageName)
            if (r.isSuccess && "No activities found" !in r.output) "Opened $packageName" else "Failed: ${r.output.take(300)}"
        }
        if (result.startsWith("Opened")) recordingTag(device)?.let { tag ->
            recordedEvents += MacroEvent.Launch(System.currentTimeMillis() - recordingStart, packageName, tag)
        }
        return result
    }

    override suspend fun dial(device: String, number: String): String {
        val result = deviceCommand(device) { serial, adb ->
            val r = adb.shell(serial, "am", "start", "-a", "android.intent.action.CALL", "-d", "tel:$number")
            if (r.isSuccess) "Dialing $number" else "Failed: ${r.output.take(300)}"
        }
        if (result.startsWith("Dialing")) recordingTag(device)?.let { tag ->
            recordedEvents += MacroEvent.Shell(System.currentTimeMillis() - recordingStart, "am start -a android.intent.action.CALL -d tel:$number", tag)
        }
        return result
    }

    override suspend fun endCall(device: String): String {
        val result = deviceCommand(device) { serial, adb ->
            val r = adb.keyEvent(serial, "KEYCODE_ENDCALL")
            if (r.isSuccess) "Ended call" else "Failed: ${r.output.take(300)}"
        }
        if (result.startsWith("Ended")) recordingTag(device)?.let { tag ->
            recordedEvents += MacroEvent.Shell(System.currentTimeMillis() - recordingStart, "input keyevent KEYCODE_ENDCALL", tag)
        }
        return result
    }

    override suspend fun reboot(device: String): String = deviceCommand(device) { serial, adb ->
        val r = adb.shell(serial, "reboot", timeout = 20)
        if (r.isSuccess) "Rebooting" else "Failed: ${r.output.take(300)}"
    }

    override suspend fun shell(device: String, command: String): String {
        val result = deviceCommand(device) { serial, adb ->
            val r = adb.shell(serial, command, timeout = 30)
            r.output.takeIf { it.isNotBlank() } ?: "(no output)"
        }
        recordingTag(device)?.let { tag ->
            recordedEvents += MacroEvent.Shell(System.currentTimeMillis() - recordingStart, command, tag)
        }
        return result
    }

    override suspend fun screen(device: String): String = deviceCommand(device) { serial, adb ->
        val dump = adb.shell(serial, "uiautomator", "dump", "/sdcard/window_dump.xml", timeout = 30)
        if (!dump.isSuccess) return@deviceCommand "Failed to dump UI: ${dump.output.take(300)}"
        val xml = adb.shell(serial, "cat", "/sdcard/window_dump.xml", timeout = 10).output
        compactUi(xml).ifBlank { "(blank screen)" }
    }

    override suspend fun screenshot(device: String): String = deviceCommand(device) { serial, adb ->
        val png = runCatching { adb.screencapPng(serial, timeout = 20) }.getOrNull()
            ?: return@deviceCommand "Failed to capture screenshot"
        val dir = File(System.getProperty("user.home"), "Pictures/EmuFleet").apply { mkdirs() }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val file = File(dir, "screenshot-$stamp.png").apply { writeBytes(png) }
        "Saved screenshot to ${file.absolutePath} (${png.size} bytes)"
    }

    override fun listMacros(): String {
        val all = macros.macros.value
        if (all.isEmpty()) return "No macros saved yet."
        return all.joinToString("\n") { m -> "- ${m.name} (${m.actionCount} actions, ${m.durationMs / 1000.0}s)" }
    }

    override fun macroStatus(): String {
        val running = macros.playbacks.value
        if (running.isEmpty()) return "No macro is playing right now."
        return running.entries.joinToString("\n") { (id, p) ->
            val label = instance(id)?.name ?: id
            val runs = if (p.totalRuns == 0) "run ${p.run} (until stopped)" else "run ${p.run}/${p.totalRuns}"
            "- $label: \"${p.macroName}\" ($runs)"
        }
    }

    override fun playMacro(name: String, device: String, repeat: Int): String {
        val macro = macros.macros.value.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return "No macro named \"$name\". Saved: ${macros.macros.value.joinToString(", ") { it.name }.ifBlank { "(none)" }}"
        val ids = macroTargets(device) ?: return "No device matches \"$device\"."
        if (ids.isEmpty()) return "No running devices to play on."
        macros.play(macro, ids, PlaybackOptions(repeat = repeat.coerceAtLeast(0)))
        val runs = if (repeat == 0) "until stopped" else "x$repeat"
        return "Playing \"${macro.name}\" on ${ids.size} device(s) ($runs)"
    }

    override fun stopMacro(device: String): String {
        if (device.trim().equals("all", ignoreCase = true)) {
            val count = macros.playbacks.value.size
            macros.stopAll()
            return if (count == 0) "Nothing was playing." else "Stopped macro playback on $count device(s)."
        }
        val target = resolveDevice(device) ?: return "No device matches \"$device\"."
        macros.stop(target.id)
        return "Stopped macro playback on ${target.name}."
    }

    override fun startMacroRecording(device: String): String {
        if (recordingDevices.isNotEmpty()) return "Already recording; call stop_macro_recording first."
        val all = device.trim().equals("all", ignoreCase = true)
        val targets: List<Instance> = if (all) {
            _state.value.instances.filter { it.status == InstanceStatus.RUNNING }
        } else {
            listOf(resolveDevice(device) ?: return "No device matches \"$device\".")
        }
        if (targets.isEmpty()) return "No running devices to record."
        val missing = targets.firstOrNull { it.serial == null }
        if (missing != null) return "${missing.name} is ${missing.status.name.lowercase()}; start it before recording."
        recordingDevices.clear()
        recordingDevices.addAll(targets.map { it.macroDevice })
        recordingStart = System.currentTimeMillis()
        recordedEvents.clear()
        return "Recording macro on ${targets.joinToString(", ") { it.name }}. Perform taps/keys/text, then call stop_macro_recording with a name."
    }

    override fun stopMacroRecording(name: String): String {
        if (recordingDevices.isEmpty()) return "Not recording."
        val instances = _state.value.instances
        val displays = recordingDevices.mapNotNull { tag ->
            val inst = instances.firstOrNull { it.macroDevice == tag }
            val w = inst?.avd?.width?.takeIf { it > 0 }
            val h = inst?.avd?.height?.takeIf { it > 0 }
            if (w != null && h != null) tag to (w to h) else null
        }.toMap()
        val primary = instances.firstOrNull { it.macroDevice in recordingDevices }
        val width = primary?.avd?.width?.takeIf { it > 0 } ?: 1080
        val height = primary?.avd?.height?.takeIf { it > 0 } ?: 1920
        val saved = macros.save(name, width, height, recordedEvents.toList(), displays)
        recordingDevices.clear()
        recordedEvents.clear()
        return if (saved != null) {
            "Saved macro \"${saved.name}\" (${saved.actionCount} actions, ${saved.durationMs / 1000.0}s)"
        } else {
            "Nothing was recorded — no macro saved."
        }
    }

    override fun deleteMacro(name: String): String {
        val macro = macros.macros.value.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return "No macro named \"$name\". Saved: ${macros.macros.value.joinToString(", ") { it.name }.ifBlank { "(none)" }}"
        macros.delete(macro)
        return "Deleted macro \"${macro.name}\"."
    }

    /** Device identity used to tag a recorded event, or null when [device] is not being recorded. */
    private fun recordingTag(device: String): String? {
        if (recordingDevices.isEmpty()) return null
        val tag = resolveDevice(device)?.macroDevice ?: return null
        return tag.takeIf { it in recordingDevices }
    }

    /** Maps an Android key code to the W3C key name the macro player replays. */
    private fun macroKeyName(keycode: String): String? = when (keycode.trim().uppercase()) {
        "KEYCODE_BACK" -> "GoBack"
        "KEYCODE_HOME" -> "GoHome"
        "KEYCODE_APP_SWITCH" -> "AppSwitch"
        "KEYCODE_POWER" -> "Power"
        "KEYCODE_ENTER" -> "Enter"
        "KEYCODE_TAB" -> "Tab"
        "KEYCODE_VOLUME_UP" -> "AudioVolumeUp"
        "KEYCODE_VOLUME_DOWN" -> "AudioVolumeDown"
        else -> null
    }

    /** Resolves a macro playback target: "all" for every running instance, otherwise one device. */
    private fun macroTargets(device: String): List<String>? {
        if (device.trim().equals("all", ignoreCase = true)) {
            return _state.value.instances.filter { it.status == InstanceStatus.RUNNING }.map { it.id }
        }
        val target = resolveDevice(device) ?: return null
        return listOf(target.id)
    }

    /** Turns a uiautomator dump into compact text: class, bounds, id and visible text/description. */
    private fun compactUi(xml: String): String {
        val doc = runCatching {
            javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(java.io.ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        }.getOrNull() ?: return xml
        val out = StringBuilder()
        fun walk(node: org.w3c.dom.Node) {
            if (node.nodeType == org.w3c.dom.Node.ELEMENT_NODE && node.nodeName == "node") {
                val el = node as org.w3c.dom.Element
                val text = el.getAttribute("text").trim()
                val desc = el.getAttribute("content-desc").trim()
                val id = el.getAttribute("resource-id").trim()
                val bounds = el.getAttribute("bounds")
                val clickable = el.getAttribute("clickable") == "true"
                if (text.isNotEmpty() || desc.isNotEmpty() || id.isNotEmpty() || clickable) {
                    out.append(el.getAttribute("class").substringAfterLast('.')).append(' ').append(bounds)
                    if (id.isNotEmpty()) out.append(" id=").append(id)
                    if (text.isNotEmpty()) out.append(" text=\"").append(text).append('\"')
                    if (desc.isNotEmpty()) out.append(" desc=\"").append(desc).append('\"')
                    out.append('\n')
                }
            }
            val children = node.childNodes
            for (i in 0 until children.length) walk(children.item(i))
        }
        walk(doc.documentElement)
        return out.toString()
    }

    /** Resolves a tool's [device] argument by index (1-based), id, serial or name. */
    private fun resolveDevice(device: String): Instance? {
        val instances = _state.value.instances
        if (instances.isEmpty()) return null
        instances.firstOrNull { it.id == device }?.let { return it }
        instances.firstOrNull { it.serial == device }?.let { return it }
        instances.firstOrNull { it.name.equals(device, ignoreCase = true) }?.let { return it }
        device.toIntOrNull()?.let { idx -> if (idx in 1..instances.size) return instances[idx - 1] }
        return null
    }

    private suspend fun deviceCommand(device: String, op: suspend (String, Adb) -> String): String {
        val target = resolveDevice(device) ?: return "No device matches \"$device\"."
        val serial = target.serial
            ?: return "${target.name} is ${target.status.name.lowercase()}; start it before controlling it."
        val adb = this.adb ?: return "adb is not available."
        return runCatching { op(serial, adb) }.getOrElse { "Error: ${it.message}" }
    }

    // ---------------------------------------------------------------- live control

    /**
     * Returns a gRPC connection to a running AVD, creating it on first use. Returns null if the
     * emulator was not started by EmuFleet (no gRPC token) or is not ready yet.
     */
    suspend fun connection(id: String): EmulatorConnection? = connectionLock.withLock {
        val instance = instance(id)?.takeIf { it.status == InstanceStatus.RUNNING } ?: return null
        if (instance.backend != EmulatorBackend.AVD) return null
        val serial = instance.serial ?: return null
        connections[serial]?.let { return it }
        val port = serial.removePrefix("emulator-").toIntOrNull() ?: return null
        val endpoint = EmulatorDiscovery.find(port)?.takeIf { it.token != null } ?: return null
        EmulatorConnection(endpoint).also { connections[serial] = it }
    }

    /** The transport of a running instance, created on first use. */
    private suspend fun transportFor(id: String): EmulatorTransport? =
        when (instance(id)?.backend ?: _state.value.backend) {
            EmulatorBackend.AVD -> connection(id)
            EmulatorBackend.BLUESTACKS -> blueStacksTransport(id)
            EmulatorBackend.ENGINE -> engineTransport(id)
            EmulatorBackend.PHYSICAL -> physicalTransport(id)
        }

    /** The screen transport of an engine instance, created once and dropped when it stops. */
    private fun engineTransport(id: String): ScreencapTransport? {
        val instance = instance(id) ?: return null
        if (instance.backend != EmulatorBackend.ENGINE) return null
        val adb = adb ?: return null
        val serial = instance.serial ?: return null
        synchronized(engineTransports) {
            engineTransports[id]?.let { return it }
            return ScreencapTransport(adb, serial).also { engineTransports[id] = it }
        }
    }

    /**
     * The screen transport of a phone or tablet. A real device streams its screen as H.264 (one
     * PNG per frame costs ~1 fps on a phone); [ScreenStreamTransport] falls back to the screencap
     * pipeline when the device refuses to encode.
     */
    private fun physicalTransport(id: String): EmulatorTransport? {
        val instance = instance(id) ?: return null
        if (!instance.isPhysical) return null
        val adb = adb ?: return null
        val serial = instance.serial ?: return null
        synchronized(physicalTransports) {
            physicalTransports[id]?.let { return it }
            return ScreenStreamTransport(adb, serial).also { physicalTransports[id] = it }
        }
    }

    private suspend fun targetFor(id: String): ConnectionTarget? {
        val inst = instance(id) ?: return null
        val avd = inst.avd
        val transport = transportFor(id) ?: return null
        val serial = inst.serial
        val adb = this.adb
        val launch: (suspend (String) -> Unit)? = if (serial != null && adb != null) {
            { pkg -> adb.launchApp(serial, pkg) }
        } else null
        val shell: (suspend (String) -> Unit)? = if (serial != null && adb != null) {
            { cmd -> adb.shell(serial, cmd, timeout = 30) }
        } else null
        return ConnectionTarget(transport, avd.width.takeIf { it > 0 } ?: 1080, avd.height.takeIf { it > 0 } ?: 1920, launch, shell)
    }

    /**
     * Opens a live session (screen + input) for the player screen. The caller must close it.
     * With [quiet], a failure is not logged (used while retrying).
     */
    suspend fun openSession(id: String, quiet: Boolean = false): InstanceSession? {
        val instance = instance(id) ?: return null
        val transport = transportFor(id)
        if (transport == null) {
            if (!quiet) {
                log(
                    LogLevel.WARNING,
                    when (instance.backend) {
                        EmulatorBackend.AVD -> "Cannot reach the screen of ${instance.name}. If it was started outside EmuFleet, restart it from here."
                        EmulatorBackend.BLUESTACKS -> "Cannot find the window of ${instance.name}. Start it from EmuFleet and try again."
                        EmulatorBackend.ENGINE -> "Cannot reach the screen of ${instance.name}. Start it from EmuFleet and try again."
                        EmulatorBackend.PHYSICAL -> "Cannot reach ${instance.name}. Check that the cable is connected and that " +
                            "USB debugging is allowed on the device."
                    },
                )
            }
            return null
        }
        // A phone usually arrives with the screen off; the player would mirror nothing but black.
        if (instance.isPhysical) instance.serial?.let { serial ->
            adb?.let { client -> runCatching { client.keyEvent(serial, "KEYCODE_WAKEUP") } }
        }
        return InstanceSession(instance, transport, displayStateFor(instance), keymaps).also { it.start() }
    }

    /** Reads the app in front, so game controls follow the right keymap. */
    private fun displayStateFor(instance: Instance): (suspend () -> DisplayState?)? {
        val serial = instance.serial ?: return null
        val adb = adb ?: return null
        return when (instance.backend) {
            EmulatorBackend.AVD -> ({ adb.displayState(serial) })
            // The BlueStacks surface never rotates, but reading the app in front still picks the keymap.
            EmulatorBackend.BLUESTACKS -> ({ adb.displayState(serial) ?: DisplayState(0, adb.foregroundPackage(serial)) })
            // The engine has no surface of its own; the guest reports both rotation and focus.
            EmulatorBackend.ENGINE -> ({ adb.displayState(serial) ?: DisplayState(0, adb.foregroundPackage(serial)) })
            // A phone reports its rotation and the app in front the same way.
            EmulatorBackend.PHYSICAL -> ({ adb.displayState(serial) ?: DisplayState(0, adb.foregroundPackage(serial)) })
        }
    }

    private fun closeConnectionsExcept(liveSerials: Set<String>) {
        connections.keys.filter { it !in liveSerials }.forEach { serial ->
            connections.remove(serial)?.let { runCatching { it.close() } }
        }
    }

    // ---------------------------------------------------------------- BlueStacks windows

    /** The window of a running instance, found once and reused while it stays alive. */
    private fun windowFor(pid: Long): BlueStacksWindow? = synchronized(blueStacksResources) {
        blueStacksWindows[pid]?.takeIf { it.isAlive() }?.let { return@synchronized it }
        BlueStacksWindow.find(pid)?.also { blueStacksWindows[pid] = it }
    }

    private fun blueStacksTransport(id: String): BlueStacksTransport? {
        val instance = instance(id) ?: return null
        synchronized(blueStacksResources) {
            blueStacksTransports[id]?.let { return it }
            val install = blueStacks ?: return null
            val target = matchWindows(install.instances(), BlueStacksWindow.instanceWindows())[id] ?: return null
            val window = windowFor(target.pid) ?: return null
            return BlueStacksTransport(
                window = window,
                adb = adb,
                serial = instance.serial,
                // The controller owns the windows and releases them when the instance stops.
                ownsWindow = false,
            ).also { blueStacksTransports[id] = it }
        }
    }

    /** Releases the windows of instances that stopped, and every resource of [liveInstances] left. */
    private fun releaseBlueStacks(liveInstances: Set<String> = emptySet(), liveProcesses: Set<Long> = emptySet()) {
        synchronized(blueStacksResources) {
            blueStacksTransports.keys.filter { it !in liveInstances }.forEach { id ->
                blueStacksTransports.remove(id)?.let { runCatching { it.close() } }
            }
            blueStacksWindows.keys.filter { it !in liveProcesses }.forEach { pid ->
                blueStacksWindows.remove(pid)?.let { runCatching { it.close() } }
            }
            if (liveInstances.isEmpty()) connectedSerials.clear()
        }
    }

    private fun releaseBlueStacksInstance(id: String) {
        val serial = instance(id)?.serial
        synchronized(blueStacksResources) {
            blueStacksTransports.remove(id)?.let { runCatching { it.close() } }
            if (serial != null) connectedSerials.remove(serial)
        }
    }

    // ---------------------------------------------------------------- instance management

    /** Android system images installed in the SDK, newest first. */
    fun systemImages(): List<SystemImage> = sdk?.let { SystemImages.installed(it.root) }.orEmpty()

    fun createInstance(templateId: String, name: String, hardware: HardwareProfile, image: SystemImage? = null) {
        if (_state.value.backend == EmulatorBackend.BLUESTACKS) {
            return log(LogLevel.WARNING, "Create BlueStacks instances in its Multi-instance Manager; EmuFleet lists them automatically.")
        }
        if (_state.value.backend == EmulatorBackend.ENGINE) {
            val store = engineStore ?: return log(LogLevel.ERROR, "EmuFleet Engine is not configured")
            val screen = hardware.screen
            scope.launch(Dispatchers.IO) {
                runCatching {
                    store.create(
                        name = name,
                        ramMb = hardware.ramMb,
                        cores = hardware.cores,
                        width = screen?.width ?: DEFAULT_WIDTH,
                        height = screen?.height ?: DEFAULT_HEIGHT,
                        density = screen?.density ?: DEFAULT_DENSITY,
                        storageGb = hardware.storageGb ?: DEFAULT_STORAGE_GB,
                    )
                }.onSuccess { log(LogLevel.SUCCESS, "Created instance ${it.name}") }
                    .onFailure { log(LogLevel.ERROR, "Could not create instance: ${it.message}") }
                refresh()
            }
            return
        }
        scope.launch(Dispatchers.IO) {
            val template = avdRepository.find(templateId) ?: return@launch log(LogLevel.ERROR, "Template not found")
            runCatching { avdRepository.clone(template, name, hardware, image) }
                .onSuccess { log(LogLevel.SUCCESS, "Created instance ${it.displayName}") }
                .onFailure { log(LogLevel.ERROR, "Could not create instance: ${it.message}") }
            refresh()
        }
    }

    fun editInstance(id: String, name: String, hardware: HardwareProfile) {
        if (_state.value.backend == EmulatorBackend.BLUESTACKS) {
            return log(LogLevel.WARNING, "BlueStacks instances are configured in BlueStacks' own settings.")
        }
        if (_state.value.backend == EmulatorBackend.ENGINE) {
            val store = engineStore ?: return log(LogLevel.ERROR, "EmuFleet Engine is not configured")
            if (id in engineReady) return log(LogLevel.WARNING, "Stop ${instance(id)?.name ?: id} before changing its hardware")
            scope.launch(Dispatchers.IO) {
                val spec = store.find(id) ?: return@launch
                val screen = hardware.screen
                val updated = spec.copy(
                    name = name.trim().ifBlank { spec.name },
                    ramMb = hardware.ramMb,
                    cores = hardware.cores,
                    width = screen?.width ?: spec.width,
                    height = screen?.height ?: spec.height,
                    density = screen?.density ?: spec.density,
                    storageGb = hardware.storageGb ?: spec.storageGb,
                )
                runCatching { store.save(updated) }
                    .onSuccess { log(LogLevel.SUCCESS, "Updated ${updated.name}. Restart it to apply hardware changes.") }
                    .onFailure { log(LogLevel.ERROR, "Could not update ${spec.name}: ${it.message}") }
                refresh()
            }
            return
        }
        scope.launch(Dispatchers.IO) {
            val avd = avdRepository.find(id) ?: return@launch
            runCatching { avdRepository.updateHardware(avd, hardware, name) }
                .onSuccess { log(LogLevel.SUCCESS, "Updated ${it.displayName}. Restart it to apply hardware changes.") }
                .onFailure { log(LogLevel.ERROR, "Could not update ${avd.displayName}: ${it.message}") }
            refresh()
        }
    }

    fun deleteInstance(id: String) {
        if (_state.value.backend == EmulatorBackend.BLUESTACKS) {
            return log(LogLevel.WARNING, "Delete BlueStacks instances in its Multi-instance Manager.")
        }
        if (_state.value.backend == EmulatorBackend.ENGINE) {
            val store = engineStore ?: return log(LogLevel.ERROR, "EmuFleet Engine is not configured")
            scope.launch(Dispatchers.IO) {
                val instance = instance(id) ?: return@launch
                if (instance.status.isActive) return@launch log(LogLevel.WARNING, "Stop ${instance.name} before deleting it")
                if (id in engines) return@launch log(LogLevel.WARNING, "Stop ${instance.name} before deleting it")
                runCatching { store.delete(id) }
                    .onSuccess { log(LogLevel.SUCCESS, "Deleted ${instance.name}") }
                    .onFailure { log(LogLevel.ERROR, "Could not delete ${instance.name}: ${it.message}") }
                refresh()
            }
            return
        }
        scope.launch(Dispatchers.IO) {
            val instance = instance(id) ?: return@launch
            if (instance.status.isActive) return@launch log(LogLevel.WARNING, "Stop ${instance.name} before deleting it")
            runCatching { avdRepository.delete(instance.avd) }
                .onSuccess { log(LogLevel.SUCCESS, "Deleted ${instance.name}") }
                .onFailure { log(LogLevel.ERROR, "Could not delete ${instance.name}: ${it.message}") }
            refresh()
        }
    }

    fun templates(): List<Avd> {
        val engine = engine
        if (_state.value.backend == EmulatorBackend.ENGINE && engine != null) {
            // Every engine instance is an overlay of the same system image, so one template is enough.
            return listOf(EngineSpec(id = "engine", name = "Android 9 (x86_64)").toAvd(engine))
        }
        // Physical devices are real hardware; they cannot be cloned into a new virtual device.
        return _state.value.instances.filter { it.backend == EmulatorBackend.AVD }.map { it.avd }
    }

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

        /** How long `qemu-img` may take to create an instance overlay. */
        private const val OVERLAY_TIMEOUT_SECONDS = 60L
        /** How long the engine may take to reach a booted Android before it is reported as slow. */
        private const val BOOT_WAIT_MS = 180_000L
        /** How long a guest may take to power off before QEMU is ended. */
        private const val STOP_TIMEOUT_MS = 20_000L

        private const val DEFAULT_WIDTH = 720
        private const val DEFAULT_HEIGHT = 1280
        private const val DEFAULT_DENSITY = 320
        private const val DEFAULT_STORAGE_GB = 16
    }
}
