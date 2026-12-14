package studio.vlog.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.vlog.engine.Ffmpeg
import studio.vlog.engine.Publish
import studio.vlog.model.*
import java.io.File

@Composable
fun MusicScreen(state: AppState) {
    val p = state.project.collectAsState().value ?: return
    val m = p.music
    fun edit(f: (MusicSettings) -> MusicSettings) = state.updateProject { it.copy(music = f(it.music)) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("Music", "Soft music under the natural sound. Use royalty-free tracks you have the rights to.")
            Spacer(Modifier.weight(1f))
            OutlinedButton({
                // one section per labelled shot (MORNING, GOLDEN HOUR, ...) as a starting point
                val starts = p.segmentStarts()
                val secs = p.segments.mapIndexedNotNull { i, s ->
                    s.label?.takeUnless { it.equals("end", true) }?.let { MusicSection("", if (i == 0) 0.0 else starts[i], if (it.equals("title", true)) "Intro" else it) }
                }
                edit { it.copy(sections = secs) }
            }) { Text("Sections from labels") }
            Spacer(Modifier.width(8.dp))
            Button({
                chooseFile("Music track", "mp3", "wav", "m4a", "flac")?.let { f ->
                    edit { it.copy(sections = it.sections + MusicSection(f.path, it.sections.lastOrNull()?.startSec?.plus(60) ?: 0.0, f.nameWithoutExtension)) }
                }
            }) { Icon(Icons.Filled.Add, null); Text("Add track") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Music level: ${"%.0f".format(m.levelLufs)} LUFS  (natural sound is -14)", Modifier.width(340.dp))
            Slider(m.levelLufs.toFloat(), { v -> edit { it.copy(levelLufs = v.toDouble()) } }, valueRange = -34f..-18f, modifier = Modifier.width(320.dp))
            Spacer(Modifier.width(16.dp))
            Hint("-26 = soft bed (ASMR). -20 = music-forward.")
        }
        Spacer(Modifier.height(8.dp))
        if (m.sections.isEmpty()) Hint("No music. Add tracks, each starting at a time on the vlog timeline; they crossfade into each other.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(m.sections) { i, sec ->
                Card {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.MusicNote, null, tint = Sun)
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(sec.name, { v -> edit { it.copy(sections = it.sections.mapIndexed { j, s -> if (j == i) s.copy(name = v) else s }) } },
                            label = { Text("Section") }, singleLine = true, modifier = Modifier.width(180.dp))
                        Spacer(Modifier.width(8.dp))
                        NumberField("Starts at (s)", sec.startSec, Modifier.width(130.dp)) { v ->
                            edit { it.copy(sections = it.sections.mapIndexed { j, s -> if (j == i) s.copy(startSec = v) else s }) }
                        }
                        Text("  ${mmss(sec.startSec)}", Modifier.width(60.dp))
                        Text(if (sec.trackPath.isBlank()) "(choose a track)" else File(sec.trackPath).name, Modifier.weight(1f), maxLines = 1)
                        TextButton({
                            chooseFile("Music track", "mp3", "wav", "m4a", "flac")?.let { f ->
                                edit { it.copy(sections = it.sections.mapIndexed { j, s -> if (j == i) s.copy(trackPath = f.path) else s }) }
                            }
                        }) { Text("Track…") }
                        IconButton({ edit { it.copy(sections = it.sections.filterIndexed { j, _ -> j != i }) } }) { Icon(Icons.Filled.Delete, "Remove") }
                    }
                }
            }
        }
    }
}

