package studio.vlog.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.*
import studio.vlog.engine.Faceless
import studio.vlog.engine.Ffmpeg
import studio.vlog.model.ProjectStore
import studio.vlog.model.ShortClip
import java.io.File

private val Green = Color(0xFF7BD88F)

/** Guided mode root: a home with three choices, each opening its own step-by-step flow. */
@Composable
fun GuidedRoot(state: AppState) {
    val mode by state.gmode.collectAsState()
    when (mode) {
        GMode.HOME -> HomeChooser(state)
        GMode.VLOG -> GuidedMode(state)
        GMode.SHORTS -> ShortsWizard(state)
        GMode.FACELESS -> FacelessWizard(state)
    }
}

@Composable
private fun HomeChooser(state: AppState) {
    val settings by state.settings.collectAsState()
    val jobs by state.jobs.collectAsState()
    val ffFound = remember(settings.ffmpegPath, jobs) { Ffmpeg.locate(settings.ffmpegPath) != null }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(30.dp))
        Text("What do you want to make?", fontSize = 36.sp, fontWeight = FontWeight.ExtraBold)
        Text("Pick one. Each one walks you through a few easy steps.", color = Color.LightGray, fontSize = 17.sp)
        Spacer(Modifier.height(26.dp))
        Column(Modifier.widthIn(max = 1100.dp)) {
            Working(state)
            if (!ffFound) {
                Card(colors = CardDefaults.cardColors(containerColor = Warm)) {
                    Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("First, one-time setup", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text("Vlog Studio needs a free video engine called ffmpeg.", color = Color.LightGray)
                        }
                        Button({ state.installFfmpeg() }, enabled = !anyRunning(state)) { Text("Install it") }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BigChoice(Icons.Filled.Movie, "A vlog", "Turn a folder of camera clips into a YouTube video: story, blur, music, titles.",
                    "8-20 min · 16:9", Modifier.weight(1f), ffFound) { state.gmode.value = GMode.VLOG }
                BigChoice(Icons.Filled.Smartphone, "Shorts from a video", "Cut the best moments of any video into vertical Shorts with captions.",
                    "15-45 s · 9:16", Modifier.weight(1f), ffFound) { state.shortsSession.value = null; state.gmode.value = GMode.SHORTS }
                BigChoice(Icons.Filled.RecordVoiceOver, "A faceless Short", "My Daily Dose: pick a topic, Claude writes it, an AI voice reads it, the app animates it.",
                    "45-60 s · 9:16", Modifier.weight(1f), ffFound) { state.gmode.value = GMode.FACELESS }
            }
        }
    }
}

@Composable
private fun BigChoice(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, tag: String, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    Card(modifier.clickable(enabled = enabled, onClick = onClick), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(24.dp).heightIn(min = 230.dp)) {
            Box(Modifier.size(64.dp).clip(CircleShape).background(Sun), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Ink, modifier = Modifier.size(34.dp)) }
            Spacer(Modifier.height(16.dp))
            Text(title, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
            Text(tag, color = Sun, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(text, color = Color.LightGray, fontSize = 15.sp)
            Spacer(Modifier.weight(1f, fill = false))
        }
    }
}

/** Numbered steps across the top for the small wizards. */
@Composable
private fun MiniStepper(titles: List<String>, current: Int, onClick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        titles.forEachIndexed { i, t ->
            val done = i < current; val now = i == current
            Row(Modifier.clip(RoundedCornerShape(20.dp)).clickable(enabled = done) { onClick(i) }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(30.dp).clip(CircleShape).background(when { now -> Sun; done -> Green; else -> Color(0xFF3A3A3A) }), contentAlignment = Alignment.Center) {
                    if (done) Icon(Icons.Filled.Check, null, tint = Ink, modifier = Modifier.size(18.dp))
                    else Text("${i + 1}", color = if (now) Ink else Color.LightGray, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(6.dp)); Text(t, fontWeight = if (now) FontWeight.Bold else FontWeight.Normal, color = if (now) Color.White else Color.Gray)
            }
            if (i < titles.lastIndex) Box(Modifier.weight(1f).height(2.dp).background(if (done) Green else Color(0xFF3A3A3A)))
        }
    }
    Spacer(Modifier.height(16.dp))
}

