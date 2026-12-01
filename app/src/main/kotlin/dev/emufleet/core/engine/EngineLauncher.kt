package dev.emufleet.core.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Host ports one instance needs: its serial console and the forwarded adb port. */
data class EnginePorts(val serial: Int, val adb: Int) {
    val serialName: String get() = "127.0.0.1:$adb"
}

/**
 * Turns an [EngineSpec] into a QEMU command line, and into the console script that makes the guest
 * reachable once it boots.
 *
 * Both halves are pure functions of the instance, so the tests can check them without QEMU.
 */
object EngineLauncher {

    /** adbd listens here inside the guest; the host forwards its own port to it. */
    const val GUEST_ADB_PORT = 5555

    /** The Android-x86 install inside `disks/base.qcow2`. */
    private const val ANDROID_DIR = "/android-9.0-r2"

    /**
     * Kernel parameters used instead of GRUB: the initrd mounts the Android folder on the disk and
     * the console goes to the serial port we own, which is how the engine configures the guest.
     */
    fun kernelArgs(): String =
        "root=/dev/ram0 SRC=$ANDROID_DIR androidboot.selinux=permissive buildvariant=userdebug " +
            "console=ttyS0,115200"

    fun command(install: EngineInstall, spec: EngineSpec, overlay: java.io.File, ports: EnginePorts): List<String> = buildList {
        add(install.qemu.absolutePath)
        addAll(listOf("-accel", "whpx", "-M", "pc", "-m", spec.ramMb.toString(), "-smp", spec.cores.toString()))
        // The disk is an overlay on the shared system image, so instances start identical and cheap.
        addAll(listOf("-drive", "file=${overlay.absolutePath},format=qcow2,if=none,id=hd0"))
        addAll(listOf("-device", "ide-hd,drive=hd0,bus=ide.0,unit=0"))
        addAll(listOf("-kernel", install.kernel.absolutePath))
        addAll(listOf("-initrd", install.initrd.absolutePath))
        // ProcessBuilder passes this as one argument, so the spaces need no quoting.
        addAll(listOf("-append", kernelArgs()))
        // The standard VGA device boots at 1024x768. virtio-vga would let the guest pick the
        // phone's own resolution, but Android-x86's SurfaceFlinger crashes on it, so the screen
        // the player shows is read from the guest instead of from the framebuffer.
        addAll(listOf("-vga", "std"))
        addAll(listOf("-netdev", "user,id=n0,hostfwd=tcp:127.0.0.1:${ports.adb}-:$GUEST_ADB_PORT"))
        addAll(listOf("-device", "virtio-net-pci,netdev=n0,id=nic0"))
        // The screen reaches EmuFleet through adb, so QEMU itself opens no window.
        addAll(listOf("-display", "none", "-no-reboot"))
        addAll(listOf("-serial", "tcp:127.0.0.1:${ports.serial},server,nowait"))
    }

    /** `qemu-img` line that creates [overlay] backed by [install]'s system image. */
    fun overlayCommand(install: EngineInstall, overlay: java.io.File): List<String> = listOf(
        install.qemuImg.absolutePath,
        "create",
        "-f", "qcow2",
        "-F", "qcow2",
        "-b", install.baseImage.absolutePath,
        overlay.absolutePath,
    )

    /**
     * Puts the network interface back under the name the Android framework tracks.
     *
     * Android-x86's `init.sh` renames the NIC to `wifi_eth` and adds a `virt_wifi` interface on top
     * of it, imitating a laptop's Wi-Fi card. Nothing ever associates with that fake network, so the
     * interface gets an address but the framework registers no network at all: `dumpsys
     * connectivity` keeps answering "Active default network: none" and every app that asks Android
     * whether it is online — the Play Store, Google sign-in — believes it is offline.
     *
     * `EthernetService` does know how to bring an interface up and run DHCP on it; it just only
     * accepts names matching `eth\d`. Renaming the interface back is all it takes for the guest to
     * get a real, registered network — QEMU's user-mode network answers the DHCP request.
     */
    fun networkSetup(): List<String> = listOf(
        "ip link set wlan0 down 2>/dev/null",
        "ip link set wifi_eth down",
        "ip link set wifi_eth name eth0",
        "ip link set eth0 up",
    )

    /** What the engine types into the guest once Android finished booting. */
    fun consoleSetup(spec: EngineSpec): List<String> = listOf(
        // adbd has to listen on TCP before anything can reach it through the forwarded port.
        "setprop service.adb.tcp.port $GUEST_ADB_PORT",
        // The phone-shaped screen the instance was created with.
        "wm size ${spec.width}x${spec.height}",
        "wm density ${spec.density}",
        // A wiped or first-boot instance should not stop at the setup wizard.
        "settings put global device_provisioned 1",
        "settings put secure user_setup_complete 1",
        // The image ships Google's setup wizard, which sits in front of the launcher and refuses to
        // let the user through with "Connect to Wi-Fi to continue" — every app then looks offline
        // even though the network works. Disabling it is what makes a fresh instance usable.
        "pm disable-user --user 0 com.google.android.setupwizard",
        "pm disable-user --user 0 com.google.android.gms.setup",
        "pm disable-user --user 0 com.google.android.partnersetup",
        "stop adbd",
        "start adbd",
    )

    /** Marker the guest echoes, so the engine knows the setup actually ran. */
    const val READY_MARKER = "EMUFLEET_READY"
}

/** Result of provisioning one instance over its console. */
data class BootstrapResult(val ok: Boolean, val detail: String)

