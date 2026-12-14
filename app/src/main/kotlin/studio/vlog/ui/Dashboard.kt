package studio.vlog.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.vlog.engine.Ffmpeg
import studio.vlog.model.*
import java.io.File

enum class StepState { DONE, NEXT, TODO, OPTIONAL, SKIPPED }

data class StepInfo(
    val screen: Screen, val number: Int, val title: String, val icon: ImageVector,
    val state: StepState, val detail: String, val actionLabel: String, val action: () -> Unit,
)

private val Green = Color(0xFF7BD88F)

/** Works out where the project is, so the dashboard can always show one clear next step. */
fun computeSteps(state: AppState, p: Project): List<StepInfo> {
    val media = runCatching { state.media(p) }.getOrNull()
    val faces = runCatching { state.faces(p) }.getOrNull()
    val previewsDone = media != null && p.clips.isNotEmpty() && p.clips.all { media.previewOf(it).exists() && media.thumbs(it).isNotEmpty() }
    val hasCut = p.segments.isNotEmpty()
    val blurSegs = p.segments.filter { it.blur != BlurMode.NONE }
    val blurDone = blurSegs.isEmpty() || (faces != null && blurSegs.all { faces.maskFile(it).exists() })
    val musicSet = p.music.sections.any { it.trackPath.isNotBlank() }
    val vlog = p.lastRender?.let(::File)?.takeIf { it.exists() }
    val projectFile = File(p.folder, ".vlogstudio/project.json")
    val renderFresh = vlog != null && vlog.lastModified() >= projectFile.lastModified() - 5_000
    val shortsDir = state.shortsFolder(p)
    val shortsDone = p.shorts.isNotEmpty() && p.shorts.all { File(shortsDir, "${it.id}.mp4").exists() }
    val published = p.publish.title.isNotBlank()

    val raw = listOf(
        StepInfo(Screen.PROJECT, 1, "Footage", Icons.Filled.Folder,
            if (previewsDone) StepState.DONE else StepState.TODO,
            if (previewsDone) "${p.clips.size} clips ready" else "Make previews of ${p.clips.size} clips",
            "Make previews", state::prepare),
        StepInfo(Screen.CUT, 2, "Cut", Icons.Filled.ContentCut,
            if (hasCut) StepState.DONE else StepState.TODO,
            if (hasCut) "${p.segments.size} shots · ${mmss(p.totalDuration)}" else "Pick the best moments",
            "Choose shots") { state.screen.value = Screen.CUT },
        StepInfo(Screen.PRIVACY, 3, "Privacy", Icons.Filled.Face,
            when { !hasCut -> StepState.TODO; blurSegs.isEmpty() -> StepState.SKIPPED; blurDone -> StepState.DONE; else -> StepState.TODO },
            when { blurSegs.isEmpty() -> "No faces to blur"; blurDone -> "${blurSegs.size} shots blurred"; else -> "Blur faces in ${blurSegs.size} shots" },
            "Find faces") { state.buildBlur() },
        StepInfo(Screen.MUSIC, 4, "Music", Icons.Filled.MusicNote,
            if (musicSet) StepState.DONE else StepState.OPTIONAL,
            if (musicSet) "${p.music.sections.size} tracks" else "Optional soft music",
            "Add music") { state.screen.value = Screen.MUSIC },
        StepInfo(Screen.EXPORT, 5, "Export", Icons.Filled.Movie,
            when { renderFresh -> StepState.DONE; else -> StepState.TODO },
            when { renderFresh -> "Rendered ${if (p.render.resolution >= 2160) "4K" else "1080p"}"; vlog != null -> "Changed since last render"; else -> "Render the video" },
            if (vlog != null) "Render again" else "Render video", state::renderVlog),
        StepInfo(Screen.SHORTS, 6, "Shorts", Icons.Filled.Smartphone,
            when { shortsDone -> StepState.DONE; p.shorts.isEmpty() -> StepState.OPTIONAL; else -> StepState.TODO },
            when { shortsDone -> "${p.shorts.size} Shorts made"; p.shorts.isEmpty() -> "Optional 9:16 clips"; else -> "Make ${p.shorts.size} Shorts" },
            "Make Shorts", state::renderShorts),
        StepInfo(Screen.PUBLISH, 7, "Publish", Icons.Filled.Upload,
            if (published) StepState.DONE else StepState.TODO,
            if (published) "Title & description ready" else "Title, chapters, thumbnail",
            "Get YouTube details") { state.screen.value = Screen.PUBLISH },
    )
    // the first required step that isn't done is "next"
    val next = raw.indexOfFirst { it.state == StepState.TODO }
    return raw.mapIndexed { i, s -> if (i == next) s.copy(state = StepState.NEXT) else s }
}