// ======================= Shorts from a video =======================

@Composable
private fun ShortsWizard(state: AppState) {
    val ss by state.shortsSession.collectAsState()
    val settings by state.settings.collectAsState()
    val project by state.project.collectAsState()
    val step = ss?.step ?: 0
    Column(Modifier.fillMaxSize()) {
        MiniStepper(listOf("Video", "Moments", "Style", "Make"), step) { i -> state.updateShorts { it.copy(step = i) } }
        Box(Modifier.weight(1f)) {
            val s = ss
            when {
                s == null || step == 0 -> {
                    val last = project?.lastRender?.let(::File)?.takeIf { it.exists() }
                    StepPage("Which video?", "Choose a finished video. Your vlog, or any landscape video.",
                        back = { state.gmode.value = GMode.HOME }, next = null) {
                        Working(state)
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            if (last != null) Choice(Icons.Filled.Movie, "My last vlog", last.name, false, Modifier.weight(1f), enabled = !anyRunning(state)) { state.openShortsVideo(last) }
                            Choice(Icons.Filled.FolderOpen, "Choose a video", "MP4 or MOV from your computer.", false, Modifier.weight(1f), enabled = !anyRunning(state)) {
                                chooseFile("Choose a video", "mp4", "mov", "mkv", "m4v")?.let(state::openShortsVideo)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Tip("Shorts come out 1080×1920. Faces you blurred in the vlog stay blurred.")
                    }
                }
                step == 1 -> ShortsMoments(state, s!!, settings.anthropicApiKey.isNotBlank())
                step == 2 -> ShortsStyleStep(state, s!!)
                else -> ShortsMakeStep(state, s!!)
            }
        }
    }
}

@Composable
private fun ShortsMoments(state: AppState, s: AppState.ShortsSession, hasKey: Boolean) {
    var brief by remember { mutableStateOf(s.brief.ifBlank { "A quiet day in my life as a dad" }) }
    var count by remember { mutableStateOf(4) }
    var markStart by remember { mutableStateOf<Double?>(null) }
    StepPage("Pick the moments", "Let Claude find the best moments, or tap a start and an end yourself.",
        back = { state.updateShorts { it.copy(step = 0) } },
        next = { state.updateShorts { it.copy(step = 2) } },
        blockedReason = when { anyRunning(state) -> "Please wait…"; s.shorts.isEmpty() -> "Add at least one Short"; else -> null }) {
        Working(state)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(brief, { brief = it }, label = { Text("The video is about…") }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            listOf(3, 4, 5).forEach { n -> FilterChip(count == n, { count = n }, label = { Text("$n Shorts") }); Spacer(Modifier.width(6.dp)) }
            Spacer(Modifier.width(6.dp))
            Button({ state.suggestShorts(brief, count) }, enabled = hasKey && !anyRunning(state)) { Icon(Icons.Filled.AutoAwesome, null); Spacer(Modifier.width(6.dp)); Text("Find moments for me") }
        }
        if (!hasKey) Hint("Add a Claude API key in Settings to let Claude find moments, or pick them below.")
        Spacer(Modifier.height(12.dp))
        Text(if (markStart == null) "Tap where a Short should START" else "Now tap where it should END (started at ${mmss(markStart!!)})", fontWeight = FontWeight.Bold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            items(s.frames) { f ->
                val inShort = s.shorts.any { f.timeSec >= it.startSec && f.timeSec < it.endSec }
                Box(Modifier.clip(RoundedCornerShape(6.dp)).border(if (inShort) 3.dp else 0.dp, if (inShort) Sun else Color.Transparent, RoundedCornerShape(6.dp)).clickable {
                    val st = markStart
                    if (st == null) markStart = f.timeSec
                    else {
                        val a = minOf(st, f.timeSec); val b = maxOf(st, f.timeSec) + 3
                        state.updateShorts { it.copy(shorts = it.shorts + ShortClip("short${it.shorts.size + 1}", a, minOf(b, it.durationSec))) }
                        markStart = null
                    }
                }) {
                    FileImage(f.file, Modifier.size(144.dp, 81.dp))
                    Text(mmss(f.timeSec), fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomStart).background(Color(0x99000000)).padding(2.dp))
                }
            }
        }
        s.shorts.forEachIndexed { i, sh ->
            Card(Modifier.padding(vertical = 4.dp)) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", Modifier.width(26.dp), color = Sun, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("${mmss(sh.startSec)} – ${mmss(sh.endSec)}  (${(sh.endSec - sh.startSec).toInt()} s)", Modifier.width(190.dp))
                    OutlinedButton({ state.updateShorts { it.copy(shorts = it.shorts.mapIndexed { j, x -> if (j == i) x.copy(endSec = maxOf(x.startSec + 5, x.endSec - 3)) else x }) } }) { Text("−3 s") }
                    Spacer(Modifier.width(4.dp))
                    OutlinedButton({ state.updateShorts { it.copy(shorts = it.shorts.mapIndexed { j, x -> if (j == i) x.copy(endSec = minOf(it.durationSec, x.endSec + 3)) else x }) } }) { Text("+3 s") }
                    Spacer(Modifier.width(10.dp))
                    OutlinedTextField(sh.hook, { v -> state.updateShorts { it.copy(shorts = it.shorts.mapIndexed { j, x -> if (j == i) x.copy(hook = v) else x }) } },
                        label = { Text("Hook text (first 3 s)") }, singleLine = true, modifier = Modifier.weight(1f))
                    IconButton({ state.updateShorts { it.copy(shorts = it.shorts.filterIndexed { j, _ -> j != i }) } }) { Icon(Icons.Filled.Delete, "Remove", tint = Color(0xFFFF8A80)) }
                }
            }
        }
    }
}

