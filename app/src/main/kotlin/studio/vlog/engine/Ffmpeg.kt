package studio.vlog.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import studio.vlog.model.ProjectStore
import java.io.File
import java.io.OutputStream
import kotlin.concurrent.thread

class FfmpegException(msg: String) : Exception(msg)

/** Finds and runs ffmpeg/ffprobe. No shell is involved, so filter strings need no quoting. */
class Ffmpeg(configuredPath: String) {
    val ffmpeg: File = locate(configuredPath) ?: throw FfmpegException(
        "ffmpeg not found. Install it in Settings (uses winget) or set its path."
    )
    val ffprobe: File = File(ffmpeg.parentFile, if (isWindows) "ffprobe.exe" else "ffprobe")

    /**
     * Runs ffmpeg with progress. [totalSec] is the expected output length for the progress bar.
     * [feed] optionally writes raw input to stdin (used for masks).
     */
    suspend fun run(
        args: List<String>,
        totalSec: Double? = null,
        onProgress: (Float) -> Unit = {},
        onLog: (String) -> Unit = {},
        feed: ((OutputStream) -> Unit)? = null,
        cwd: File? = null,
    ) = withContext(Dispatchers.IO) {
        val cmd = listOf(ffmpeg.path, "-hide_banner", "-nostats", "-progress", "pipe:1", "-y") + args
        onLog("> ffmpeg " + args.joinToString(" ") { if (it.contains(' ')) "\"$it\"" else it }.take(600))
        val p = ProcessBuilder(cmd).apply { cwd?.let { directory(it) } }.start()
        val err = StringBuilder()
        val errThread = thread(isDaemon = true) {
            p.errorStream.bufferedReader().forEachLine { line ->
                synchronized(err) { err.appendLine(line); if (err.length > 20000) err.delete(0, 10000) }
                if (line.contains("rror")) onLog(line)
            }
        }
        val feedThread = feed?.let { f -> thread(isDaemon = true) { p.outputStream.use { runCatching { f(it) } } } }
            ?: run { p.outputStream.close(); null }
        try {
            p.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!currentCoroutineContext().isActive) { p.destroyForcibly(); break }
                    if (line.startsWith("out_time_us=") && totalSec != null && totalSec > 0) {
                        line.substringAfter('=').toLongOrNull()?.let { us ->
                            onProgress((us / 1e6 / totalSec).toFloat().coerceIn(0f, 1f))
                        }
                    }
                }
            }
            val code = p.waitFor()
            feedThread?.join(2000); errThread.join(2000)
            if (!currentCoroutineContext().isActive) throw kotlinx.coroutines.CancellationException("cancelled")
            if (code != 0) {
                val tail = synchronized(err) { err.toString().lines().filter { it.isNotBlank() }.takeLast(12).joinToString("\n") }
                throw FfmpegException("ffmpeg failed (exit $code):\n$tail")
            }
            onProgress(1f)
            synchronized(err) { err.toString() }
        } finally {
            if (p.isAlive) p.destroyForcibly()
        }
    }

    /** Runs ffmpeg and returns stderr (used for measurements such as loudnorm). */
    suspend fun measure(args: List<String>): String = withContext(Dispatchers.IO) {
        val p = ProcessBuilder(listOf(ffmpeg.path, "-hide_banner", "-nostats") + args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(); out
    }

    data class ProbeInfo(val duration: Double, val width: Int, val height: Int, val fps: Double, val hasAudio: Boolean)

    suspend fun probe(file: File): ProbeInfo = withContext(Dispatchers.IO) {
        val p = ProcessBuilder(
            ffprobe.path, "-v", "error", "-print_format", "json", "-show_streams", "-show_format", file.path
        ).start()
        val text = p.inputStream.bufferedReader().readText(); p.waitFor()
        val root = ProjectStore.json.parseToJsonElement(text).jsonObject
        val streams = root["streams"]?.jsonArray.orEmpty().map { it.jsonObject }
        val v = streams.firstOrNull { it["codec_type"]?.jsonPrimitive?.content == "video" }
            ?: throw FfmpegException("No video stream in ${file.name}")
        var w = v["width"]?.jsonPrimitive?.int ?: 0
        var h = v["height"]?.jsonPrimitive?.int ?: 0
        val rot = rotationOf(v)
        if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
        val fps = v["avg_frame_rate"]?.jsonPrimitive?.content?.let(::ratio)?.takeIf { it > 0 }
            ?: v["r_frame_rate"]?.jsonPrimitive?.content?.let(::ratio) ?: 30.0
        val dur = root["format"]?.jsonObject?.get("duration")?.jsonPrimitive?.content?.toDoubleOrNull()
            ?: v["duration"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0
        ProbeInfo(dur, w, h, fps, streams.any { it["codec_type"]?.jsonPrimitive?.content == "audio" })
    }

    private fun rotationOf(v: JsonObject): Int {
        val side = v["side_data_list"]?.jsonArray.orEmpty()
            .firstNotNullOfOrNull { it.jsonObject["rotation"]?.jsonPrimitive?.content?.toDoubleOrNull() }
        val tag = v["tags"]?.jsonObject?.get("rotate")?.jsonPrimitive?.content?.toDoubleOrNull()
        val r = (side ?: tag ?: 0.0).toInt()
        return ((r % 360) + 360) % 360
    }

    private fun ratio(s: String): Double {
        val (a, b) = s.split('/').let { it[0] to (it.getOrNull(1) ?: "1") }
        val d = b.toDoubleOrNull() ?: 1.0
        return if (d == 0.0) 0.0 else (a.toDoubleOrNull() ?: 0.0) / d
    }

    companion object {
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        private val exe = if (isWindows) "ffmpeg.exe" else "ffmpeg"

        fun locate(configured: String): File? {
            if (configured.isNotBlank()) File(configured).let { if (it.isFile) return it; File(it, exe).takeIf(File::isFile)?.let { f -> return f } }
            System.getenv("PATH").orEmpty().split(File.pathSeparator).forEach { dir ->
                File(dir, exe).takeIf { it.isFile }?.let { return it }
            }
            val local = System.getenv("LOCALAPPDATA") ?: return null
            File(local, "Microsoft/WinGet/Links/$exe").takeIf { it.isFile }?.let { return it }
            return File(local, "Microsoft/WinGet/Packages").takeIf { it.isDirectory }
                ?.walkTopDown()?.maxDepth(5)?.firstOrNull { it.name.equals(exe, true) }
        }

        /** Installs ffmpeg with winget (Windows only). Returns the log. */
        fun installWithWinget(): String {
            val p = ProcessBuilder(
                "winget", "install", "--id", "Gyan.FFmpeg", "-e",
                "--accept-source-agreements", "--accept-package-agreements"
            ).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText(); p.waitFor(); return out
        }

        /** Formats seconds for ffmpeg args with a dot decimal separator regardless of locale. */
        fun s(x: Double): String = String.format(java.util.Locale.ROOT, "%.3f", x)
    }
}
