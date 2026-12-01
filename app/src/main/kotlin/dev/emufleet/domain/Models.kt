package dev.emufleet.domain

import dev.emufleet.core.avd.Avd
import dev.emufleet.core.emulator.EmulatorBackend
import dev.emufleet.core.settings.AppSettings
import java.time.LocalTime

/** Lifecycle of one instance, as shown in the UI. */
enum class InstanceStatus {
    /** Not running. */
    STOPPED,
    /** Emulator process started, not visible to adb yet. */
    STARTING,
    /** Visible to adb, Android still booting. */
    BOOTING,
    /** Android finished booting and is ready to use. */
    RUNNING,
    /** Shutdown requested. */
    STOPPING;

    val isActive: Boolean get() = this != STOPPED
}

/** An AVD plus its live state. */
data class Instance(
    val avd: Avd,
    val status: InstanceStatus = InstanceStatus.STOPPED,
    /** adb serial, e.g. `emulator-5554`, once the emulator is up. */
    val serial: String? = null,
    val backend: EmulatorBackend = EmulatorBackend.AVD,
) {
    val id: String get() = avd.id
    val name: String get() = avd.displayName

    /**
     * BlueStacks instances and physical devices cannot be edited, wiped or deleted from EmuFleet:
     * the first belong to BlueStacks, the second are real hardware.
     */
    val managedByEmuFleet: Boolean
        get() = backend == EmulatorBackend.AVD || backend == EmulatorBackend.ENGINE

    /** True for a phone or tablet that adb reports — real hardware, not a virtual device. */
    val isPhysical: Boolean get() = backend == EmulatorBackend.PHYSICAL

    /**
     * Stable identity used to tag macro events with the device they were recorded on. The adb
     * serial identifies real hardware across reconnects; the AVD id is the fallback.
     */
    val macroDevice: String get() = serial ?: id
}

enum class LogLevel { INFO, SUCCESS, WARNING, ERROR }

data class LogEntry(val time: LocalTime, val level: LogLevel, val message: String)

/** Everything the UI needs to render, in one immutable snapshot. */
data class FleetState(
    val sdkFound: Boolean = false,
    val sdkPath: String? = null,
    val instances: List<Instance> = emptyList(),
    val settings: AppSettings = AppSettings(),
    /** Backend currently selected in the settings. */
    val backend: EmulatorBackend = EmulatorBackend.AVD,
    /** True when the selected backend is installed and usable on this machine. */
    val backendReady: Boolean = false,
    /** Instances with an operation in progress (install, launch...). */
    val busy: Set<String> = emptySet(),
    val logs: List<LogEntry> = emptyList(),
) {
    val runningCount: Int get() = instances.count { it.status == InstanceStatus.RUNNING }
    val activeCount: Int get() = instances.count { it.status.isActive }
}