@Composable
private fun ShortsStyleStep(state: AppState, s: AppState.ShortsSession) {
    val st = s.style
    fun edit(f: (studio.vlog.engine.ShortStyle) -> studio.vlog.engine.ShortStyle) = state.updateShorts { it.copy(style = f(it.style)) }
    StepPage("Choose the style", "Good defaults are already picked. Change only what you want.",
        back = { state.updateShorts { it.copy(step = 1) } }, next = { state.updateShorts { it.copy(step = 3) } }) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Choice(Icons.Filled.CenterFocusStrong, "Follow the action", "The vertical frame moves to keep people and movement in view.", st.autoFrame, Modifier.weight(1f)) { edit { it.copy(autoFrame = true) } }
            Choice(Icons.Filled.CropPortrait, "Keep it centered", "A fixed crop from the middle of the video.", !st.autoFrame, Modifier.weight(1f)) { edit { it.copy(autoFrame = false) } }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Choice(Icons.Filled.ClosedCaption, "Word-by-word captions", "Only when someone talks. Made on your PC (first time downloads a speech model).", st.captions, Modifier.weight(1f)) { edit { it.copy(captions = true) } }
            Choice(Icons.Filled.Block, "No captions", "Good for ASMR and music-only clips.", !st.captions, Modifier.weight(1f)) { edit { it.copy(captions = false) } }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Choice(Icons.Filled.VolumeUp, "Original sound", "Keep only the video's own sound.", st.musicPath == null, Modifier.weight(1f)) { edit { it.copy(musicPath = null) } }
            Choice(Icons.Filled.LibraryMusic, st.musicPath?.let { File(it).nameWithoutExtension } ?: "Add a song",
                "Soft music under the sound. Use songs you're allowed to use.", st.musicPath != null, Modifier.weight(1f)) {
                chooseFile("Choose a song", "mp3", "wav", "m4a", "flac")?.let { f -> edit { it.copy(musicPath = f.path) } }
            }
        }
    }
}

