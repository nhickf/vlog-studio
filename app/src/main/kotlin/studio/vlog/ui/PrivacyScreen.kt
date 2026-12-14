package studio.vlog.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.vlog.engine.FaceScan
import studio.vlog.engine.Ffmpeg
import studio.vlog.model.*

@Composable
fun PrivacyScreen(state: AppState) {
    val p = state.project.collectAsState().value ?: return
    val rev by state.revision.collectAsState()
    val segs = p.segments.filter { it.blur != BlurMode.NONE }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("Privacy", "${segs.size} shots with face blur")
            Spacer(Modifier.weight(1f))
            OutlinedButton({ state.buildBlur(onlyMasks = true) }) { Text("Rebuild masks") }
            Spacer(Modifier.width(8.dp))
            Button({ state.buildBlur() }) { Text("Find faces & build blur") }
        }
        Hint("Red = will be blurred. Click a frame to turn blur OFF for ±1 s there (for objects or people that don't need it); click again to undo. Then Rebuild masks.")
        Spacer(Modifier.height(10.dp))
        if (segs.isEmpty()) Hint("No shot has blur turned on. Set it per shot in Cut.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(segs, key = { it.id }) { seg -> BlurReviewRow(state, p, seg, rev) }
        }
    }
}

@Composable
internal fun BlurReviewRow(state: AppState, p: Project, seg: Segment, rev: Int) {
    val clip = p.clip(seg.clipId)
    val faces = remember(p.folder) { state.faces(p) }
    val scan by produceState<FaceScan?>(null, seg.clipId, seg.inSec, seg.outSec, rev) {
        value = faces.scanFile(seg).takeIf { it.exists() }?.let { ProjectStoreJson.scan(it.readText()) }
    }
    val starts = p.segmentStarts()
    val at = starts[p.segments.indexOf(seg)]
    Card {
        Column(Modifier.padding(10.dp)) {
            Text("${seg.clipId} ${Ffmpeg.s(seg.inSec)}-${Ffmpeg.s(seg.outSec)}s  ·  at ${mmss(at)} in the vlog  ·  ${seg.blur}",
                fontWeight = FontWeight.Bold)
            val sc = scan
            if (sc == null) { Hint("Not scanned yet - press Find faces & build blur."); return@Column }
            val times = generateSequence(0.0) { it + 2.0 }.takeWhile { it < seg.sourceDuration }.toList()
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(times) { t ->
                    val off = seg.unblur.any { t in it }
                    val bmp by produceState<ImageBitmap?>(null, seg, t, rev) {
                        value = runCatching { decode(faces.reviewFrame(clip, seg, sc, t)) }.getOrNull()
                    }
                    Column(Modifier.clickable {
                        state.updateProject { pr ->
                            pr.copy(segments = pr.segments.map { s ->
                                if (s.id != seg.id) s
                                else if (off) s.copy(unblur = s.unblur.filterNot { t in it })
                                else s.copy(unblur = s.unblur + Span(maxOf(0.0, t - 1), t + 1))
                            })
                        }
                    }) {
                        ImageOrPlaceholder(bmp, Modifier.size(224.dp, 126.dp)
                            .then(if (off) Modifier.border(2.dp, Color(0xFF7BD88F)) else Modifier))
                        Text("${mmss(at + t / seg.speed)}${if (off) "  · no blur" else ""}", fontSize = 11.sp,
                            color = if (off) Color(0xFF7BD88F) else Color.Gray)
                    }
                }
            }
        }
    }
}

/** Small helper so the UI doesn't depend on serializer details. */
object ProjectStoreJson {
    fun scan(text: String): FaceScan = ProjectStore.json.decodeFromString(FaceScan.serializer(), text)
}