@Composable
fun DashboardScreen(state: AppState) {
    val project by state.project.collectAsState()
    val p = project
    if (p == null) WelcomeDashboard(state) else ProjectDashboard(state, p)
}

@Composable
private fun WelcomeDashboard(state: AppState) {
    val settings by state.settings.collectAsState()
    var ffFound by remember { mutableStateOf(Ffmpeg.locate(settings.ffmpegPath) != null) }
    Column(Modifier.verticalScroll(rememberScrollState()).widthIn(max = 1100.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF2B2618))) {
            Row(Modifier.fillMaxWidth().padding(28.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Make a vlog", fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                    Spacer(Modifier.height(6.dp))
                    Text("Open the folder with today's clips. Vlog Studio makes previews, suggests a cut, blurs faces, " +
                        "adds soft music and renders your video, plus Shorts and YouTube details.", color = Color.LightGray)
                }
                Spacer(Modifier.width(24.dp))
                Button({ chooseFolder("Footage folder")?.let(state::openFolder) }, contentPadding = PaddingValues(28.dp, 18.dp)) {
                    Icon(Icons.Filled.FolderOpen, null); Spacer(Modifier.width(10.dp)); Text("Open clips folder", fontSize = 18.sp)
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Card(Modifier.weight(1f)) {
                Column(Modifier.padding(18.dp)) {
                    Text("Setup", fontSize = 18.sp, fontWeight = FontWeight.Bold); Spacer(Modifier.height(8.dp))
                    CheckRow(ffFound, "ffmpeg (video engine)", if (ffFound) null else "Install") {
                        state.screen.value = Screen.SETTINGS
                    }
                    CheckRow(settings.anthropicApiKey.isNotBlank(), "Claude API key (optional, for suggestions)",
                        if (settings.anthropicApiKey.isBlank()) "Add" else null) { state.screen.value = Screen.SETTINGS }
                    CheckRow(true, "Videos save to ${settings.outputFolder}", "Change") { state.screen.value = Screen.SETTINGS }
                    LaunchedEffect(settings.ffmpegPath) { ffFound = Ffmpeg.locate(settings.ffmpegPath) != null }
                }
            }
            Card(Modifier.weight(1f)) {
                Column(Modifier.padding(18.dp)) {
                    Text("Recent", fontSize = 18.sp, fontWeight = FontWeight.Bold); Spacer(Modifier.height(8.dp))
                    if (settings.recentProjects.isEmpty()) Hint("Your vlogs will show up here.")
                    settings.recentProjects.forEach { path ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { state.openFolder(File(path)) }.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.VideoLibrary, null, tint = Sun); Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(File(path).name, fontWeight = FontWeight.SemiBold)
                                Text(path, fontSize = 11.sp, color = Color.Gray, maxLines = 1)
                            }
                            Icon(Icons.Filled.ChevronRight, null)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckRow(ok: Boolean, text: String, action: String?, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (ok) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline, null, tint = if (ok) Green else Color(0xFFFF9B6B))
        Spacer(Modifier.width(10.dp)); Text(text, Modifier.weight(1f), fontSize = 14.sp)
        action?.let { TextButton(onAction) { Text(it) } }
    }
}

@Composable
private fun ProjectDashboard(state: AppState, p: Project) {
    val rev by state.revision.collectAsState()
    val jobs by state.jobs.collectAsState()
    val steps = remember(p, rev) { computeSteps(state, p) }
    val next = steps.firstOrNull { it.state == StepState.NEXT }
    val running = jobs.filter { it.status == JobStatus.RUNNING }
    var showAuto by remember { mutableStateOf(false) }

    Column(Modifier.verticalScroll(rememberScrollState())) {
        // header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat("${p.clips.size} clips"); Stat("${mmss(p.clips.sumOf { it.durationSec })} footage")
                    Stat("${p.segments.size} shots"); Stat("${mmss(p.totalDuration)} vlog")
                    if (p.shorts.isNotEmpty()) Stat("${p.shorts.size} Shorts")
                }
            }
            OutlinedButton({ chooseFolder("Footage folder")?.let(state::openFolder) }) { Icon(Icons.Filled.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("Open another") }
        }
        Spacer(Modifier.height(18.dp))

        // next step hero
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF2B2618))) {
            Row(Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (running.isNotEmpty()) {
                        val j = running.first()
                        Text("Working on it…", color = Sun, fontWeight = FontWeight.Bold)
                        Text(j.title, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                        Text(j.step, color = Color.LightGray)
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator({ j.progress }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
                        Text("${(j.progress * 100).toInt()}%  ·  you can keep using the app", fontSize = 12.sp, color = Color.Gray)
                    } else if (next != null) {
                        Text("NEXT STEP · ${next.number} of 7", color = Sun, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(next.title, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                        Text(next.detail, color = Color.LightGray)
                    } else {
                        Text("ALL DONE", color = Green, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("Ready to upload 🎉", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                        Text("Your video, Shorts and YouTube details are ready.", color = Color.LightGray)
                    }
                }
                Spacer(Modifier.width(20.dp))
                Column(horizontalAlignment = Alignment.End) {
                    if (running.isNotEmpty()) OutlinedButton({ state.cancel(running.first().id) }) { Text("Cancel") }
                    else if (next != null) Button(next.action, contentPadding = PaddingValues(28.dp, 16.dp)) {
                        Icon(next.icon, null); Spacer(Modifier.width(10.dp)); Text(next.actionLabel, fontSize = 18.sp)
                    } else p.lastRender?.let { File(it) }?.takeIf { it.exists() }?.let { v ->
                        Button({ openFile(v) }, contentPadding = PaddingValues(28.dp, 16.dp)) {
                            Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(10.dp)); Text("Watch video", fontSize = 18.sp)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    TextButton({ showAuto = true }, enabled = running.isEmpty()) {
                        Icon(Icons.Filled.AutoAwesome, null); Spacer(Modifier.width(6.dp)); Text("Auto-edit everything")
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))

        // the 7 steps
        Text("Steps", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            steps.forEach { s -> StepCard(s, Modifier.weight(1f)) { state.screen.value = s.screen } }
        }
        Spacer(Modifier.height(18.dp))

        // files
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val vlog = p.lastRender?.let(::File)?.takeIf { it.exists() }
            FileCard("Your video", Icons.Filled.Movie, vlog?.name ?: "Not rendered yet",
                vlog?.let { "%.1f GB".format(it.length() / 1e9) }, Modifier.weight(1f),
                if (vlog != null) listOf<Pair<String, () -> Unit>>("Watch" to { openFile(vlog) }, "Show in folder" to { openInExplorer(vlog) }) else emptyList())
            val sd = state.shortsFolder(p)
            val n = sd.listFiles { f -> f.extension == "mp4" }?.size ?: 0
            FileCard("Shorts & Reels", Icons.Filled.Smartphone, if (n > 0) "$n Shorts" else "None yet", null, Modifier.weight(1f),
                listOfNotNull<Pair<String, () -> Unit>>(if (n > 0) "Open folder" to { openInExplorer(sd) } else null, "Edit Shorts" to { state.screen.value = Screen.SHORTS }))
            FileCard("YouTube", Icons.Filled.Upload, p.publish.title.ifBlank { "No title yet" }, null, Modifier.weight(1f),
                listOf<Pair<String, () -> Unit>>("Details & thumbnail" to { state.screen.value = Screen.PUBLISH }))
        }
    }
    if (showAuto) AutoEditDialog(state, p) { showAuto = false }
}

@Composable
private fun Stat(text: String) {
    Text(text, Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xFF2E2E2E)).padding(horizontal = 10.dp, vertical = 4.dp), fontSize = 13.sp)
}

@Composable
private fun StepCard(s: StepInfo, modifier: Modifier, onClick: () -> Unit) {
    val (bg, fg) = when (s.state) {
        StepState.DONE -> Green to Ink
        StepState.NEXT -> Sun to Ink
        StepState.SKIPPED -> Color(0xFF444444) to Color.LightGray
        else -> Color(0xFF3A3A3A) to Color.White
    }
    Card(modifier.clickable(onClick = onClick),
        border = if (s.state == StepState.NEXT) androidx.compose.foundation.BorderStroke(2.dp, Sun) else null) {
        Column(Modifier.padding(12.dp).heightIn(min = 120.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
                if (s.state == StepState.DONE) Icon(Icons.Filled.Check, null, tint = fg)
                else Icon(s.icon, null, tint = fg, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text("${s.number}. ${s.title}", fontWeight = FontWeight.Bold)
            Text(s.detail, fontSize = 12.sp, color = Color.Gray, textAlign = TextAlign.Center, maxLines = 2)
            if (s.state == StepState.OPTIONAL) Text("optional", fontSize = 11.sp, color = Color.Gray)
        }
    }
}

@Composable
private fun FileCard(title: String, icon: ImageVector, main: String, sub: String?, modifier: Modifier, actions: List<Pair<String, () -> Unit>>) {
    Card(modifier) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = Sun); Spacer(Modifier.width(8.dp)); Text(title, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            Text(main, maxLines = 2); sub?.let { Text(it, fontSize = 12.sp, color = Color.Gray) }
            Row { actions.forEach { (label, f) -> TextButton(f) { Text(label) } } }
        }
    }
}

@Composable
private fun AutoEditDialog(state: AppState, p: Project, onClose: () -> Unit) {
    val settings by state.settings.collectAsState()
    var brief by remember { mutableStateOf("Daily life of a father, ASMR POV, no talking") }
    var minutes by remember { mutableStateOf(10.0) }
    var shorts by remember { mutableStateOf(true) }
    var res by remember { mutableStateOf(p.render.resolution) }
    val hasKey = settings.anthropicApiKey.isNotBlank()
    AlertDialog(
        onDismissRequest = onClose,
        icon = { Icon(Icons.Filled.AutoAwesome, null, tint = Sun) },
        title = { Text("Auto-edit everything") },
        text = {
            Column {
                Text("Vlog Studio will make previews, ask Claude for a cut, blur faces, render the video" +
                    (if (shorts) " and make Shorts" else "") + ". You can fix anything afterwards and only the changed parts re-render.",
                    fontSize = 14.sp)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(brief, { brief = it }, label = { Text("What is this vlog about?") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NumberField("Minutes", minutes) { minutes = it }
                    Spacer(Modifier.width(16.dp))
                    listOf(1080 to "1080p (faster)", 2160 to "4K").forEach { (h, n) ->
                        FilterChip(res == h, { res = h }, label = { Text(n) }); Spacer(Modifier.width(6.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(shorts, { shorts = it }); Text("Also make Shorts / Reels")
                }
                if (p.segments.isNotEmpty()) Text("This replaces your current cut (${p.segments.size} shots).", color = Color(0xFFFF9B6B), fontSize = 13.sp)
                if (!hasKey) Text("Needs a Claude API key - add it in Settings first.", color = Color(0xFFFF9B6B), fontSize = 13.sp)
            }
        },
        confirmButton = {
            Button({
                state.updateProject { it.copy(render = it.render.copy(resolution = res)) }
                state.autoEdit(brief, minutes, shorts); onClose()
            }, enabled = hasKey) { Text("Start") }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

fun openFile(f: File) { runCatching { java.awt.Desktop.getDesktop().open(f) } }
