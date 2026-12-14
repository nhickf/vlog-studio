package studio.vlog.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.vlog.engine.Ffmpeg
import studio.vlog.model.*
import java.io.File

/** The guided, one-question-at-a-time mode. Default for everyone; Advanced shows the full tool screens. */
enum class WStep(val title: String, val icon: ImageVector) {
    CLIPS("Clips", Icons.Filled.VideoLibrary),
    STORY("Story", Icons.Filled.AutoAwesome),
    SHOTS("Shots", Icons.Filled.ViewList),
    PRIVACY("Privacy", Icons.Filled.Face),
    MUSIC("Music", Icons.Filled.MusicNote),
    MAKE("Make video", Icons.Filled.Movie),
    SHARE("Share", Icons.Filled.Upload),
}

private val Green = Color(0xFF7BD88F)
internal val Warm = Color(0xFF2B2618)

@Composable
fun GuidedMode(state: AppState) {
    val project by state.project.collectAsState()
    val p = project
    Column(Modifier.fillMaxSize()) {
        if (p == null) { WelcomeStep(state); return@Column }
        val step = WStep.entries[p.wizardStep.coerceIn(0, WStep.entries.lastIndex)]
        fun go(s: WStep) = state.updateProject { it.copy(wizardStep = s.ordinal) }
        Stepper(step) { go(it) }
        Spacer(Modifier.height(16.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (step) {
                WStep.CLIPS -> ClipsStep(state, p) { go(WStep.STORY) }
                WStep.STORY -> StoryStep(state, p, back = { go(WStep.CLIPS) }) { go(WStep.SHOTS) }
                WStep.SHOTS -> ShotsStep(state, p, back = { go(WStep.STORY) }) { go(WStep.PRIVACY) }
                WStep.PRIVACY -> PrivacyStep(state, p, back = { go(WStep.SHOTS) }) { go(WStep.MUSIC) }
                WStep.MUSIC -> MusicStep(state, p, back = { go(WStep.PRIVACY) }) { go(WStep.MAKE) }
                WStep.MAKE -> MakeStep(state, p, back = { go(WStep.MUSIC) }) { go(WStep.SHARE) }
                WStep.SHARE -> ShareStep(state, p, back = { go(WStep.MAKE) })
            }
        }
    }
}

// ---------- building blocks ----------

@Composable
private fun Stepper(current: WStep, onClick: (WStep) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        WStep.entries.forEachIndexed { i, s ->
            val done = s.ordinal < current.ordinal
            val now = s == current
            Row(Modifier.clip(RoundedCornerShape(20.dp)).clickable(enabled = done) { onClick(s) }.padding(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(30.dp).clip(CircleShape).background(when { now -> Sun; done -> Green; else -> Color(0xFF3A3A3A) }),
                    contentAlignment = Alignment.Center) {
                    if (done) Icon(Icons.Filled.Check, null, tint = Ink, modifier = Modifier.size(18.dp))
                    else Text("${i + 1}", color = if (now) Ink else Color.LightGray, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(6.dp))
                Text(s.title, fontWeight = if (now) FontWeight.Bold else FontWeight.Normal, color = if (now) Color.White else Color.Gray, fontSize = 14.sp)
            }
            if (i < WStep.entries.lastIndex) Box(Modifier.weight(1f).height(2.dp).background(if (done) Green else Color(0xFF3A3A3A)))
        }
    }
}

/** Title + one-line explanation + content + Back/Next bar. [blockedReason] explains why Next is disabled. */
@Composable
internal fun StepPage(
    title: String, subtitle: String,
    back: (() -> Unit)?, next: (() -> Unit)?, nextLabel: String = "Next",
    blockedReason: String? = null, scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().let { if (scroll) it.verticalScroll(rememberScrollState()) else it }) {
            Text(title, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(4.dp))
            Text(subtitle, color = Color.LightGray, fontSize = 16.sp)
            Spacer(Modifier.height(18.dp))
            content()
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) OutlinedButton(back, contentPadding = PaddingValues(20.dp, 12.dp)) { Icon(Icons.Filled.ArrowBack, null); Spacer(Modifier.width(6.dp)); Text("Back") }
            Spacer(Modifier.weight(1f))
            if (blockedReason != null) { Text(blockedReason, color = Color.Gray, fontSize = 13.sp); Spacer(Modifier.width(12.dp)) }
            if (next != null) Button(next, enabled = blockedReason == null, contentPadding = PaddingValues(28.dp, 14.dp)) {
                Text(nextLabel, fontSize = 17.sp); Spacer(Modifier.width(6.dp)); Icon(Icons.Filled.ArrowForward, null)
            }
        }
    }
}

