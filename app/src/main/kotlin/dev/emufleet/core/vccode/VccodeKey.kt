package dev.emufleet.core.vccode

import dev.emufleet.core.settings.appDataDir
import java.io.File

/**
 * Resolves the VCCode API key without ever putting it in a log, commit or UI. Order:
 * 1. `VCCODE_API_KEY` environment variable (what the integration docs recommend).
 * 2. A gitignored `.env` file — first in the working directory, then in the app data dir.
 * 3. The Windows registry (User + Machine), so a freshly-set variable is seen without logging out.
 *
 * The key is only ever attached to outbound requests by [VccodeClient]; nothing here exposes it.
 */
object VccodeKey {
    const val ENV_KEY = "VCCODE_API_KEY"
    const val ENV_BASE = "VCCODE_BASE_URL"
    const val DEFAULT_BASE_URL = "https://vccode.ai/api/v1"

    fun resolve(
        env: Map<String, String> = System.getenv(),
        envFiles: List<File> = defaultEnvFiles(),
        registry: () -> Map<String, String> = ::readRegistryEnv,
    ): String? {
        env[ENV_KEY]?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        for (file in envFiles) {
            if (!file.isFile) continue
            file.readLines()
                .mapNotNull(::parseEnvLine)
                .firstOrNull { it.first == ENV_KEY }
                ?.let { (_, value) -> return value }
        }
        registry()[ENV_KEY]?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        return null
    }

    fun baseUrl(env: Map<String, String> = System.getenv()): String =
        env[ENV_BASE]?.takeIf { it.isNotBlank() }?.trim() ?: DEFAULT_BASE_URL

    /** `KEY=value` (with optional quotes and `#` comments). Returns null for blank/comment lines. */
    private fun parseEnvLine(line: String): Pair<String, String>? {
        val t = line.trim()
        if (t.isEmpty() || t.startsWith("#")) return null
        val i = t.indexOf('=')
        if (i <= 0) return null
        val value = t.substring(i + 1).trim().trim('"', '\'')
        if (value.isEmpty()) return null
        return t.substring(0, i).trim() to value
    }

    private fun defaultEnvFiles(): List<File> = listOf(
        File(".env"),
        File(appDataDir(), ".env"),
    )

    private fun readRegistryEnv(): Map<String, String> {
        if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) return emptyMap()
        val out = mutableMapOf<String, String>()
        // Machine first, then User so a per-user value wins.
        readRegValue("HKLM\\SYSTEM\\CurrentControlSet\\Control\\Session Manager\\Environment", ENV_KEY)?.let { out[ENV_KEY] = it }
        readRegValue("HKCU\\Environment", ENV_KEY)?.let { out[ENV_KEY] = it }
        return out
    }

    private fun readRegValue(hive: String, name: String): String? {
        val text = runCatching {
            ProcessBuilder("reg", "query", hive, "/v", name).redirectErrorStream(true).start().inputStream.bufferedReader().readText()
        }.getOrNull() ?: return null
        return text.lineSequence()
            .mapNotNull { line -> REG_VALUE.find(line)?.groupValues?.get(1)?.trim() }
            .firstOrNull()
    }

    private val REG_VALUE = Regex("""REG_(?:SZ|EXPAND_SZ)\s+(.+)$""")
}
