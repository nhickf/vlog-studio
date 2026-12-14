package studio.vlog.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import studio.vlog.model.SettingsStore
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * A private Python for the AI voice (Kokoro) and captions (faster-whisper):
 * finds or installs Python 3 (winget), makes a venv under ~/.vlogstudio/py, installs packages once.
 */
object PythonEnv {
    val home: File get() = File(SettingsStore.cacheDir.parentFile, "py")
    private val venv get() = File(home, "venv")
    val python: File get() = if (Ffmpeg.isWindows) File(venv, "Scripts/python.exe") else File(venv, "bin/python")
    private val marker get() = File(home, "installed.txt")

    fun ready(packages: List<String>): Boolean =
        python.exists() && marker.takeIf { it.exists() }?.readLines()?.toSet()?.containsAll(packages) == true

    private fun versionOf(vararg cmd: String): String? = runCatching {
        val p = ProcessBuilder(*cmd, "--version").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim(); p.waitFor()
        out.takeIf { p.exitValue() == 0 && it.startsWith("Python 3") }
    }.getOrNull()

    /** A base interpreter command, e.g. ["py","-3"] or ["C:\...\python.exe"]. */
    fun findBase(): List<String>? {
        if (Ffmpeg.isWindows) {
            versionOf("py", "-3")?.let { return listOf("py", "-3") }
            val local = System.getenv("LOCALAPPDATA")?.let { File(it, "Programs/Python") }
            local?.listFiles { f -> f.name.startsWith("Python3") }?.sortedByDescending { it.name }?.forEach { d ->
                File(d, "python.exe").takeIf { it.exists() }?.let { return listOf(it.path) }
            }
            versionOf("python")?.let { return listOf("python") }   // may be the Store stub: versionOf rejects that
        } else {
            versionOf("python3")?.let { return listOf("python3") }
        }
        return null
    }

    /** Makes sure Python + [packages] are installed. Reports lines through [log]. */
    suspend fun ensure(packages: List<String>, log: (String) -> Unit, step: (String) -> Unit) = withContext(Dispatchers.IO) {
        if (ready(packages)) return@withContext
        home.mkdirs()
        var base = findBase()
        if (base == null && Ffmpeg.isWindows) {
            step("Installing Python (one time)…")
            exec(listOf("winget", "install", "-e", "--id", "Python.Python.3.12", "--scope", "user",
                "--accept-source-agreements", "--accept-package-agreements"), null, log)
            base = findBase()
        }
        base ?: error("Python 3 was not found and could not be installed. Install Python 3.12 from python.org and try again.")
        if (!python.exists()) { step("Creating the Python environment…"); exec(base + listOf("-m", "venv", venv.path), null, log) }
        step("Installing AI voice / caption packages (one time, a few minutes)…")
        exec(listOf(python.path, "-m", "pip", "install", "--upgrade", "pip"), null, log)
        exec(listOf(python.path, "-m", "pip", "install") + packages, null, log)
        marker.writeText((marker.takeIf { it.exists() }?.readLines().orEmpty() + packages).distinct().joinToString("\n"))
    }

    /** Runs a command, streaming its output lines; throws with the last lines on failure. */
    suspend fun exec(cmd: List<String>, cwd: File?, onLine: (String) -> Unit, extraPath: File? = null): String = withContext(Dispatchers.IO) {
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        cwd?.let { pb.directory(it) }
        pb.environment()["PYTHONUTF8"] = "1"
        pb.environment()["PYTHONIOENCODING"] = "utf-8"
        pb.environment()["PYTHONUNBUFFERED"] = "1"
        extraPath?.let { dir ->
            val key = pb.environment().keys.firstOrNull { it.equals("PATH", true) } ?: "PATH"
            pb.environment()[key] = dir.path + File.pathSeparator + (pb.environment()[key] ?: "")
        }
        val p = pb.start()
        val all = StringBuilder()
        try {
            p.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    if (!currentCoroutineContext().isActive) { p.destroyForcibly(); break }
                    all.appendLine(line); if (all.length > 60_000) all.delete(0, 30_000)
                    onLine(line)
                }
            }
            val code = p.waitFor()
            if (!currentCoroutineContext().isActive) throw kotlinx.coroutines.CancellationException("cancelled")
            if (code != 0) error(all.lines().filter { it.isNotBlank() }.takeLast(10).joinToString("\n").ifBlank { "exit $code" })
            all.toString()
        } finally { if (p.isAlive) p.destroyForcibly() }
    }

    /** Plain HTTPS download that follows GitHub's redirects. */
    suspend fun download(url: String, out: File, onProgress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
        if (out.exists() && out.length() > 0) return@withContext
        out.parentFile.mkdirs()
        val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).connectTimeout(Duration.ofSeconds(30)).build()
        val res = http.send(HttpRequest.newBuilder(URI(url)).timeout(Duration.ofMinutes(20)).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
        if (res.statusCode() != 200) error("Download failed (${res.statusCode()}): $url")
        val total = res.headers().firstValueAsLong("content-length").orElse(-1)
        val tmp = File(out.parentFile, out.name + ".part")
        res.body().use { input -> tmp.outputStream().use { o ->
            val buf = ByteArray(1 shl 16); var done = 0L
            while (true) { val n = input.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n; if (total > 0) onProgress(done.toFloat() / total) }
        } }
        tmp.renameTo(out)
    }

    /** Copies a resource folder listed in <dir>/files.txt (or single files) out of the app. */
    fun extractResources(dir: String, files: List<String>, target: File, overwrite: (String) -> Boolean = { true }) {
        for (f in files) {
            val out = File(target, f)
            if (out.exists() && !overwrite(f)) continue
            out.parentFile.mkdirs()
            val res = PythonEnv::class.java.getResourceAsStream("/$dir/$f") ?: error("Missing resource $dir/$f")
            res.use { input -> out.outputStream().use(input::copyTo) }
        }
    }

    fun resourceText(path: String): String =
        PythonEnv::class.java.getResourceAsStream(path)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: error("Missing resource $path")
}