/** A big tappable choice card. */
@Composable
internal fun Choice(icon: ImageVector, title: String, text: String, selected: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Card(modifier.clickable(enabled = enabled, onClick = onClick),
        border = if (selected) BorderStroke(2.dp, Sun) else BorderStroke(1.dp, Color(0xFF3A3A3A)),
        colors = CardDefaults.cardColors(containerColor = if (selected) Warm else MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(18.dp).heightIn(min = 120.dp)) {
            Icon(icon, null, tint = if (enabled) Sun else Color.Gray, modifier = Modifier.size(32.dp))
            Spacer(Modifier.height(8.dp))
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = if (enabled) Color.White else Color.Gray)
            Text(text, fontSize = 13.sp, color = Color.Gray)
        }
    }
}

/** Shows the running job in plain words, or nothing. */
@Composable
internal fun Working(state: AppState) {
    val jobs by state.jobs.collectAsState()
    val j = jobs.firstOrNull { it.status == JobStatus.RUNNING } ?: return
    Card(colors = CardDefaults.cardColors(containerColor = Warm)) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp); Spacer(Modifier.width(12.dp))
                Text(j.title, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                Text("${(j.progress * 100).toInt()}%", fontWeight = FontWeight.Bold, color = Sun)
                Spacer(Modifier.width(12.dp)); TextButton({ state.cancel(j.id) }) { Text("Cancel") }
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator({ j.progress }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
            Text(j.step, fontSize = 13.sp, color = Color.Gray, modifier = Modifier.padding(top = 6.dp))
        }
    }
    Spacer(Modifier.height(14.dp))
}

@Composable
internal fun Tip(text: String) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF26313A)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Lightbulb, null, tint = Color(0xFF8EC9FF)); Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 14.sp)
    }
}

internal fun anyRunning(state: AppState) = state.jobs.value.any { it.status == JobStatus.RUNNING }

// ---------- 0. welcome ----------

@Composable
private fun WelcomeStep(state: AppState) {
    val settings by state.settings.collectAsState()
    val jobs by state.jobs.collectAsState()
    val ffFound = remember(settings.ffmpegPath, jobs) { Ffmpeg.locate(settings.ffmpegPath) != null }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(40.dp))
        Icon(Icons.Filled.Movie, null, tint = Sun, modifier = Modifier.size(64.dp))
        Text("Let's make a video", fontSize = 38.sp, fontWeight = FontWeight.ExtraBold)
        Text("Seven easy steps. Your original clips are never changed.", color = Color.LightGray, fontSize = 17.sp)
        Spacer(Modifier.height(28.dp))
        Column(Modifier.widthIn(max = 720.dp)) {
            Working(state)
            if (!ffFound) {
                Card(colors = CardDefaults.cardColors(containerColor = Warm)) {
                    Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("First, one-time setup", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text("Vlog Studio needs a free video engine called ffmpeg.", color = Color.LightGray)
                        }
                        Button({ state.installFfmpeg() }, enabled = jobs.none { it.status == JobStatus.RUNNING }) { Text("Install it") }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            Button({ chooseFolder("Choose the folder with your clips")?.let { state.openFolder(it) } }, enabled = ffFound,
                modifier = Modifier.fillMaxWidth().height(72.dp)) {
                Icon(Icons.Filled.FolderOpen, null, Modifier.size(28.dp)); Spacer(Modifier.width(12.dp))
                Text("Choose your clips folder", fontSize = 20.sp)
            }
            Spacer(Modifier.height(12.dp))
            Tip("Put all the clips for one video in one folder, straight from your camera or phone.")
            if (settings.recentProjects.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                Text("Continue a video", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                settings.recentProjects.forEach { path ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = ffFound) { state.openFolder(File(path)) }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.VideoLibrary, null, tint = Sun); Spacer(Modifier.width(10.dp))
                        Text(File(path).name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        Icon(Icons.Filled.ChevronRight, null)
                    }
                }
            }
        }
    }
}