@Composable
private fun ShortsMakeStep(state: AppState, s: AppState.ShortsSession) {
    val outDir = state.shortsOutDir(File(s.video))
    StepPage("Make your Shorts", "${s.shorts.size} Shorts from ${File(s.video).name}",
        back = { state.updateShorts { it.copy(step = 2) } }, next = { state.gmode.value = GMode.HOME }, nextLabel = "Done") {
        Working(state)
        if (!anyRunning(state)) Button({ state.makeShortsNow() }, Modifier.fillMaxWidth().height(72.dp)) {
            Icon(Icons.Filled.Smartphone, null, Modifier.size(28.dp)); Spacer(Modifier.width(12.dp))
            Text(if (s.made.isEmpty()) "Make ${s.shorts.size} Shorts" else "Make them again", fontSize = 20.sp)
        }
        if (s.made.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1F3325))) {
                Column(Modifier.fillMaxWidth().padding(18.dp)) {
                    Text("${s.made.size} Shorts ready", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    s.made.forEach { path -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(File(path).name, Modifier.weight(1f)); TextButton({ openFile(File(path)) }) { Text("Watch") }
                    } }
                    OutlinedButton({ openInExplorer(outDir) }) { Text("Open folder") }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Tip("Upload them to YouTube Shorts, Instagram Reels and TikTok. Each one is under 60 s and vertical.")
    }
}

// ======================= Faceless Short =======================

@Composable
private fun FacelessWizard(state: AppState) {
    val fs by state.faceless.collectAsState()
    val settings by state.settings.collectAsState()
    val jobs by state.jobs.collectAsState()
    val rev by state.revision.collectAsState()
    val engine = remember(settings.facelessWorkspace, settings.ffmpegPath) { state.facelessEngine() }
    val ready = remember(rev, jobs, settings) { engine.engineReady() }
    val step = if (!ready) 0 else fs.step.coerceAtLeast(1)
    Column(Modifier.fillMaxSize()) {
        MiniStepper(listOf("Setup", "Topic", "Script", "Preview", "Make"), step.coerceAtMost(4)) { i -> if (ready && i >= 1) state.updateFaceless { it.copy(step = i) } }
        Box(Modifier.weight(1f)) {
            when (step) {
                0 -> StepPage("One-time setup", "The faceless engine needs Python, an AI voice model (~120 MB) and a few packages. This happens once.",
                    back = { state.gmode.value = GMode.HOME }, next = null) {
                    Working(state)
                    if (!anyRunning(state)) Button({ state.setupFaceless() }, Modifier.fillMaxWidth().height(64.dp)) { Text("Set it up (about 5 minutes)", fontSize = 18.sp) }
                    Spacer(Modifier.height(12.dp))
                    Text("Channel folder: ${settings.facelessWorkspace}", color = Color.Gray)
                    Text("Finished videos go to: ${settings.facelessOutput}", color = Color.Gray)
                    Tip("Your topic list and episodes live in the channel folder. Change folders in Settings.")
                }
                1 -> FacelessTopic(state, engine, fs, settings.anthropicApiKey.isNotBlank())
                2 -> FacelessScript(state, fs)
                3 -> FacelessPreview(state, fs, rev)
                else -> FacelessMake(state, fs)
            }
        }
    }
}

