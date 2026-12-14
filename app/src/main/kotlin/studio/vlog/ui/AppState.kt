package studio.vlog.ui

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import studio.vlog.ai.Claude
import studio.vlog.engine.*
import studio.vlog.model.*
import java.io.File
import java.util.UUID

enum class Screen(val title: String) {
    DASHBOARD("Home"), PROJECT("Footage"), CUT("Cut"), PRIVACY("Privacy"), MUSIC("Music"),
    EXPORT("Export"), SHORTS("Shorts"), PUBLISH("Publish"), SETTINGS("Settings")
}

enum class GMode { HOME, VLOG, SHORTS, FACELESS }

enum class JobStatus { RUNNING, DONE, FAILED, CANCELLED }

data class JobInfo(
    val id: String, val title: String, val step: String = "", val progress: Float = 0f,
    val status: JobStatus = JobStatus.RUNNING, val log: List<String> = emptyList(), val job: Job? = null,
)

class AppState {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = MutableStateFlow(SettingsStore.load())
    val project = MutableStateFlow<Project?>(null)
    val screen = MutableStateFlow(Screen.DASHBOARD)
    val jobs = MutableStateFlow<List<JobInfo>>(emptyList())
    val message = MutableStateFlow<String?>(null)
    /** Bumped when files on disk change so images reload. */
    val revision = MutableStateFlow(0)
    val gmode = MutableStateFlow(GMode.HOME)
    val update = MutableStateFlow<Updater.Release?>(null)
    val updateStatus = MutableStateFlow("")

    init { if (settings.value.autoCheckUpdates) checkForUpdates(silent = true) }

    fun checkForUpdates(silent: Boolean = false) {
        scope.launch {
            updateStatus.value = "Checking…"
            runCatching { Updater.latest(settings.value.githubToken) }
                .onSuccess { r ->
                    val newer = r != null && Updater.isNewer(r.version)
                    update.value = if (newer) r else null
                    updateStatus.value = when {
                        Updater.currentVersion == "dev" -> "Running from source (dev) - updates are for the installed app."
                        newer -> "Version ${r!!.version} is available."
                        else -> "You're up to date (${Updater.currentVersion})."
                    }
                }
                .onFailure { e -> updateStatus.value = e.message ?: "Update check failed"; if (!silent) message.value = updateStatus.value }
        }
    }

    fun installUpdate() = launchJob("Update Vlog Studio") {
        val r = update.value ?: return@launchJob
        step("Downloading ${r.version}…", 0f)
        val msi = Updater.download(r, settings.value.githubToken) { progress(it * 0.95f) }
        step("Installing - the app will close and reopen", 1f)
        if (jobs.value.any { it.status == JobStatus.RUNNING && it.title != "Update Vlog Studio" })
            error("Wait for running jobs to finish (or cancel them) before updating.")
        Updater.installAndRestart(msi)
    }

    fun ff() = Ffmpeg(settings.value.ffmpegPath)
    fun media(p: Project = project.value!!) = Media(ff(), File(p.folder))
    fun faces(p: Project = project.value!!) = FaceBlur(ff(), media(p), File(p.folder))

    fun saveSettings(s: AppSettings) { settings.value = s; SettingsStore.save(s) }

    fun updateProject(f: (Project) -> Project) {
        project.update { it?.let(f)?.also(ProjectStore::save) }
    }

    fun outputVlogFile(p: Project): File {
        val res = if (p.render.resolution >= 2160) "4K" else "${p.render.resolution}p"
        return File(settings.value.outputFolder, "${p.name} ($res).mp4")
    }

    // ---------- jobs ----------

    inner class Reporter(private val id: String) {
        fun step(text: String, progress: Float? = null) = edit { it.copy(step = text, progress = progress ?: it.progress) }
        fun progress(p: Float) = edit { it.copy(progress = p) }
        fun log(line: String) = edit { it.copy(log = (it.log + line).takeLast(300)) }
        private fun edit(f: (JobInfo) -> JobInfo) = jobs.update { list -> list.map { if (it.id == id) f(it) else it } }
    }