// ---------- 1. clips ----------

@Composable
private fun ClipsStep(state: AppState, p: Project, next: () -> Unit) {
    val rev by state.revision.collectAsState()
    val jobs by state.jobs.collectAsState()
    val ready = remember(p, rev, jobs) { state.previewsReady(p) }
    val media = remember(p.folder, rev) { runCatching { state.media(p) }.getOrNull() }
    StepPage("Your clips", "${p.clips.size} clips · ${mmss(p.clips.sumOf { it.durationSec })} of footage in ${p.name}",
        back = { state.project.value = null }, next = next,
        blockedReason = when { ready -> null; anyRunning(state) -> "Getting your clips ready…"; else -> "Clips need preparing first" }) {
        Working(state)
        if (!ready && !anyRunning(state)) {
            Button({ state.prepare() }) { Text("Get clips ready") }; Spacer(Modifier.height(12.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            p.clips.take(8).forEach { c ->
                Column(Modifier.weight(1f)) {
                    FileImage(media?.thumbs(c)?.getOrNull(1)?.file ?: media?.thumbs(c)?.firstOrNull()?.file,
                        Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(8.dp)), rev)
                    Text("${c.id} · ${mmss(c.durationSec)}", fontSize = 13.sp)
                }
            }
        }
        if (p.clips.size > 8) Hint("…and ${p.clips.size - 8} more")
        Spacer(Modifier.height(16.dp))
        Tip("Night clips look better with a softer, brighter grade: tick them in Advanced → Footage (optional).")
    }
}

// ---------- 2. story ----------

@Composable
private fun StoryStep(state: AppState, p: Project, back: () -> Unit, next: () -> Unit) {
    val settings by state.settings.collectAsState()
    var brief by remember { mutableStateOf("A quiet day in my life as a dad, POV, natural sounds") }
    var minutes by remember { mutableStateOf(10.0) }
    var mode by remember { mutableStateOf(if (settings.anthropicApiKey.isNotBlank()) "claude" else "self") }
    var picks by remember { mutableStateOf<Map<String, Set<Double>>>(emptyMap()) }
    val rev by state.revision.collectAsState()
    val media = remember(p.folder, rev) { runCatching { state.media(p) }.getOrNull() }
    val picked = picks.values.sumOf { it.size }
    StepPage("What's the video about?", "Tell the story in one line, then choose who picks the best moments.",
        back = back,
        next = {
            if (mode == "claude") state.suggestCutThen(brief, minutes, next)
            else { state.cutFromPicks(picks); next() }
        },
        nextLabel = if (mode == "claude") "Pick moments for me" else "Use these $picked moments",
        blockedReason = when {
            anyRunning(state) -> "Please wait…"
            mode == "claude" && settings.anthropicApiKey.isBlank() -> "Add a Claude key, or pick yourself"
            mode == "self" && picked == 0 -> "Tap the moments you want to keep"
            else -> null
        }) {
        Working(state)
        OutlinedTextField(brief, { brief = it }, label = { Text("This video is about…") }, modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(fontSize = 18.sp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            listOf("A quiet day in my life as a dad, POV, natural sounds", "Sunday family trip", "Motorcycle ride, scenery", "Car drive vlog, relaxed")
                .forEach { ex -> AssistChip({ brief = ex }, label = { Text(ex, maxLines = 1) }) }
        }
        Spacer(Modifier.height(14.dp))
        Text("How long?", fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(4.0 to "Short · 3-5 min", 10.0 to "Medium · 8-12 min", 17.0 to "Long · 15-20 min").forEach { (m, n) ->
                FilterChip(minutes == m, { minutes = m }, label = { Text(n) })
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Choice(Icons.Filled.AutoAwesome, "Pick the moments for me", "Claude watches thumbnails of every clip and builds the story. You can change it after.",
                mode == "claude", Modifier.weight(1f)) { mode = "claude" }
            Choice(Icons.Filled.TouchApp, "I'll pick them myself", "Tap the moments you like. Each tap keeps about 4 seconds; neighbours join up.",
                mode == "self", Modifier.weight(1f)) { mode = "self" }
        }
        Spacer(Modifier.height(14.dp))
        if (mode == "claude" && settings.anthropicApiKey.isBlank()) {
            OutlinedTextField("", { state.saveSettings(settings.copy(anthropicApiKey = it.trim())) },
                label = { Text("Paste your Claude API key (from console.anthropic.com)") }, visualTransformation = PasswordVisualTransformation(),
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Hint("Only small thumbnail pictures are sent, never your videos.")
        }
        if (mode == "self") {
            Text("Tap to keep · $picked moments · about ${mmss(picked * 4.0)}", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            p.clips.forEach { clip ->
                val thumbs = media?.thumbs(clip).orEmpty()
                Text("${clip.id} · ${mmss(clip.durationSec)}", color = Color.Gray, fontSize = 13.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                    items(thumbs) { t ->
                        val on = picks[clip.id]?.contains(t.timeSec) == true
                        Box(Modifier.clip(RoundedCornerShape(6.dp)).border(if (on) 3.dp else 0.dp, if (on) Sun else Color.Transparent, RoundedCornerShape(6.dp))
                            .clickable {
                                val cur = picks[clip.id].orEmpty()
                                picks = picks + (clip.id to if (on) cur - t.timeSec else cur + t.timeSec)
                            }) {
                            FileImage(t.file, Modifier.size(150.dp, 84.dp), rev)
                            if (on) Icon(Icons.Filled.CheckCircle, null, tint = Sun, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
                        }
                    }
                }
            }
        }
    }
}

// ---------- 3. shots ----------

@Composable
private fun ShotsStep(state: AppState, p: Project, back: () -> Unit, next: () -> Unit) {
    val rev by state.revision.collectAsState()
    val media = remember(p.folder, rev) { runCatching { state.media(p) }.getOrNull() }
    fun edit(id: String, f: (Segment) -> Segment) = state.updateProject { pr -> pr.copy(segments = pr.segments.map { if (it.id == id) f(it) else it }) }
    StepPage("Check your story", "${p.segments.size} shots · your video is ${mmss(p.totalDuration)} long. Remove or move anything you don't like.",
        back = back, next = next, blockedReason = if (p.segments.isEmpty()) "Add at least one shot" else null, scroll = false) {
        Tip("Shots play top to bottom. Use + / − to make a shot a little longer or shorter.")
        Spacer(Modifier.height(10.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            itemsIndexed(p.segments, key = { _, s -> s.id }) { i, seg ->
                val clip = p.clips.firstOrNull { it.id == seg.clipId }
                val thumb = clip?.let { c -> media?.thumbs(c)?.minByOrNull { kotlin.math.abs(it.timeSec - seg.inSec - 1) }?.file }
                Card {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}", Modifier.width(30.dp), fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Sun)
                        FileImage(thumb, Modifier.size(160.dp, 90.dp).clip(RoundedCornerShape(6.dp)), rev)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            val tag = when {
                                seg.label.equals("title", true) -> "Opening with title"
                                seg.label.equals("end", true) -> "Ending"
                                !seg.label.isNullOrBlank() -> seg.label!!.lowercase().replaceFirstChar { it.uppercase() }
                                else -> null
                            }
                            Text(tag ?: "Shot", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text("${"%.0f".format(seg.outDuration)} seconds" + (if (seg.speed > 1) " · sped up ${fmt(seg.speed)}×" else ""), color = Color.Gray)
                            seg.note?.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 12.sp, color = Color.Gray, maxLines = 1) }
                        }
                        OutlinedButton({ edit(seg.id) { it.copy(outSec = maxOf(it.inSec + 1, it.outSec - 2)) } }) { Text("−") }
                        Spacer(Modifier.width(4.dp))
                        OutlinedButton({ edit(seg.id) { it.copy(outSec = minOf(clip?.durationSec ?: it.outSec, it.outSec + 2)) } }) { Text("+") }
                        Spacer(Modifier.width(8.dp))
                        IconButton({ state.updateProject { pr -> val l = pr.segments.toMutableList(); if (i > 0) l.add(i - 1, l.removeAt(i)); pr.copy(segments = l) } }) { Icon(Icons.Filled.ArrowUpward, "Move up") }
                        IconButton({ state.updateProject { pr -> val l = pr.segments.toMutableList(); if (i < l.lastIndex) l.add(i + 1, l.removeAt(i)); pr.copy(segments = l) } }) { Icon(Icons.Filled.ArrowDownward, "Move down") }
                        IconButton({ state.updateProject { pr -> pr.copy(segments = pr.segments.filterNot { it.id == seg.id }) } }) { Icon(Icons.Filled.Delete, "Remove", tint = Color(0xFFFF8A80)) }
                    }
                }
            }
        }
    }
}

// ---------- 4. privacy ----------

@Composable
private fun PrivacyStep(state: AppState, p: Project, back: () -> Unit, next: () -> Unit) {
    val rev by state.revision.collectAsState()
    val jobs by state.jobs.collectAsState()
    val blurSegs = p.segments.filter { it.blur != BlurMode.NONE }
    val faces = remember(p.folder) { runCatching { state.faces(p) }.getOrNull() }
    val masksReady = remember(p, rev, jobs) { faces != null && blurSegs.all { faces.maskFile(it).exists() } }
    val choice = when {
        blurSegs.isEmpty() -> "none"
        blurSegs.all { it.blur == BlurMode.ALL_BUT_DAD } -> "keepme"
        else -> "all"
    }
    StepPage("Hide faces?", "Blur kids' and other people's faces so they can't be recognized.",
        back = back,
        next = { if (blurSegs.isNotEmpty()) state.buildBlur(onlyMasks = true); next() },
        blockedReason = when {
            anyRunning(state) -> "Finding faces…"
            blurSegs.isNotEmpty() && !masksReady -> "Press Find faces first"
            else -> null
        }) {
        Working(state)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Choice(Icons.Filled.Visibility, "Don't blur", "Nobody's face is blurred.", choice == "none", Modifier.weight(1f)) { state.setBlurForAll(BlurMode.NONE) }
            Choice(Icons.Filled.Face, "Blur others, keep me", "Blurs kids and strangers, but not you when you film yourself.", choice == "keepme", Modifier.weight(1f)) { state.setBlurForAll(BlurMode.ALL_BUT_DAD) }
            Choice(Icons.Filled.FaceRetouchingOff, "Blur everyone", "Every face that stays on screen is blurred.", choice == "all", Modifier.weight(1f)) { state.setBlurForAll(BlurMode.ALL) }
        }
        if (blurSegs.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button({ state.buildBlur() }, enabled = !anyRunning(state)) { Icon(Icons.Filled.Search, null); Spacer(Modifier.width(6.dp)); Text(if (masksReady) "Find faces again" else "Find faces") }
                Spacer(Modifier.width(12.dp))
                if (masksReady) Text("✓ Faces found", color = Green)
            }
            if (masksReady) {
                Spacer(Modifier.height(10.dp))
                Tip("Red = blurred. If something red isn't a face (a wall, a plant), tap that picture to remove the blur there.")
                Spacer(Modifier.height(10.dp))
                blurSegs.forEach { seg -> BlurReviewRow(state, p, seg, rev); Spacer(Modifier.height(10.dp)) }
            }
        }
    }
}

// ---------- 5. music ----------

@Composable
private fun MusicStep(state: AppState, p: Project, back: () -> Unit, next: () -> Unit) {
    val m = p.music
    val track = m.sections.firstOrNull()?.trackPath?.takeIf { it.isNotBlank() }
    StepPage("Add music?", "Soft music under your natural sounds. Use songs you're allowed to use, like the free YouTube Audio Library.",
        back = back, next = next) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Choice(Icons.Filled.VolumeOff, "No music", "Only the real sounds. Great for ASMR.", track == null, Modifier.weight(1f)) {
                state.updateProject { it.copy(music = it.music.copy(sections = emptyList())) }
            }
            Choice(Icons.Filled.LibraryMusic, if (track == null) "Choose a song" else File(track).nameWithoutExtension,
                if (track == null) "Pick an MP3 from your computer. It repeats if the video is longer." else "Tap to choose a different song.",
                track != null, Modifier.weight(1f)) {
                chooseFile("Choose a song", "mp3", "wav", "m4a", "flac")?.let { f ->
                    state.updateProject { it.copy(music = it.music.copy(sections = listOf(MusicSection(f.path, 0.0, f.nameWithoutExtension)))) }
                }
            }
        }
        if (track != null) {
            Spacer(Modifier.height(16.dp))
            Text("How loud?", fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(-28.0 to "Soft (recommended)", -24.0 to "Medium", -20.0 to "Louder").forEach { (l, n) ->
                    FilterChip(m.levelLufs == l, { state.updateProject { it.copy(music = it.music.copy(levelLufs = l)) } }, label = { Text(n) })
                }
            }
            Spacer(Modifier.height(10.dp))
            Tip("Want different songs for morning, sunset and night? Use Advanced → Music.")
        }
    }
}

