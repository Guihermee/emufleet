package dev.emufleet.core.vccode

import dev.emufleet.core.settings.appDataDir
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/** Reusable automation "skills": markdown playbooks the assistant follows and can edit. */
class SkillStore(private val dir: File = File(appDataDir(), "skills")) {

    init {
        seedDefaults()
    }

    val directory: File get() = dir

    /** Skill names (file names without `.md`), sorted. */
    fun list(): List<String> =
        dir.listFiles { f -> f.extension == "md" }.orEmpty().map { it.nameWithoutExtension }.sorted()

    /** Content of one skill, or null when it does not exist. */
    fun read(name: String): String? {
        val file = fileFor(name)
        return if (file.isFile) file.readText() else null
    }

    /** Creates or overwrites a skill. */
    fun save(name: String, content: String) {
        dir.mkdirs()
        fileFor(name).writeText(content)
    }

    /** Deletes a skill. */
    fun delete(name: String) {
        fileFor(name).delete()
    }

    /** All skills concatenated, injected into the system prompt so the model follows them directly. */
    fun allText(): String {
        val names = list()
        if (names.isEmpty()) return ""
        return names.joinToString("\n\n") { name ->
            "# Skill: $name\n" + (read(name) ?: "").trimEnd()
        }
    }

    /** Sanitises a name into a safe file name (`.md` appended). */
    private fun fileFor(name: String): File {
        val safe = name.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "skill" }
        return File(dir, "$safe.md")
    }

    /** Writes the default automation playbook the first time, so the assistant starts fast. */
    private fun seedDefaults() {
        if (File(dir, "automation.md").isFile) return
        runCatching { save("automation", DEFAULT_AUTOMATION_SKILL) }
    }
}

/** Tool definitions and executor so the model can list, read and edit skills. */
object SkillTools {

    val specs: List<ToolSpec> = listOf(
        ToolSpec(
            "list_skills",
            "List the reusable automation skills by name. Skills are ADB/automation playbooks you should follow.",
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            },
        ),
        ToolSpec(
            "read_skill",
            "Read one skill's full instructions by name.",
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("name", buildJsonObject { put("type", "string"); put("description", "Skill name without the .md extension.") })
                })
                put("required", buildJsonArray { add(JsonPrimitive("name")) })
            },
        ),
        ToolSpec(
            "save_skill",
            "Create or update a reusable automation skill with markdown content.",
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("name", buildJsonObject { put("type", "string"); put("description", "Skill name; letters, digits, dashes and underscores. .md is appended.") })
                    put("content", buildJsonObject { put("type", "string"); put("description", "Markdown instructions for the skill.") })
                })
                put("required", buildJsonArray { add(JsonPrimitive("name")); add(JsonPrimitive("content")) })
            },
        ),
    )

    fun executor(store: SkillStore): ToolExecutor = object : ToolExecutor {
        override suspend fun execute(name: String, arguments: JsonObject): String = try {
            when (name) {
                "list_skills" -> store.list().let { if (it.isEmpty()) "No skills yet." else it.joinToString("\n") }
                "read_skill" -> {
                    val n = arguments.str("name")
                    store.read(n) ?: "No skill named \"$n\"."
                }
                "save_skill" -> {
                    val n = arguments.str("name")
                    store.save(n, arguments.str("content"))
                    "Saved skill \"$n\"."
                }
                else -> "Unknown tool: $name"
            }
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty()
}

private val DEFAULT_AUTOMATION_SKILL = """
# Automações de aparelhos (padrões ADB)

Use sempre o atalho mais direto via ADB; evite navegar pela interface e evite chamadas repetidas de `screen`.

## Fechar um app
`shell` com `command = "am force-stop <pacote>"` (não fique pressionando BACK).
Ex.: force-stop do WhatsApp = am force-stop com.whatsapp

## Abrir um app direto
`shell` com `command = "monkey -p <pacote> -c android.intent.category.LAUNCHER 1"`.

## Ligar
Use a tool `dial` com o número (ela já faz a chamada via intent).

## Atender uma chamada
Use `key_event` com `CALL` (KEYCODE_CALL) ou toque no botão "Atender" via `tap`.

## Encerrar uma chamada
Use `key_event` com `ENDCALL`.

## Ler a tela
Só chame `screen` quando precisar localizar um elemento. Fora isso, vá direto.

## Macro nos dois aparelhos ao mesmo tempo
start_macro_recording com device=all → emita as ações dos dois aparelhos na mesma resposta (rodam em paralelo) → stop_macro_recording.
""".trimIndent()