@Composable
private fun FacelessTopic(state: AppState, engine: Faceless, fs: AppState.FacelessSession, hasKey: Boolean) {
    val jobs by state.jobs.collectAsState()
    val topics = remember(jobs) { engine.topics() }
    val todo = topics.filter { it.state == ' ' }
    StepPage("Pick a topic", "Next up from your list, or type a new one. Claude researches it on the web and writes the script.",
        back = { state.gmode.value = GMode.HOME },
        next = { state.writeEpisode() }, nextLabel = "Write the script",
        blockedReason = when {
            anyRunning(state) -> "Claude is writing…"
            !hasKey -> "Add a Claude API key in Settings"
            fs.topic == null && fs.customTopic.isBlank() -> "Pick a topic"
            else -> null
        }) {
        Working(state)
        OutlinedTextField(fs.customTopic, { v -> state.updateFaceless { it.copy(customTopic = v, topic = null) } },
            label = { Text("Or type your own topic") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        todo.take(8).forEach { t ->
            val on = fs.topic == t
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (on) Warm else Color.Transparent)
                .clickable { state.updateFaceless { it.copy(topic = t, customTopic = "") } }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(on, { state.updateFaceless { it.copy(topic = t, customTopic = "") } })
                Text(t.text, fontSize = 16.sp)
            }
        }
        if (todo.size > 8) Hint("…${todo.size - 8} more in topics.md")
        Spacer(Modifier.height(8.dp))
        Hint("Takes 2-4 minutes. Claude checks at least 3 sources and every number on screen is backed by one.")
    }
}

