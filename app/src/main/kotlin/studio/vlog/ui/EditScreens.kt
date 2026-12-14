package studio.vlog.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.vlog.model.*
import java.io.File

@Composable
fun ProjectScreen(state: AppState) {
    val project by state.project.collectAsState()
    val settings by state.settings.collectAsState()
    val rev by state.revision.collectAsState()
    val p = project
    if (p == null) {
        Column {
            SectionTitle("Vlog Studio", "Open the folder with your camera clips. Originals are never changed.")
            Button({ chooseFolder("Footage folder")?.let(state::openFolder) }) {
                Icon(Icons.Filled.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("Open footage folder")
            }
            if (settings.recentProjects.isNotEmpty()) {
                Spacer(Modifier.height(24.dp)); Text("Recent", fontWeight = FontWeight.Bold)
                settings.recentProjects.forEach { path ->
                    TextButton({ state.openFolder(File(path)) }) { Text(path) }
                }
            }
        }
        return
    }
    val media = remember(p.folder, rev) { runCatching { state.media(p) }.getOrNull() }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(p.name, "${p.clips.size} clips · ${mmss(p.clips.sumOf { it.durationSec })} of footage · ${p.folder}")
            Spacer(Modifier.weight(1f))
            OutlinedButton({ chooseFolder("Footage folder")?.let(state::openFolder) }) { Text("Open other folder") }
            Spacer(Modifier.width(8.dp))
            Button({ state.prepare() }) { Text("Make previews & thumbnails") }
        }
        Hint("Previews are small 540p copies used for planning and face detection. Click a thumbnail to add that moment to the cut.")
        Spacer(Modifier.height(8.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(p.clips, key = { it.id }) { clip ->
                Card {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(clip.id, fontWeight = FontWeight.Bold, color = Sun, modifier = Modifier.width(44.dp))
                            Text("${clip.fileName}  ·  ${mmss(clip.durationSec)}  ·  ${clip.width}x${clip.height}  ·  ${"%.2f".format(clip.fps)} fps",
                                Modifier.weight(1f))
                            Text("Night grade", fontSize = 13.sp)
                            Checkbox(clip.night, { v -> state.updateProject { pr -> pr.copy(clips = pr.clips.map { if (it.id == clip.id) it.copy(night = v) else it }) } })
                        }
                        val thumbs = media?.thumbs(clip).orEmpty()
                        if (thumbs.isEmpty()) Hint("No thumbnails yet.")
                        else LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(thumbs) { t ->
                                Box(Modifier.clickable {
                                    state.updateProject { pr ->
                                        val seg = Segment(state.newSegmentId(pr), clip.id, t.timeSec,
                                            minOf(t.timeSec + 8, clip.durationSec))
                                        pr.copy(segments = pr.segments + seg)
                                    }
                                    state.message.value = "Added ${clip.id} at ${mmss(t.timeSec)} to the cut (8 s). Adjust it in Cut."
                                }) {
                                    FileImage(t.file, Modifier.size(160.dp, 90.dp), rev)
                                    Text(mmss(t.timeSec), fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomStart).padding(3.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CutScreen(state: AppState) {
    val p = state.project.collectAsState().value ?: return
    val rev by state.revision.collectAsState()
    val media = remember(p.folder, rev) { runCatching { state.media(p) }.getOrNull() }
    var brief by remember { mutableStateOf("Daily life of a father, ASMR POV, no talking") }
    var minutes by remember { mutableStateOf(10.0) }
    val starts = p.segmentStarts()
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("Cut", "${p.segments.size} shots · ${mmss(p.totalDuration)} total")
            Spacer(Modifier.weight(1f))
            OutlinedButton({
                state.updateProject { pr ->
                    val c = pr.clips.firstOrNull() ?: return@updateProject pr
                    pr.copy(segments = pr.segments + Segment(state.newSegmentId(pr), c.id, 0.0, minOf(8.0, c.durationSec)))
                }
            }) { Icon(Icons.Filled.Add, null); Text("Add shot") }
        }
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, null, tint = Sun); Spacer(Modifier.width(8.dp))
                OutlinedTextField(brief, { brief = it }, label = { Text("What is this vlog about?") }, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                NumberField("Minutes", minutes) { minutes = it }
                Spacer(Modifier.width(8.dp))
                Button({ state.suggestCut(brief, minutes) }) { Text("Suggest cut with Claude") }
            }
        }
        Hint("Claude looks at thumbnails of every clip and proposes shots, labels, blur and Shorts. It replaces the current cut. Needs previews first.")
        Spacer(Modifier.height(10.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(p.segments, key = { _, s -> s.id }) { i, seg ->
                SegmentRow(state, p, i, seg, starts[i], media)
            }
        }
    }
}

@Composable
private fun SegmentRow(state: AppState, p: Project, i: Int, seg: Segment, startOnTimeline: Double, media: studio.vlog.engine.Media?) {
    fun edit(f: (Segment) -> Segment) = state.updateProject { pr -> pr.copy(segments = pr.segments.map { if (it.id == seg.id) f(it) else it }) }
    fun move(d: Int) = state.updateProject { pr ->
        val l = pr.segments.toMutableList(); val j = (i + d).coerceIn(0, l.lastIndex)
        l.add(j, l.removeAt(i)); pr.copy(segments = l)
    }
    val clip = p.clips.firstOrNull { it.id == seg.clipId }
    val thumb = clip?.let { c -> media?.thumbs(c)?.minByOrNull { kotlin.math.abs(it.timeSec - seg.inSec) }?.file }
    Card {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${i + 1}", Modifier.width(28.dp), fontWeight = FontWeight.Bold)
            FileImage(thumb, Modifier.size(128.dp, 72.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.width(70.dp)) {
                Text(seg.clipId, color = Sun, fontWeight = FontWeight.Bold)
                Text(mmss(startOnTimeline), fontSize = 12.sp, color = Color.Gray)
            }
            var clipMenu by remember { mutableStateOf(false) }
            Box {
                TextButton({ clipMenu = true }) { Text("Clip") }
                DropdownMenu(clipMenu, { clipMenu = false }) {
                    p.clips.forEach { c -> DropdownMenuItem({ Text("${c.id}  ${c.fileName}") }, { clipMenu = false; edit { it.copy(clipId = c.id) } }) }
                }
            }
            NumberField("In (s)", seg.inSec) { v -> edit { it.copy(inSec = v) } }
            Spacer(Modifier.width(6.dp))
            NumberField("Out (s)", seg.outSec) { v -> edit { it.copy(outSec = v) } }
            Spacer(Modifier.width(6.dp))
            NumberField("Speed", seg.speed, Modifier.width(80.dp)) { v -> if (v > 0) edit { it.copy(speed = v) } }
            Spacer(Modifier.width(6.dp))
            OutlinedTextField(seg.label.orEmpty(), { v -> edit { it.copy(label = v.ifBlank { null }) } },
                label = { Text("Card / label") }, singleLine = true, modifier = Modifier.width(150.dp))
            Spacer(Modifier.width(6.dp))
            OutlinedTextField(seg.chapter.orEmpty(), { v -> edit { it.copy(chapter = v.ifBlank { null }) } },
                label = { Text("Chapter") }, singleLine = true, modifier = Modifier.width(150.dp))
            Spacer(Modifier.width(6.dp))
            FilterChip(seg.blur != BlurMode.NONE, {
                edit { it.copy(blur = when (it.blur) { BlurMode.NONE -> BlurMode.ALL; BlurMode.ALL -> BlurMode.ALL_BUT_DAD; BlurMode.ALL_BUT_DAD -> BlurMode.NONE }) }
            }, label = { Text(when (seg.blur) { BlurMode.NONE -> "No blur"; BlurMode.ALL -> "Blur faces"; BlurMode.ALL_BUT_DAD -> "Blur, keep me" }) })
            Spacer(Modifier.weight(1f))
            Text("${"%.1f".format(seg.outDuration)} s", fontSize = 12.sp)
            IconButton({ move(-1) }) { Icon(Icons.Filled.ArrowUpward, "Up") }
            IconButton({ move(1) }) { Icon(Icons.Filled.ArrowDownward, "Down") }
            IconButton({ state.updateProject { pr -> pr.copy(segments = pr.segments.filterNot { it.id == seg.id }) } }) {
                Icon(Icons.Filled.Delete, "Remove")
            }
        }
        seg.note?.takeIf { it.isNotBlank() }?.let { Text("Why: $it", Modifier.padding(start = 44.dp, bottom = 6.dp), fontSize = 12.sp, color = Color.Gray) }
    }
}