@Composable
fun ExportScreen(state: AppState) {
    val p = state.project.collectAsState().value ?: return
    val r = p.render
    fun edit(f: (RenderSettings) -> RenderSettings) = state.updateProject { it.copy(render = f(it.render)) }
    val missingMasks = p.segments.any { it.blur != BlurMode.NONE } && run {
        val faces = runCatching { state.faces(p) }.getOrNull()
        faces != null && p.segments.any { it.blur != BlurMode.NONE && !faces.maskFile(it).exists() }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        SectionTitle("Export", "${p.segments.size} shots · ${mmss(p.totalDuration)} · renders on this PC with ffmpeg")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Resolution  ")
            listOf(2160 to "4K", 1080 to "1080p").forEach { (h, n) ->
                FilterChip(r.resolution == h, { edit { it.copy(resolution = h) } }, label = { Text(n) }); Spacer(Modifier.width(6.dp))
            }
            Spacer(Modifier.width(16.dp))
            NumberField("Quality (CRF)", r.crf.toDouble(), Modifier.width(130.dp)) { v -> edit { it.copy(crf = v.toInt().coerceIn(14, 30)) } }
            Spacer(Modifier.width(8.dp))
            Hint("Lower = better and bigger. 20 is a good YouTube master.")
        }
        Spacer(Modifier.height(12.dp))
        Text("Title card (shot labelled \"title\")")
        Row {
            OutlinedTextField(r.titleKicker, { v -> edit { it.copy(titleKicker = v) } }, label = { Text("Small line") }, modifier = Modifier.width(260.dp)); Spacer(Modifier.width(8.dp))
            OutlinedTextField(r.titleLine1, { v -> edit { it.copy(titleLine1 = v) } }, label = { Text("Line 1") }, modifier = Modifier.width(220.dp)); Spacer(Modifier.width(8.dp))
            OutlinedTextField(r.titleLine2, { v -> edit { it.copy(titleLine2 = v) } }, label = { Text("Line 2") }, modifier = Modifier.width(220.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text("End card (shot labelled \"end\")")
        Row {
            OutlinedTextField(r.endTitle, { v -> edit { it.copy(endTitle = v) } }, label = { Text("Title") }, modifier = Modifier.width(300.dp)); Spacer(Modifier.width(8.dp))
            OutlinedTextField(r.endSubtitle, { v -> edit { it.copy(endSubtitle = v) } }, label = { Text("Subtitle") }, modifier = Modifier.width(300.dp))
        }
        Spacer(Modifier.height(16.dp))
        if (missingMasks) Text("Some shots have blur on but no mask yet. Run Privacy → Find faces first, or they render unblurred.",
            color = androidx.compose.ui.graphics.Color(0xFFFF9B6B))
        val out = state.outputVlogFile(p)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button({ state.renderVlog() }) { Icon(Icons.Filled.Movie, null); Spacer(Modifier.width(8.dp)); Text("Render vlog") }
            Spacer(Modifier.width(12.dp))
            Text(out.path, fontSize = 13.sp)
            Spacer(Modifier.width(8.dp))
            if (out.exists()) TextButton({ openInExplorer(out) }) { Text("Show in folder") }
        }
        Hint("Only changed shots are re-rendered, so small fixes are quick. Shots are cached in the project's .vlogstudio folder.")
    }
}

@Composable
fun ShortsScreen(state: AppState) {
    val p = state.project.collectAsState().value ?: return
    val vlog = p.lastRender?.let(::File)?.takeIf { it.exists() }
    fun edit(i: Int, f: (ShortClip) -> ShortClip) = state.updateProject { pr -> pr.copy(shorts = pr.shorts.mapIndexed { j, s -> if (j == i) f(s) else s }) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("Shorts & Reels", "9:16 clips cut from the finished vlog (blur already applied)")
            Spacer(Modifier.weight(1f))
            OutlinedButton({ state.updateProject { it.copy(shorts = it.shorts + ShortClip("short${it.shorts.size + 1}", 0.0, 30.0)) } }) {
                Icon(Icons.Filled.Add, null); Text("Add Short")
            }
            Spacer(Modifier.width(8.dp))
            Button({ state.renderShorts() }, enabled = vlog != null && p.shorts.isNotEmpty()) { Text("Render all Shorts") }
        }
        if (vlog == null) Hint("Render the vlog first. Shorts are cut from it.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            itemsIndexed(p.shorts) { i, sh ->
                Card {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        ShortPreview(state, vlog, sh)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                NumberField("Start (s)", sh.startSec) { v -> edit(i) { it.copy(startSec = v) } }; Spacer(Modifier.width(6.dp))
                                NumberField("End (s)", sh.endSec) { v -> edit(i) { it.copy(endSec = v) } }
                                Text("  ${mmss(sh.startSec)}–${mmss(sh.endSec)}  (${"%.0f".format(sh.endSec - sh.startSec)} s)")
                                Spacer(Modifier.weight(1f))
                                IconButton({ state.updateProject { pr -> pr.copy(shorts = pr.shorts.filterIndexed { j, _ -> j != i }) } }) { Icon(Icons.Filled.Delete, "Remove") }
                            }
                            OutlinedTextField(sh.hook, { v -> edit(i) { it.copy(hook = v) } }, label = { Text("Hook text (first 3 s, max ~6 words)") }, modifier = Modifier.fillMaxWidth())
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Framing  left", fontSize = 13.sp)
                                Slider(sh.cropX.toFloat(), { v -> edit(i) { it.copy(cropX = v.toDouble()) } }, Modifier.width(300.dp))
                                Text("right", fontSize = 13.sp)
                            }
                            if (sh.caption.isNotBlank()) Hint("Why: ${sh.caption}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortPreview(state: AppState, vlog: File?, sh: ShortClip) {
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, vlog?.path, sh.startSec, sh.endSec, sh.cropX) {
        value = vlog?.let { v ->
            runCatching {
                val bytes = state.media().frame(v, (sh.startSec + sh.endSec) / 2, 960)
                withContext(Dispatchers.IO) {
                    val img = javax.imageio.ImageIO.read(bytes.inputStream())
                    val cw = img.height * 9 / 16
                    val x = ((img.width - cw) * sh.cropX).toInt().coerceIn(0, img.width - cw)
                    val sub = img.getSubimage(x, 0, cw, img.height)
                    val bos = java.io.ByteArrayOutputStream(); javax.imageio.ImageIO.write(sub, "jpg", bos)
                    decode(bos.toByteArray())
                }
            }.getOrNull()
        }
    }
    ImageOrPlaceholder(bmp, Modifier.size(108.dp, 192.dp))
}

@Composable
fun PublishScreen(state: AppState) {
    val p = state.project.collectAsState().value ?: return
    val clipboard = LocalClipboardManager.current
    val pub = p.publish
    fun edit(f: (PublishInfo) -> PublishInfo) = state.updateProject { it.copy(publish = f(it.publish)) }
    var thumbTime by remember { mutableStateOf(5.0) }
    var thumbBig by remember { mutableStateOf("DAD LIFE") }
    var thumbSmall by remember { mutableStateOf("ASMR · POV · NO TALKING") }
    var thumbFile by remember { mutableStateOf<File?>(null) }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            SectionTitle("Publish", "Paste these into YouTube Studio")
            OutlinedTextField(pub.title, { v -> edit { it.copy(title = v) } }, label = { Text("Title (${pub.title.length}/100)") }, modifier = Modifier.fillMaxWidth())
            TextButton({ clipboard.setText(AnnotatedString(pub.title)) }) { Text("Copy title") }
            OutlinedTextField(pub.description, { v -> edit { it.copy(description = v) } }, label = { Text("Description") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 260.dp))
            Row {
                TextButton({ clipboard.setText(AnnotatedString(pub.description)) }) { Text("Copy description") }
                TextButton({
                    val summary = pub.description.substringBefore("⏱️").trim().ifBlank { "A quiet day, filmed POV. Headphones on. 🎧" }
                    edit { it.copy(description = Publish.description(p, summary)) }
                }) { Text("Refresh chapters from the cut") }
            }
            OutlinedTextField(pub.tags, { v -> edit { it.copy(tags = v) } }, label = { Text("Tags (comma separated)") }, modifier = Modifier.fillMaxWidth())
            TextButton({ clipboard.setText(AnnotatedString(pub.tags)) }) { Text("Copy tags") }
            val ch = Publish.chapters(p)
            Hint(if (ch.isEmpty()) "Chapters need at least 3 labelled parts, 10 s apart." else "Chapters: " + ch.joinToString(" · ") { "${Publish.timestamp(it.atSec)} ${it.name}" })
        }
        Spacer(Modifier.width(20.dp))
        Column(Modifier.width(520.dp)) {
            Text("Thumbnail", fontSize = 18.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                NumberField("Frame at (s)", thumbTime, Modifier.width(130.dp)) { thumbTime = it }
                Text("  ${mmss(thumbTime)} in the vlog")
            }
            OutlinedTextField(thumbBig, { thumbBig = it }, label = { Text("Big words (use | for a 2nd line)") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(thumbSmall, { thumbSmall = it }, label = { Text("Small line") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Button({ state.makeThumbnail(thumbTime, thumbBig.split('|').map { it.trim() }.filter { it.isNotEmpty() }, thumbSmall) { thumbFile = it } },
                enabled = p.lastRender != null) { Text("Make thumbnail (1280×720)") }
            Spacer(Modifier.height(8.dp))
            thumbFile?.let { f ->
                FileImage(f, Modifier.size(480.dp, 270.dp), crop = false)
                TextButton({ openInExplorer(f) }) { Text("Show in folder") }
            }
            Hint("Pick a moment without a recognizable face (e.g. from behind) for privacy.")
        }
    }
}

@Composable
fun SettingsScreen(state: AppState) {
    val s by state.settings.collectAsState()
    val scope = rememberCoroutineScope()
    var ffStatus by remember { mutableStateOf(Ffmpeg.locate(s.ffmpegPath)?.path ?: "not found") }
    Column(Modifier.verticalScroll(rememberScrollState()).widthIn(max = 900.dp)) {
        SectionTitle("Settings")
        Text("ffmpeg", fontSize = 18.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(s.ffmpegPath, { state.saveSettings(s.copy(ffmpegPath = it)) }, label = { Text("ffmpeg.exe path (empty = auto)") }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            OutlinedButton({ ffStatus = Ffmpeg.locate(s.ffmpegPath)?.path ?: "not found" }) { Text("Detect") }
            Spacer(Modifier.width(8.dp))
            Button({
                ffStatus = "installing with winget…"
                scope.launch {
                    val log = withContext(Dispatchers.IO) { runCatching { Ffmpeg.installWithWinget() }.getOrElse { it.message ?: "failed" } }
                    ffStatus = Ffmpeg.locate(s.ffmpegPath)?.path ?: ("not found: " + log.takeLast(200))
                }
            }) { Text("Install ffmpeg") }
        }
        Hint("Found: $ffStatus")
        Spacer(Modifier.height(20.dp))
        Text("Claude (shot suggestions)", fontSize = 18.sp)
        OutlinedTextField(s.anthropicApiKey, { state.saveSettings(s.copy(anthropicApiKey = it.trim())) }, label = { Text("Anthropic API key") },
            visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(s.claudeModel, { state.saveSettings(s.copy(claudeModel = it.trim())) }, label = { Text("Model") }, singleLine = true, modifier = Modifier.width(320.dp))
        Hint("Get a key at console.anthropic.com. It is stored in your user folder (.vlogstudio/settings.json). Each suggestion sends small thumbnail sheets, not your videos.")
        Spacer(Modifier.height(20.dp))
        Text("Updates", fontSize = 18.sp)
        val updStatus by state.updateStatus.collectAsState()
        val upd by state.update.collectAsState()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Installed version: ${studio.vlog.engine.Updater.currentVersion}", Modifier.weight(1f))
            Checkbox(s.autoCheckUpdates, { state.saveSettings(s.copy(autoCheckUpdates = it)) }); Text("Check when the app starts")
            Spacer(Modifier.width(12.dp))
            OutlinedButton({ state.checkForUpdates() }) { Text("Check now") }
            if (upd != null) { Spacer(Modifier.width(8.dp)); Button({ state.installUpdate() }) { Text("Install ${upd!!.version}") } }
        }
        if (updStatus.isNotBlank()) Hint(updStatus)
        OutlinedTextField(s.githubToken, { state.saveSettings(s.copy(githubToken = it.trim())) }, label = { Text("GitHub token (read-only, needed while the repo is private)") },
            visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
        Hint("GitHub → Settings → Developer settings → Fine-grained tokens → Generate: Repository access = only nhickf/vlog-studio, Permissions → Contents: Read-only. Not needed if the repo is public.")
        Spacer(Modifier.height(20.dp))
        Text("Output", fontSize = 18.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.outputFolder, Modifier.weight(1f))
            OutlinedButton({ chooseFolder("Output folder")?.let { state.saveSettings(s.copy(outputFolder = it.path)) } }) { Text("Change") }
        }
    }
}
