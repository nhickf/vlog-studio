package studio.vlog.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import studio.vlog.model.ProjectStore
import studio.vlog.model.SettingsStore
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Self-update from GitHub Releases. CI publishes a release (v1.0.<build>) with the MSI on every push to main.
 * For a private repo a read-only token (fine-grained, "Contents: read" on nhickf/vlog-studio) is needed.
 */
object Updater {
    const val REPO = "nhickf/vlog-studio"

    /** jpackage sets this for installed builds; running from Gradle shows "dev". */
    val currentVersion: String = System.getProperty("jpackage.app-version") ?: "dev"

    data class Release(val version: String, val notes: String, val assetName: String, val apiUrl: String, val publicUrl: String, val size: Long)

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
        .followRedirects(HttpClient.Redirect.NEVER).build()

    private fun req(url: String, token: String, accept: String = "application/vnd.github+json") =
        HttpRequest.newBuilder(URI(url)).timeout(Duration.ofMinutes(10)).header("Accept", accept)
            .header("X-GitHub-Api-Version", "2022-11-28").header("User-Agent", "VlogStudio/$currentVersion")
            .apply { if (token.isNotBlank()) header("Authorization", "Bearer ${token.trim()}") }

    /** Newest release, or null when there is none. Throws with a readable message on auth problems. */
    suspend fun latest(token: String): Release? = withContext(Dispatchers.IO) {
        val res = http.send(req("https://api.github.com/repos/$REPO/releases/latest", token).GET().build(), HttpResponse.BodyHandlers.ofString())
        when (res.statusCode()) {
            200 -> Unit
            404 -> if (token.isBlank()) error("Can't see updates: the repo is private. Add a GitHub token in Settings → Updates.")
                   else return@withContext null
            401, 403 -> error("GitHub refused the token (${res.statusCode()}). Check it has Contents: read on $REPO.")
            else -> error("GitHub error ${res.statusCode()}")
        }
        val o = ProjectStore.json.parseToJsonElement(res.body()).jsonObject
        val asset = o["assets"]?.jsonArray?.map { it.jsonObject }?.firstOrNull { it["name"]?.jsonPrimitive?.content?.endsWith(".msi") == true }
            ?: return@withContext null
        Release(
            version = o["tag_name"]!!.jsonPrimitive.content.removePrefix("v"),
            notes = o["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            assetName = asset["name"]!!.jsonPrimitive.content,
            apiUrl = asset["url"]!!.jsonPrimitive.content,
            publicUrl = asset["browser_download_url"]!!.jsonPrimitive.content,
            size = asset["size"]?.jsonPrimitive?.longOrNull ?: 0L,
        )
    }

    fun isNewer(candidate: String, current: String = currentVersion): Boolean {
        if (current == "dev") return false
        val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Downloads the MSI to the cache folder. GitHub answers with a redirect to storage; the token must not follow it. */
    suspend fun download(r: Release, token: String, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val out = File(SettingsStore.cacheDir, r.assetName)
        if (out.exists() && out.length() == r.size) return@withContext out
        var url = if (token.isNotBlank()) r.apiUrl else r.publicUrl
        var useToken = token.isNotBlank()
        repeat(5) {
            val res = http.send(req(url, if (useToken) token else "", "application/octet-stream").GET().build(), HttpResponse.BodyHandlers.ofInputStream())
            when (res.statusCode()) {
                in 300..399 -> {
                    url = res.headers().firstValue("location").orElseThrow { IllegalStateException("Redirect without location") }
                    useToken = false; res.body().close()
                }
                200 -> {
                    val tmp = File(out.parentFile, out.name + ".part")
                    res.body().use { input -> tmp.outputStream().use { o ->
                        val buf = ByteArray(1 shl 16); var done = 0L
                        while (true) { val n = input.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n
                            if (r.size > 0) onProgress((done.toDouble() / r.size).toFloat()) }
                    } }
                    out.delete(); tmp.renameTo(out); return@withContext out
                }
                else -> { res.body().close(); error("Download failed (${res.statusCode()})") }
            }
        }
        error("Too many redirects")
    }

    /**
     * Runs the MSI after this app exits (it can't replace files that are in use), then starts the new version.
     * The MSI is per-user and shares one upgrade code, so it upgrades in place; projects and settings are kept.
     */
    fun installAndRestart(msi: File) {
        val exe = ProcessHandle.current().info().command().orElse("")
        val pid = ProcessHandle.current().pid()
        val script = File(SettingsStore.cacheDir, "update.cmd")
        script.writeText(buildString {
            appendLine("@echo off")
            appendLine(":wait")
            appendLine("tasklist /FI \"PID eq $pid\" 2>NUL | find \"$pid\" >NUL && (timeout /t 1 /nobreak >NUL & goto wait)")
            appendLine("msiexec /i \"${msi.path}\" /passive /norestart")
            if (exe.endsWith(".exe", true) && !exe.endsWith("java.exe", true) && !exe.endsWith("javaw.exe", true))
                appendLine("start \"\" \"$exe\"")
        })
        ProcessBuilder("cmd", "/c", "start", "\"Vlog Studio update\"", "/min", script.path).start()
        kotlin.system.exitProcess(0)
    }
}