// ---------- 6. make ----------

@Composable
private fun MakeStep(state: AppState, p: Project, back: () -> Unit, next: () -> Unit) {
    val jobs by state.jobs.collectAsState()
    val rev by state.revision.collectAsState()
    val r = p.render
    val vlog = p.lastRender?.let(::File)?.takeIf { it.exists() }
    val running = jobs.any { it.status == JobStatus.RUNNING }
    val fresh = remember(p, rev, jobs) {
        vlog != null && vlog.lastModified() >= File(p.folder, ".vlogstudio/project.json").lastModified() - 5_000
    }
    // rough estimate from Vlog 1 on a Ryzen 5000: ~2x real time for 4K, ~0.8x for 1080p
    val estMin = (p.totalDuration * (if (r.resolution >= 2160) 2.0 else 0.8) / 60).let { maxOf(1.0, it) }
    fun edit(f: (RenderSettings) -> RenderSettings) = state.updateProject { it.copy(render = f(it.render)) }
    StepPage("Make your video", "Pick the quality and the opening title, then press Make.",
        back = back, next = next, nextLabel = "Shorts & upload",
        blockedReason = when { running -> "Making your video…"; !fresh -> "Make the video first"; else -> null }) {
        Working(state)
        Text("Quality", fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Choice(Icons.Filled.Speed, "Fast · 1080p", "Good for most viewers. Quicker to make and upload.", r.resolution == 1080, Modifier.weight(1f)) { edit { it.copy(resolution = 1080) } }
            Choice(Icons.Filled.HighQuality, "Best · 4K", "Sharpest picture. Takes longer.", r.resolution == 2160, Modifier.weight(1f)) { edit { it.copy(resolution = 2160) } }
        }
        Spacer(Modifier.height(16.dp))
        Text("Opening title", fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(r.titleLine1, { v -> edit { it.copy(titleLine1 = v) } }, label = { Text("Line 1") }, modifier = Modifier.weight(1f))
            OutlinedTextField(r.titleLine2, { v -> edit { it.copy(titleLine2 = v) } }, label = { Text("Line 2") }, modifier = Modifier.weight(1f))
            OutlinedTextField(r.titleKicker, { v -> edit { it.copy(titleKicker = v) } }, label = { Text("Small text above") }, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(20.dp))
        if (fresh && vlog != null && !running) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1F3325))) {
                Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, tint = Green, modifier = Modifier.size(36.dp)); Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Your video is ready!", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(vlog.name, color = Color.LightGray)
                    }
                    Button({ openFile(vlog) }) { Icon(Icons.Filled.PlayArrow, null); Text("Watch") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton({ openInExplorer(vlog) }) { Text("Show in folder") }
                }
            }
            Spacer(Modifier.height(10.dp))
            TextButton({ state.renderVlog() }) { Text("Make it again") }
        } else if (!running) {
            Button({ state.renderVlog() }, modifier = Modifier.fillMaxWidth().height(72.dp)) {
                Icon(Icons.Filled.Movie, null, Modifier.size(28.dp)); Spacer(Modifier.width(12.dp))
                Text(if (vlog != null) "Make it again with my changes" else "Make my video", fontSize = 20.sp)
            }
            Spacer(Modifier.height(8.dp))
            Hint("About ${estMin.toInt()} minutes on your PC. You can leave the app open and do something else.")
        }
    }
}

