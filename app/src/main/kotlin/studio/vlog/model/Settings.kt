package studio.vlog.model

import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class AppSettings(
    val ffmpegPath: String = "",                 // empty = auto-detect
    val anthropicApiKey: String = "",
    val claudeModel: String = "claude-sonnet-5-5",
    val recentProjects: List<String> = emptyList(),
    val outputFolder: String = File(System.getProperty("user.home"), "Videos").path,
    val githubToken: String = "",              // read-only token while the repo is private
    val autoCheckUpdates: Boolean = true,
    val advancedMode: Boolean = false,         // false = guided step-by-step mode
    val facelessWorkspace: String = File(System.getProperty("user.home"), "Videos/My Daily Dose").path,
    val facelessOutput: String = File("G:/My Drive/YouTube Uploads (Claude)").takeIf { it.isDirectory }?.path
        ?: File(System.getProperty("user.home"), "Videos").path,
)

object SettingsStore {
    private val dir = File(System.getProperty("user.home"), ".vlogstudio").apply { mkdirs() }
    private val file = File(dir, "settings.json")

    fun load(): AppSettings = runCatching {
        ProjectStore.json.decodeFromString(AppSettings.serializer(), file.readText())
    }.getOrDefault(AppSettings())

    fun save(s: AppSettings) = file.writeText(ProjectStore.json.encodeToString(AppSettings.serializer(), s))

    val cacheDir: File get() = File(dir, "cache").apply { mkdirs() }
}
