package dev.emufleet.core.engine

import dev.emufleet.core.avd.Avd
import java.io.File
import java.util.Properties

/** One engine instance: an overlay disk plus the hardware it is allowed to use. */
data class EngineSpec(
    val id: String,
    val name: String,
    val width: Int = 720,
    val height: Int = 1280,
    val density: Int = 320,
    val ramMb: Int = 3072,
    val cores: Int = 4,
    val storageGb: Int = 16,
) {
    /** The same device, in the shape the UI already understands. */
    fun toAvd(install: EngineInstall): Avd = Avd(
        id = id,
        displayName = name,
        directory = install.instances,
        target = "android-9.0",
        abi = "x86_64",
        ramMb = ramMb,
        cores = cores,
        width = width,
        height = height,
        density = density,
        storageGb = storageGb,
        sysDir = "engine",
        hasPlayStore = false,
    )
}

/**
 * Instances of the engine, kept as one `.properties` file per instance.
 *
 * The Android system itself is never copied: each instance is a qcow2 overlay on top of
 * `disks/base.qcow2`, so a new instance costs a few kilobytes until it writes something.
 */
class EngineInstanceStore(private val install: EngineInstall) {

    fun list(): List<EngineSpec> =
        install.instances.listFiles { f -> f.isFile && f.extension == "properties" }
            .orEmpty()
            .mapNotNull { load(it) }
            .sortedBy { it.name.lowercase() }

    fun find(id: String): EngineSpec? = load(File(install.instances, "$id.properties"))

    fun create(
        name: String,
        ramMb: Int,
        cores: Int,
        width: Int,
        height: Int,
        density: Int,
        storageGb: Int,
    ): EngineSpec {
        val spec = EngineSpec(
            id = uniqueId(name),
            name = name.trim().ifBlank { "Instance" },
            width = width,
            height = height,
            density = density,
            ramMb = ramMb,
            cores = cores,
            storageGb = storageGb,
        )
        save(spec)
        return spec
    }

    fun save(spec: EngineSpec) {
        install.instances.mkdirs()
        val p = Properties().apply {
            setProperty("name", spec.name)
            setProperty("width", spec.width.toString())
            setProperty("height", spec.height.toString())
            setProperty("density", spec.density.toString())
            setProperty("ramMb", spec.ramMb.toString())
            setProperty("cores", spec.cores.toString())
            setProperty("storageGb", spec.storageGb.toString())
        }
        File(install.instances, "${spec.id}.properties").outputStream().use { p.store(it, "EmuFleet engine instance") }
    }

    /** Deletes the definition and everything the instance wrote. */
    fun delete(id: String) {
        File(install.instances, "$id.properties").delete()
        wipe(id)
    }

    /** Drops the overlay, returning the instance to the pristine system. */
    fun wipe(id: String) {
        install.overlay(id).delete()
    }

    private fun load(file: File?): EngineSpec? {
        if (file == null || !file.isFile) return null
        val p = Properties().apply { file.inputStream().use(::load) }
        val id = file.nameWithoutExtension
        return EngineSpec(
            id = id,
            name = p.getProperty("name") ?: id,
            width = p.getProperty("width")?.toIntOrNull() ?: 720,
            height = p.getProperty("height")?.toIntOrNull() ?: 1280,
            density = p.getProperty("density")?.toIntOrNull() ?: 320,
            ramMb = p.getProperty("ramMb")?.toIntOrNull() ?: 3072,
            cores = p.getProperty("cores")?.toIntOrNull() ?: 4,
            storageGb = p.getProperty("storageGb")?.toIntOrNull() ?: 16,
        )
    }

    /** `My Pixel 7` -> `my-pixel-7`, with a numeric suffix when the name is taken. */
    fun uniqueId(name: String): String {
        val taken = list().map { it.id }.toSet()
        val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "instance" }
        if (base !in taken) return base
        var n = 2
        while ("$base-$n" in taken) n++
        return "$base-$n"
    }
}