/**
 * Drives the guest through the serial console QEMU exposes over TCP.
 *
 * The Android image has no guest agent, but its console is a root shell: what an emulator normally
 * does over a control channel happens here as a short script. It runs on every boot, so a fresh
 * overlay and a long-lived one are provisioned the same way.
 */
class EngineBootstrap(private val bootTimeoutMs: Long = 240_000) {

    suspend fun provision(serialPort: Int, spec: EngineSpec): BootstrapResult = withContext(Dispatchers.IO) {
        val socket = connect(serialPort)
            ?: return@withContext BootstrapResult(false, "the console port $serialPort never opened")
        try {
            socket.soTimeout = QUIET_MS
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val deadline = System.currentTimeMillis() + bootTimeoutMs

            if (!awaitConsole(input, deadline)) {
                return@withContext BootstrapResult(false, "the guest console did not answer in time")
            }
            if (!awaitBootCompleted(input, output, deadline)) {
                return@withContext BootstrapResult(false, "Android did not finish booting in time")
            }
            // The framework only looks at network interfaces while it starts, so the interface is
            // renamed and then Android is restarted — otherwise it boots already believing it is
            // offline and no later change convinces it (see networkSetup).
            EngineLauncher.networkSetup().forEach { line ->
                send(output, line)
                Thread.sleep(350)
            }
            send(output, "stop")
            Thread.sleep(3_000)
            send(output, "start")
            if (!awaitFramework(input, output)) {
                return@withContext BootstrapResult(false, "Android did not restart after the network setup")
            }
            EngineLauncher.consoleSetup(spec).forEach { line ->
                send(output, line)
                Thread.sleep(350)
            }
            // The console runs each line as it arrives and the slowest ones (`pm disable-user`)
            // take seconds, so the marker is asked for again and again instead of after a fixed
            // wait. A line equal to the marker is the answer; the console echo of the command
            // itself (`console:/ # echo EMUFLEET_READY`) is not, which a `contains` would miss.
            val echoed = StringBuilder()
            var configured = false
            val readyBy = System.currentTimeMillis() + 45_000
            while (System.currentTimeMillis() < readyBy) {
                Thread.sleep(2_000)
                send(output, "echo ${EngineLauncher.READY_MARKER}")
                echoed.append(readQuiet(input))
                if (markerAnswered(echoed.toString())) {
                    configured = true
                    break
                }
            }
            BootstrapResult(
                configured,
                if (configured) "configured" else "the guest stopped answering during setup",
            )
        } catch (e: Exception) {
            BootstrapResult(false, e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { socket.close() }
        }
    }

    /**
     * Waits for QEMU to open its console port. Every attempt uses a fresh [Socket]: Java leaves a
     * socket unusable after a refused connection, so retrying on the same one only ever fails with
     * "Socket closed".
     */
    private fun connect(port: Int): Socket? {
        val deadline = System.currentTimeMillis() + 15_000
        while (true) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
                return socket
            } catch (e: Exception) {
                runCatching { socket.close() }
                if (System.currentTimeMillis() > deadline) return null
                Thread.sleep(250)
            }
        }
    }

    private fun awaitConsole(input: InputStream, deadline: Long): Boolean {
        val seen = StringBuilder()
        while (System.currentTimeMillis() < deadline) {
            seen.append(readQuiet(input))
            if ("console:/" in seen) return true
        }
        return false
    }

    private fun awaitBootCompleted(input: InputStream, output: OutputStream, deadline: Long): Boolean {
        while (System.currentTimeMillis() < deadline) {
            send(output, "getprop sys.boot_completed")
            if (reportsBooted(readQuiet(input))) return true
            Thread.sleep(2_000)
        }
        return false
    }

    /**
     * Waits for Android to come back after `start`. `sys.boot_completed` is not cleared by a
     * framework restart, so what tells the framework is up again is the package manager answering.
     */
    private fun awaitFramework(input: InputStream, output: OutputStream): Boolean {
        val deadline = System.currentTimeMillis() + FRAMEWORK_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            send(output, "pm path android")
            if (reportsFramework(readQuiet(input))) return true
            Thread.sleep(2_000)
        }
        return false
    }

    private fun send(output: OutputStream, line: String) {
        output.write((line + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    /** Reads whatever the console produced, until it stays quiet for a moment. */
    private fun readQuiet(input: InputStream): String {
        val text = StringBuilder()
        val buffer = ByteArray(8192)
        while (true) {
            val n = try {
                input.read(buffer)
            } catch (_: SocketTimeoutException) {
                return text.toString()
            }
            if (n <= 0) return text.toString()
            text.append(String(buffer, 0, n, Charsets.US_ASCII))
        }
    }

    /** True when `pm path` answered, which only the framework can do. */
    private fun reportsFramework(text: String): Boolean =
        text.lineSequence().any { it.trim().startsWith("package:") }

    /** True when the console printed the marker on a line of its own. */
    private fun markerAnswered(text: String): Boolean =
        text.lineSequence().any { it.trim() == EngineLauncher.READY_MARKER }

    private fun reportsBooted(text: String): Boolean {
        val echoAt = text.lastIndexOf("getprop")
        val answer = if (echoAt >= 0) text.substring(echoAt) else text
        return answer.lineSequence().any { it.trim() == "1" }
    }

    private companion object {
        const val QUIET_MS = 500

        /** A framework restart takes well under a minute on this image. */
        const val FRAMEWORK_TIMEOUT_MS = 120_000L
    }
}