@Composable
private fun FacelessScript(state: AppState, fs: AppState.FacelessSession) {
    val ep = fs.episode?.let(::File)?.takeIf { it.exists() }
    var json by remember(fs.episode, fs.problems) { mutableStateOf(ep?.readText().orEmpty()) }
    val root = remember(json) { runCatching { ProjectStore.json.parseToJsonElement(json).jsonObject }.getOrNull() }
    fun save(newRoot: JsonObject) { val t = ProjectStore.json.encodeToString(JsonObject.serializer(), newRoot); ep?.writeText(t); json = t }
    StepPage("Read the script", if (root == null) "No script yet." else (root["title"]?.jsonPrimitive?.content ?: ""),
        back = { state.updateFaceless { it.copy(step = 1) } },
        next = { state.updateFaceless { it.copy(step = 3) } }, nextLabel = "Preview",
        blockedReason = when { anyRunning(state) -> "Please wait…"; root == null -> "Write a script first"; fs.problems.isNotEmpty() -> "Fix the problems first"; else -> null }) {
        Working(state)
        if (fs.problems.isNotEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF3A2222))) {
                Column(Modifier.padding(14.dp)) {
                    Text("The checker found ${fs.problems.size} problem(s):", fontWeight = FontWeight.Bold)
                    fs.problems.take(6).forEach { Text("• $it", fontSize = 13.sp) }
                    Row { TextButton({ state.recheckEpisode() }) { Text("Check again") }; TextButton({ state.writeEpisode() }) { Text("Rewrite with Claude") } }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        root?.let { r ->
            Tip("Edit any line. What you type is what the voice reads and the captions show. Numbers must stay true to the sources.")
            Spacer(Modifier.height(10.dp))
            val scenes = r["scenes"]?.jsonArray.orEmpty()
            scenes.forEachIndexed { si, sc ->
                val o = sc.jsonObject
                Text((o["beat"]?.jsonPrimitive?.content ?: "").uppercase() + (o["chapter"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                    color = Sun, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                o["lines"]?.jsonArray.orEmpty().forEachIndexed { li, line ->
                    val text = if (line is JsonPrimitive) line.content else line.jsonObject["text"]?.jsonPrimitive?.content.orEmpty()
                    var edit by remember(json, si, li) { mutableStateOf(text) }
                    OutlinedTextField(edit, { edit = it }, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp), textStyle = LocalTextStyle.current.copy(fontSize = 16.sp),
                        trailingIcon = { if (edit != text) TextButton({
                            val newLine: JsonElement = if (line is JsonPrimitive) JsonPrimitive(edit)
                                else JsonObject(line.jsonObject.filterKeys { it != "say" } + ("text" to JsonPrimitive(edit)))
                            val newLines = JsonArray(o["lines"]!!.jsonArray.mapIndexed { j, x -> if (j == li) newLine else x })
                            val newScene = JsonObject(o + ("lines" to newLines))
                            val newScenes = JsonArray(scenes.mapIndexed { j, x -> if (j == si) newScene else x })
                            save(JsonObject(r + ("scenes" to newScenes)))
                            state.recheckEpisode()
                        }) { Text("Save") } })
                }
            }
            Spacer(Modifier.height(12.dp))
            val sources = r["sources"]?.jsonObject.orEmpty()
            Text("Sources (${sources.size})", fontWeight = FontWeight.Bold)
            sources.values.forEach { v -> val so = v.jsonObject
                Text("• ${so["outlet"]?.jsonPrimitive?.content}: ${so["title"]?.jsonPrimitive?.content}", fontSize = 13.sp, color = Color.LightGray) }
        }
    }
}

@Composable
private fun FacelessPreview(state: AppState, fs: AppState.FacelessSession, rev: Int) {
    StepPage("Preview", "Hear the voice and look at the frames before the full render.",
        back = { state.updateFaceless { it.copy(step = 2) } }, next = { state.updateFaceless { it.copy(step = 4) } }, nextLabel = "Make the video",
        blockedReason = when { anyRunning(state) -> "Please wait…"; fs.voiceSec == null -> "Make the voice first"; else -> null }) {
        Working(state)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button({ state.facelessVoice() }, enabled = !anyRunning(state)) { Icon(Icons.Filled.RecordVoiceOver, null); Spacer(Modifier.width(6.dp)); Text(if (fs.voiceSec == null) "1. Make the voice" else "Make the voice again") }
            fs.voiceSec?.let { sec ->
                val ok = sec in 44.0..64.0
                Text("${"%.1f".format(sec)} s", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (ok) Green else Color(0xFFFF9B6B))
                Text(if (ok) "good length" else "should be 45-60 s: shorten or lengthen lines in the script", color = Color.Gray)
                val wav = fs.episode?.let { File(state.facelessEngine().buildDir(File(it)), "voice.wav") }
                if (wav?.exists() == true) TextButton({ openFile(wav) }) { Icon(Icons.Filled.PlayArrow, null); Text("Listen") }
            }
        }
        Spacer(Modifier.height(12.dp))
        Button({ state.facelessStills() }, enabled = !anyRunning(state) && fs.voiceSec != null) { Icon(Icons.Filled.GridView, null); Spacer(Modifier.width(6.dp)); Text("2. Preview frames") }
        fs.sheet?.let { FileImage(File(it), Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(max = 520.dp), rev, crop = false) }
        Spacer(Modifier.height(8.dp))
        Tip("Look for text cut off at the edges or overlapping the captions. Fix the script if needed, then preview again.")
    }
}

@Composable
private fun FacelessMake(state: AppState, fs: AppState.FacelessSession) {
    val settings by state.settings.collectAsState()
    StepPage("Make the video", "About 10 minutes. The finished Short is saved to ${settings.facelessOutput}.",
        back = { state.updateFaceless { it.copy(step = 3) } },
        next = { state.updateFaceless { AppState.FacelessSession(step = 1) }; state.gmode.value = GMode.HOME }, nextLabel = "Done") {
        Working(state)
        val final = fs.final?.let(::File)?.takeIf { it.exists() }
        if (final != null && !anyRunning(state)) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1F3325))) {
                Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, tint = Green, modifier = Modifier.size(36.dp)); Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) { Text("Your Short is ready!", fontSize = 20.sp, fontWeight = FontWeight.Bold); Text(final.name, color = Color.LightGray) }
                    Button({ openFile(final) }) { Icon(Icons.Filled.PlayArrow, null); Text("Watch") }
                    Spacer(Modifier.width(8.dp)); OutlinedButton({ openInExplorer(final) }) { Text("Show in folder") }
                }
            }
            Spacer(Modifier.height(10.dp))
            Tip("It's in your Google Drive upload folder. The title, description and sources are in the episode file - copy them when you upload.")
        } else if (!anyRunning(state)) {
            Button({ state.facelessRender() }, Modifier.fillMaxWidth().height(72.dp)) {
                Icon(Icons.Filled.Movie, null, Modifier.size(28.dp)); Spacer(Modifier.width(12.dp)); Text("Make my faceless Short", fontSize = 20.sp)
            }
        }
    }
}