    fun launchJob(title: String, block: suspend Reporter.() -> Unit) {
        val id = UUID.randomUUID().toString()
        val r = Reporter(id)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                r.block()
                setStatus(id, JobStatus.DONE, 1f)
            } catch (e: CancellationException) {
                setStatus(id, JobStatus.CANCELLED); throw e
            } catch (e: Throwable) {
                r.log("ERROR: ${e.message}"); setStatus(id, JobStatus.FAILED)
                message.value = "$title failed: ${e.message?.lineSequence()?.firstOrNull()}"
            } finally { revision.update { it + 1 } }
        }
        jobs.update { (listOf(JobInfo(id, title, job = job)) + it).take(20) }
        job.start()
    }

    private fun setStatus(id: String, s: JobStatus, progress: Float? = null) =
        jobs.update { l -> l.map { if (it.id == id) it.copy(status = s, progress = progress ?: it.progress) else it } }

    fun cancel(id: String) { jobs.value.firstOrNull { it.id == id }?.job?.cancel() }

    // ---------- project ----------

    fun openFolder(folder: File, autoPrepare: Boolean = true) = launchJob("Open ${folder.name}") {
        val ff = ff()
        val existing = ProjectStore.load(folder)
        val videos = folder.listFiles { f -> f.isFile && f.extension.lowercase() in setOf("mp4", "mov", "mkv", "m4v") }
            .orEmpty().sortedBy { it.name }
        val known = existing?.clips?.associateBy { it.path }.orEmpty()
        val clips = videos.mapIndexed { i, f ->
            step("Reading ${f.name}", i.toFloat() / videos.size.coerceAtLeast(1))
            known[f.path] ?: ff.probe(f).let { info ->
                Clip("C${i + 1}", f.path, info.duration, info.width, info.height, info.fps, hasAudio = info.hasAudio)
            }
        }
        // keep ids stable for clips already in the project; number new ones after them
        val used = existing?.clips?.map { it.id }?.toMutableSet() ?: mutableSetOf()
        var n = (used.mapNotNull { it.removePrefix("C").toIntOrNull() }.maxOrNull() ?: 0)
        val fixed = clips.map { c -> if (known.containsKey(c.path)) c else c.copy(id = "C${++n}").also { used += it.id } }
        val p = (existing ?: Project(name = folder.name, folder = folder.path)).copy(clips = fixed)
        ProjectStore.save(p); project.value = p
        if (videos.isNotEmpty() && videos.all { it.nameWithoutExtension.endsWith("_540p") })
            message.value = "These look like small preview copies (540p). For full quality, open the folder with your original clips instead."
        saveSettings(settings.value.copy(recentProjects = (listOf(folder.path) + settings.value.recentProjects).distinct().take(8)))
        screen.value = Screen.DASHBOARD
        if (autoPrepare) doPrepareIfNeeded()
    }

    // Each step is a suspend function so the Dashboard's Auto-edit can chain them in one job.
    // [from]..[to] is the slice of the job's progress bar the step uses.

    private suspend fun Reporter.doPrepare(from: Float = 0f, to: Float = 1f) {
        val p = project.value ?: return
        val media = media(p)
        val n = p.clips.size.coerceAtLeast(1)
        fun at(x: Float) = from + (to - from) * x
        p.clips.forEachIndexed { i, c ->
            val base = i.toFloat() / n; val span = 1f / n
            step("Preview ${c.fileName}", at(base))
            media.makePreview(c, { progress(at(base + it * span * 0.85f)) }, this::log)
            step("Thumbnails ${c.fileName}")
            media.makeThumbs(c, 4, { progress(at(base + span * 0.85f + it * span * 0.15f)) }, this::log)
            revision.update { it + 1 }
        }
    }

    private suspend fun Reporter.doSuggest(brief: String, minutes: Double, from: Float = 0f, to: Float = 1f) {
        val p = project.value ?: return
        val s = settings.value
        step("Claude is looking at your clips…", from + (to - from) * 0.2f)
        val plan = Claude(s.anthropicApiKey, s.claudeModel).suggestCut(p, media(p), brief, minutes)
        val segs = Claude.toSegments(plan, p)
        require(segs.isNotEmpty()) { "Claude returned no shots. Try again or add shots by hand." }
        updateProject {
            it.copy(
                segments = segs,
                shorts = plan.shorts.mapIndexed { i, sh -> ShortClip("short${i + 1}", sh.start, sh.end, hook = sh.hook, caption = sh.why) },
                publish = it.publish.copy(
                    title = plan.title.ifBlank { it.publish.title },
                    description = if (plan.summary.isNotBlank()) Publish.description(it.copy(segments = segs), plan.summary) else it.publish.description,
                    tags = plan.tags.joinToString(", ").ifBlank { it.publish.tags },
                ),
            )
        }
        log("Cut: ${segs.size} shots, %.1f min".format(segs.sumOf { it.outDuration } / 60))
        step("Got ${segs.size} shots", to)
    }

    private suspend fun Reporter.doBlur(from: Float = 0f, to: Float = 1f) {
        val p = project.value ?: return
        val faces = faces(p)
        val segs = p.segments.filter { it.blur != BlurMode.NONE }
        fun at(x: Float) = from + (to - from) * x
        segs.forEachIndexed { i, seg ->
            val clip = p.clip(seg.clipId)
            val base = i.toFloat() / segs.size; val span = 1f / segs.size
            step("Faces in ${clip.id} ${Ffmpeg.s(seg.inSec)}-${Ffmpeg.s(seg.outSec)}s", at(base))
            val scan = faces.scan(clip, seg) { progress(at(base + it * span * 0.7f)) }
            step("Blur mask ${seg.id}")
            faces.writeMask(clip, seg, scan, { progress(at(base + span * 0.7f + it * span * 0.3f)) }, this::log)
        }
        revision.update { it + 1 }
    }

    private suspend fun Reporter.doRender(from: Float = 0f, to: Float = 1f) {
        val p = project.value ?: return
        val out = outputVlogFile(p)
        Renderer(ff(), faces(p), p, this::log).renderVlog(out) { s, pr -> step(s, from + (to - from) * pr) }
        updateProject { it.copy(lastRender = out.path) }
        message.value = "Saved: ${out.path}"
    }

    private suspend fun Reporter.doShorts(from: Float = 0f, to: Float = 1f) {
        val p = project.value ?: return
        val vlog = p.lastRender?.let(::File)?.takeIf { it.exists() } ?: error("Render the vlog first - Shorts are cut from it.")
        val dir = shortsFolder(p)
        val n = p.shorts.size.coerceAtLeast(1)
        p.shorts.forEachIndexed { i, sh ->
            step("Short ${i + 1}/${p.shorts.size}", from + (to - from) * i / n)
            Renderer(ff(), faces(p), p, this::log).renderShort(vlog, sh, File(dir, "${sh.id}.mp4")) {
                progress(from + (to - from) * (i + it) / n)
            }
        }
        message.value = "Shorts saved in ${dir.path}"
    }

    private suspend fun Reporter.doPrepareIfNeeded() {
        val p = project.value ?: return
        val m = runCatching { media(p) }.getOrNull() ?: return
        if (p.clips.any { !m.previewOf(it).exists() || m.thumbs(it).isEmpty() }) doPrepare()
    }

    fun previewsReady(p: Project): Boolean {
        val m = runCatching { media(p) }.getOrNull() ?: return false
        return p.clips.isNotEmpty() && p.clips.all { m.previewOf(it).exists() && m.thumbs(it).isNotEmpty() }
    }

    /** Claude cut for guided mode: stays on the current screen and calls [onDone] when finished. */
    fun suggestCutThen(brief: String, minutes: Double, onDone: () -> Unit) = launchJob("Claude is picking the best moments") {
        doSuggest(brief, minutes); onDone()
    }

    /** Guided mode "I'll pick myself": each tapped thumbnail keeps [everySec] seconds; neighbours join into one shot. */
    fun cutFromPicks(picks: Map<String, Set<Double>>, everySec: Double = 4.0) = updateProject { p ->
        val segs = mutableListOf<Segment>()
        for (clip in p.clips) {
            val times = picks[clip.id].orEmpty().sorted()
            var start: Double? = null; var end = 0.0
            for (t in times) {
                if (start != null && t <= end + 0.01) { end = minOf(t + everySec, clip.durationSec); continue }
                start?.let { segs += Segment("s%02d".format(segs.size), clip.id, it, end) }
                start = t; end = minOf(t + everySec, clip.durationSec)
            }
            start?.let { segs += Segment("s%02d".format(segs.size), clip.id, it, end) }
        }
        val labelled = segs.mapIndexed { i, s -> when (i) { 0 -> s.copy(label = "title"); segs.lastIndex -> s.copy(label = "end"); else -> s } }
        p.copy(segments = labelled)
    }

    fun setBlurForAll(mode: BlurMode) = updateProject { p -> p.copy(segments = p.segments.map { it.copy(blur = mode) }) }

    fun installFfmpeg() = launchJob("Install video engine (ffmpeg)") {
        step("Installing with winget - this takes a minute…", 0.3f)
        log(Ffmpeg.installWithWinget().takeLast(400))
        if (Ffmpeg.locate(settings.value.ffmpegPath) == null) error("ffmpeg still not found. Restart the app, or set its path in Settings.")
        step("Installed", 1f)
    }

    fun prepare() = launchJob("Make previews & thumbnails") { doPrepare() }
    fun suggestCut(brief: String, minutes: Double) = launchJob("Claude: suggest a cut") { doSuggest(brief, minutes); screen.value = Screen.CUT }
    fun buildBlur(onlyMasks: Boolean = false) = launchJob(if (onlyMasks) "Rebuild blur masks" else "Find faces & build blur") { doBlur() }
    fun renderVlog() = launchJob("Render vlog") { doRender() }
    fun renderShorts() = launchJob("Render Shorts") { doShorts() }

    /** One click: previews → Claude cut → face blur → render → Shorts. */
    fun autoEdit(brief: String, minutes: Double, withShorts: Boolean) = launchJob("Auto-edit") {
        doPrepare(0f, 0.15f)
        doSuggest(brief, minutes, 0.15f, 0.22f)
        doBlur(0.22f, 0.40f)
        doRender(0.40f, if (withShorts) 0.92f else 1f)
        if (withShorts && project.value?.shorts?.isNotEmpty() == true) doShorts(0.92f, 1f)
        step("Done - review the cut and blur, then re-render only what changed", 1f)
    }

    fun shortsFolder(p: Project) = File(settings.value.outputFolder, "${p.name} Shorts")

    fun makeThumbnail(atSec: Double, big: List<String>, small: String, onDone: (File) -> Unit) = launchJob("Make thumbnail") {
        val p = project.value ?: return@launchJob
        val vlog = p.lastRender?.let(::File)?.takeIf { it.exists() } ?: error("Render the vlog first.")
        val bytes = media(p).frame(vlog, atSec, 1920)
        val img = javax.imageio.ImageIO.read(bytes.inputStream())
        val out = File(settings.value.outputFolder, "${p.name} thumbnail ${atSec.toInt()}s.jpg")
        Cards.thumbnail(img, out, big, small)
        onDone(out)
    }


    // ================= Shorts from any video =================

    data class ShortsSession(
        val video: String, val durationSec: Double, val frames: List<Media.Thumb> = emptyList(),
        val brief: String = "", val shorts: List<ShortClip> = emptyList(), val style: ShortStyle = ShortStyle(),
        val step: Int = 0, val made: List<String> = emptyList(),
    )
    val shortsSession = MutableStateFlow<ShortsSession?>(null)
    private fun shortsWork(video: File) = File(SettingsStore.cacheDir, "shorts/" + video.nameWithoutExtension.replace(Regex("[^A-Za-z0-9_-]"), "_"))
    fun shortsOutDir(video: File) = File(settings.value.outputFolder, "${video.nameWithoutExtension} Shorts")

    fun openShortsVideo(video: File) = launchJob("Get the video ready") {
        val ff = ff()
        val info = ff.probe(video)
        val every = if (info.duration > 900) 5.0 else 3.0
        step("Looking through the video…", 0.1f)
        val frames = Media(ff, shortsWork(video)).framesOf(video, every, File(shortsWork(video), "frames"), info.duration) { progress(0.1f + it * 0.9f) }
        shortsSession.value = ShortsSession(video.path, info.duration, frames, step = 1)
    }

    fun updateShorts(f: (ShortsSession) -> ShortsSession) = shortsSession.update { it?.let(f) }

    fun suggestShorts(brief: String, count: Int) = launchJob("Claude is finding the best moments") {
        val ss = shortsSession.value ?: return@launchJob
        step("Looking at ${ss.frames.size} frames…", 0.3f)
        val picks = Claude(settings.value.anthropicApiKey, settings.value.claudeModel).suggestShorts(ss.frames, ss.durationSec, brief, count)
        require(picks.isNotEmpty()) { "Claude found no moments. Try again or pick them yourself." }
        updateShorts { it.copy(brief = brief, shorts = picks.mapIndexed { i, p -> ShortClip("short${i + 1}", p.start, p.end, hook = p.hook, caption = p.why) }, step = 2) }
    }

    fun makeShortsNow() = launchJob("Make Shorts") {
        val ss = shortsSession.value ?: return@launchJob
        val video = File(ss.video)
        val outDir = shortsOutDir(video)
        val made = mutableListOf<String>()
        val n = ss.shorts.size.coerceAtLeast(1)
        ss.shorts.forEachIndexed { i, sh ->
            val out = File(outDir, "${sh.id}.mp4")
            ShortMaker(ff(), File(shortsWork(video), sh.id), this::log).render(video, sh, ss.style, out) { s, p ->
                step("Short ${i + 1}/${ss.shorts.size}: $s", (i + p) / n)
            }
            made += out.path
            updateShorts { it.copy(made = made.toList()) }
        }
        message.value = "${made.size} Shorts saved in ${outDir.path}"
    }

    // ================= Faceless Shorts (My Daily Dose) =================

    data class FacelessSession(
        val step: Int = 0, val topic: Faceless.Topic? = null, val customTopic: String = "",
        val episode: String? = null, val problems: List<String> = emptyList(),
        val voiceSec: Double? = null, val sheet: String? = null, val final: String? = null,
    )
    val faceless = MutableStateFlow(FacelessSession())
    fun facelessEngine() = Faceless(File(settings.value.facelessWorkspace), Ffmpeg.locate(settings.value.ffmpegPath)?.parentFile)
    fun updateFaceless(f: (FacelessSession) -> FacelessSession) = faceless.update(f)

    fun setupFaceless() = launchJob("Install the faceless engine") {
        facelessEngine().setup(this::log) { s, p -> step(s, p) }
        revision.update { it + 1 }
    }

    fun writeEpisode() = launchJob("Claude is researching and writing") {
        val fs = faceless.value
        val f = facelessEngine(); f.initWorkspace()
        val topic = fs.topic?.text ?: fs.customTopic.trim().ifBlank { error("Pick or type a topic first.") }
        val n = f.nextEpisodeNumber()
        val next = f.topics().filter { it.state == ' ' && it.text != topic }.firstOrNull()?.text
        val claude = Claude(settings.value.anthropicApiKey, settings.value.claudeModel)
        step("Researching \"$topic\" on the web and writing the script… (2-4 min)", 0.1f)
        var json = claude.writeEpisode(topic, n, next, Faceless.spec(), Faceless.example())
        val name = topic.substringBefore(':').trim().ifBlank { topic }
        val file = File(f.episodesDir, f.slugFor(n, name) + ".json")
        var problems: List<String> = emptyList()
        for (attempt in 0..2) {
            file.writeText(json)
            step("Checking the script…", 0.7f + attempt * 0.1f)
            problems = f.check(file)
            if (problems.isEmpty() || attempt == 2) break
            step("Fixing ${problems.size} problem(s)…", 0.75f + attempt * 0.1f)
            json = claude.fixEpisode(json, problems, Faceless.spec())
        }
        updateFaceless { it.copy(episode = file.path, problems = problems, voiceSec = null, sheet = null, final = null, step = 2) }
    }

    fun recheckEpisode() = launchJob("Check the script") {
        val ep = faceless.value.episode?.let(::File) ?: return@launchJob
        val problems = facelessEngine().check(ep)
        updateFaceless { it.copy(problems = problems) }
    }

    fun facelessVoice() = launchJob("Make the voice") {
        val ep = faceless.value.episode?.let(::File) ?: return@launchJob
        step("The AI voice is reading the script…", 0.2f)
        val out = facelessEngine().make("voice", ep) { log(it) }
        updateFaceless { it.copy(voiceSec = facelessEngine().parseVoiceLength(out)) }
    }

    fun facelessStills() = launchJob("Make preview frames") {
        val ep = faceless.value.episode?.let(::File) ?: return@launchJob
        val f = facelessEngine()
        step("Drawing preview frames…", 0.3f)
        f.make("stills", ep) { log(it) }
        updateFaceless { it.copy(sheet = File(f.buildDir(ep), "sheet.png").path) }
        revision.update { it + 1 }
    }

    fun facelessRender() = launchJob("Make the faceless Short") {
        val fs = faceless.value
        val ep = fs.episode?.let(::File) ?: return@launchJob
        val f = facelessEngine()
        f.make("render", ep) { line ->
            log(line)
            Regex("""scene (\d+)/(\d+) rendered""").find(line)?.let { m ->
                val a = m.groupValues[1].toFloat(); val b = m.groupValues[2].toFloat()
                step("Scene ${a.toInt()} of ${b.toInt()} done", a / b * 0.95f)
            }
        }
        val final = f.finalFile(ep) ?: error("The render finished but the video wasn't found.")
        val dest = File(settings.value.facelessOutput, final.name)
        dest.parentFile.mkdirs(); final.copyTo(dest, overwrite = true)
        fs.topic?.let { t -> f.markTopic(t, 'x') }
        val o = ProjectStore.json.parseToJsonElement(ep.readText()) as kotlinx.serialization.json.JsonObject
        f.logPublished((o["episode"] as kotlinx.serialization.json.JsonPrimitive).content.toInt(),
            (o["topic"] as kotlinx.serialization.json.JsonPrimitive).content, dest)
        updateFaceless { it.copy(final = dest.path) }
        message.value = "Saved: ${dest.path}"
    }

    fun newSegmentId(p: Project): String {
        var i = p.segments.size
        while (p.segments.any { it.id == "s%02d".format(i) }) i++
        return "s%02d".format(i)
    }
}
