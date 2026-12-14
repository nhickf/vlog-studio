package studio.vlog.engine

import kotlinx.serialization.json.*
import studio.vlog.model.ProjectStore
import studio.vlog.model.SettingsStore
import java.io.File
import java.time.LocalDate

/**
 * Runs the My Daily Dose pipeline (nhickf/faceless-pipeline, bundled in the app) on this PC.
 * Engine (scripts, fonts, AI voice model) lives in ~/.vlogstudio/faceless; the channel's own files
 * (topics.md, published.md, episodes/) live in a workspace folder the user picks.
 */
class Faceless(val workspace: File, private val ffmpegDir: File?) {
    val engine = File(SettingsStore.cacheDir.parentFile, "faceless")
    val episodesDir = File(workspace, "episodes")
    val topicsFile = File(workspace, "topics.md")
    val publishedFile = File(workspace, "published.md")

    companion object {
        val PACKAGES = listOf("kokoro-onnx==0.6.1", "onnxruntime", "soundfile", "numpy", "pillow", "imageio-ffmpeg")
        const val MODEL_URL = "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.1/kokoro-v1.0.int8.onnx"
        const val VOICES_URL = "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0/voices-v1.0.bin"
        private val channelFiles = setOf("topics.md", "published.md")
        fun bundledVersion() = PythonEnv.resourceText("/faceless/VERSION").trim()
        fun spec() = PythonEnv.resourceText("/faceless/SPEC.md")
        fun example() = PythonEnv.resourceText("/faceless/episodes/ep01-crowdstrike.json")
    }

    fun engineReady() = PythonEnv.ready(PACKAGES) && File(engine, "models/kokoro.onnx").length() > 0 &&
        File(engine, "models/voices.bin").length() > 0 && File(engine, "VERSION").takeIf { it.exists() }?.readText()?.trim() == bundledVersion()

    /** One-time: copies scripts, installs Python packages, downloads the voice model (~120 MB). */
    suspend fun setup(log: (String) -> Unit, step: (String, Float) -> Unit) {
        val files = PythonEnv.resourceText("/faceless/files.txt").lines().filter { it.isNotBlank() }
        step("Copying the engine…", 0.02f)
        PythonEnv.extractResources("faceless", files.filterNot { it in channelFiles || it.startsWith("episodes/") }, engine)
        initWorkspace()
        PythonEnv.ensure(PACKAGES, log) { step(it, 0.1f) }
        step("Downloading the AI voice (one time)…", 0.5f)
        PythonEnv.download(MODEL_URL, File(engine, "models/kokoro.onnx")) { step("Downloading the AI voice (one time)…", 0.5f + it * 0.35f) }
        PythonEnv.download(VOICES_URL, File(engine, "models/voices.bin")) { step("Downloading voices…", 0.85f + it * 0.1f) }
        step("Testing the engine…", 0.97f)
        PythonEnv.exec(listOf(PythonEnv.python.path, "-c",
            "import sys; sys.path.insert(0,'pipeline'); from kokoro_onnx import Kokoro; k=Kokoro('models/kokoro.onnx','models/voices.bin'); " +
                "assert k.has_timings, 'voice model has no timings'; import make; make.F('Black',40); print('engine ok', make.FFMPEG)"),
            engine, log, ffmpegDir)
    }

    fun initWorkspace() {
        episodesDir.mkdirs()
        PythonEnv.extractResources("faceless", listOf("topics.md", "published.md"), workspace) { false }
    }

    // ---------- backlog ----------

    data class Topic(val text: String, val state: Char, val line: Int)   // state: ' ' todo, 'x' done, '~' skipped

    fun topics(): List<Topic> = topicsFile.takeIf { it.exists() }?.readLines().orEmpty().mapIndexedNotNull { i, l ->
        Regex("""^- \[(.)\] (.+)$""").find(l.trim())?.let { Topic(it.groupValues[2], it.groupValues[1][0], i) }
    }

    fun addTopic(text: String) {
        initWorkspace(); topicsFile.appendText("\n- [ ] ${text.trim()}")
    }

    fun markTopic(t: Topic, state: Char, note: String = "") {
        val lines = topicsFile.readLines().toMutableList()
        if (t.line in lines.indices) lines[t.line] = "- [$state] ${t.text}" + (if (note.isNotBlank()) " ($note)" else "")
        topicsFile.writeText(lines.joinToString("\n") + "\n")
    }

    fun nextEpisodeNumber(): Int {
        val fromLog = publishedFile.takeIf { it.exists() }?.readLines().orEmpty()
            .mapNotNull { Regex("""^\|\s*(\d+)\s*\|""").find(it)?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull() ?: 0
        val fromFiles = episodesDir.listFiles().orEmpty().mapNotNull { Regex("""^ep(\d+)""").find(it.name)?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull() ?: 0
        return maxOf(fromLog, fromFiles) + 1
    }

    fun logPublished(n: Int, topic: String, file: File) {
        initWorkspace()
        publishedFile.appendText("| $n | $topic | ${LocalDate.now()} | - | saved: ${file.name} |\n")
    }

    // ---------- episodes ----------

    fun episodes(): List<File> = episodesDir.listFiles { f -> f.extension == "json" }.orEmpty().sortedByDescending { it.name }

    fun slugFor(n: Int, topic: String) = "ep%02d-".format(n) + topic.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(30)

    fun buildDir(ep: File) = File(engine, "build/${ep.nameWithoutExtension}")

    /** Runs make.py <cmd> <episode>; returns the full output. */
    suspend fun make(cmd: String, ep: File, onLine: (String) -> Unit): String =
        PythonEnv.exec(listOf(PythonEnv.python.path, "pipeline/make.py", cmd, ep.absolutePath), engine, onLine, ffmpegDir)

    /** "check" problems as a list (empty = ok). */
    suspend fun check(ep: File): List<String> {
        val out = runCatching { make("check", ep) {} }.fold({ it }, { it.message.orEmpty() })
        return out.lines().filter { it.startsWith("SPEC:") }.map { it.removePrefix("SPEC:").trim() } +
            (if (!out.contains("spec ok") && out.lines().none { it.startsWith("SPEC:") }) listOf(out.lines().lastOrNull { it.isNotBlank() } ?: "check failed") else emptyList())
    }

    /** Seconds of narration reported by "voice". */
    fun parseVoiceLength(out: String): Double? = Regex("""voice: ([\d.]+)s total""").find(out)?.groupValues?.get(1)?.toDoubleOrNull()

    fun finalFile(ep: File): File? {
        val o = ProjectStore.json.parseToJsonElement(ep.readText()).jsonObject
        val n = o["episode"]?.jsonPrimitive?.int ?: return null
        val topic = o["topic"]?.jsonPrimitive?.content ?: return null
        return File(engine, "out/My Daily Dose EP%02d $topic.mp4".format(n)).takeIf { it.exists() }
    }
}
