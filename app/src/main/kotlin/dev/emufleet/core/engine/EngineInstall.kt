package dev.emufleet.core.engine

import dev.emufleet.core.settings.appDataDir
import java.io.File

private val WINDOWS = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

/**
 * The files of EmuFleet's own emulator engine: a plain QEMU build plus the Android-x86 image
 * EmuFleet ships in its own folder. Nothing here comes from BlueStacks or from an Android SDK,
 * so the engine works on a machine with neither installed.
 *
 * ```
 * engine/
 *   qemu/qemu-system-x86_64.exe
 *   qemu/qemu-img.exe
 *   boot/kernel
 *   boot/initrd.img
 *   disks/base.qcow2     the installed Android system every instance starts from
 *   disks/<id>.qcow2     one overlay disk per instance (only what the instance writes)
 *   instances/<id>.properties
 * ```
 */
class EngineInstall(val root: File) {

    val qemu: File = File(File(root, "qemu"), if (WINDOWS) "qemu-system-x86_64.exe" else "qemu-system-x86_64")
    val qemuImg: File = File(File(root, "qemu"), if (WINDOWS) "qemu-img.exe" else "qemu-img")
    val kernel: File = File(root, "boot/kernel")
    val initrd: File = File(root, "boot/initrd.img")
    val disks: File = File(root, "disks")
    val instances: File = File(root, "instances")

    /**
     * The installed Android system. The file was named after the release while the engine was
     * being built, so accept both names instead of failing on an existing install.
     */
    val baseImage: File
        get() = listOf(File(disks, "base.qcow2"), File(disks, "emufleet-system.qcow2"))
            .firstOrNull { it.isFile } ?: File(disks, "base.qcow2")

    /** adb shipped next to the engine, for machines without an Android SDK. */
    val adb: File?
        get() = listOf(
            File(root, if (WINDOWS) "adb.exe" else "adb"),
            File(root, "platform-tools/adb.exe"),
            File(root, "platform-tools/adb"),
        ).firstOrNull { it.isFile }

    val isReady: Boolean get() = problem() == null

    /** What is missing, or null when everything is in place. */
    fun problem(): String? = when {
        !qemu.isFile -> "QEMU not found at ${qemu.absolutePath}"
        !qemuImg.isFile -> "qemu-img not found at ${qemuImg.absolutePath}"
        !kernel.isFile -> "kernel not found at ${kernel.absolutePath}"
        !initrd.isFile -> "initrd not found at ${initrd.absolutePath}"
        !baseImage.isFile -> "Android image not found in ${disks.absolutePath}"
        else -> null
    }

    fun overlay(id: String): File = File(disks, "$id.qcow2")

    companion object {
        /** The default location, `%APPDATA%\EmuFleet\engine`, unless the settings point elsewhere. */
        fun locate(root: String = ""): EngineInstall =
            EngineInstall(if (root.isBlank()) File(appDataDir(), "engine") else File(root))
    }
}