// ---------- 7. share ----------

@Composable
private fun ShareStep(state: AppState, p: Project, back: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val jobs by state.jobs.collectAsState()
    val running = jobs.any { it.status == JobStatus.RUNNING }
    var thumb by remember { mutableStateOf<File?>(null) }
    val shortsDir = state.shortsFolder(p)
    val made = shortsDir.listFiles { f -> f.extension == "mp4" }?.size ?: 0
    StepPage("Share it", "Make Shorts for TikTok, Reels and YouTube Shorts, and copy your YouTube details.",
        back = back, next = { state.updateProject { it.copy(wizardStep = 0) }; state.project.value = null }, nextLabel = "Finish") {
        Working(state)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Card(Modifier.weight(1f)) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Filled.Smartphone, null, tint = Sun); Spacer(Modifier.width(8.dp)); Text("Shorts & Reels", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.height(8.dp))
                    if (p.shorts.isEmpty()) {
                        Hint("No Shorts suggested yet. Add one from the best part of your video:")
                        Button({ state.updateProject { it.copy(shorts = listOf(ShortClip("short1", 15.0, 45.0, hook = "A quiet day as a dad"))) } }) { Text("Add a Short") }
                    }
                    p.shorts.forEachIndexed { i, sh ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                            Text("${i + 1}.", Modifier.width(24.dp))
                            OutlinedTextField(sh.hook, { v -> state.updateProject { pr -> pr.copy(shorts = pr.shorts.mapIndexed { j, s -> if (j == i) s.copy(hook = v) else s }) } },
                                label = { Text("Text on screen · ${mmss(sh.startSec)}-${mmss(sh.endSec)}") }, singleLine = true, modifier = Modifier.weight(1f))
                            IconButton({ state.updateProject { pr -> pr.copy(shorts = pr.shorts.filterIndexed { j, _ -> j != i }) } }) { Icon(Icons.Filled.Close, "Remove") }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button({ state.renderShorts() }, enabled = !running && p.shorts.isNotEmpty() && p.lastRender != null) { Text("Make ${p.shorts.size} Shorts") }
                        Spacer(Modifier.width(8.dp))
                        if (made > 0) OutlinedButton({ openInExplorer(shortsDir) }) { Text("Open Shorts ($made)") }
                    }
                    Hint("Adjust timing or framing in Advanced → Shorts.")
                }
            }
            Card(Modifier.weight(1f)) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Filled.Upload, null, tint = Sun); Spacer(Modifier.width(8.dp)); Text("YouTube", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(p.publish.title, { v -> state.updateProject { it.copy(publish = it.publish.copy(title = v)) } }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth())
                    Row {
                        TextButton({ clipboard.setText(AnnotatedString(p.publish.title)) }) { Icon(Icons.Filled.ContentCopy, null); Text(" Title") }
                        TextButton({
                            val desc = p.publish.description.ifBlank { studio.vlog.engine.Publish.description(p, "A quiet day, filmed POV. Headphones on. 🎧") }
                            clipboard.setText(AnnotatedString(desc))
                        }) { Icon(Icons.Filled.ContentCopy, null); Text(" Description + chapters") }
                        TextButton({ clipboard.setText(AnnotatedString(p.publish.tags)) }) { Icon(Icons.Filled.ContentCopy, null); Text(" Tags") }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton({ state.makeThumbnail(5.0, listOf("DAD LIFE"), "ASMR · POV") { thumb = it } }, enabled = !running && p.lastRender != null) { Text("Make thumbnail") }
                        Spacer(Modifier.width(8.dp))
                        Button({ runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI("https://studio.youtube.com")) } }) { Text("Open YouTube Studio") }
                    }
                    thumb?.let { FileImage(it, Modifier.padding(top = 8.dp).size(320.dp, 180.dp), crop = false) }
                }
            }
        }
    }
}
