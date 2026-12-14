package studio.vlog.engine

import studio.vlog.model.*
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt

/**
 * Renders the vlog the way Vlog 1 was made: each segment separately (cached, so edits only redo what changed),
 * then join, two-pass loudness to -14 LUFS, optional soft music bed, faststart MP4.
 */
class Renderer(
    private val ff: Ffmpeg,
    private val faces: FaceBlur,
    private val project: Project,
    private val log: (String) -> Unit,
) {
    private val work = File(ProjectStore.workDir(File(project.folder)), "render").apply { mkdirs() }
    private val cards = File(work, "cards").apply { mkdirs() }
    private val rs = project.render
    private val H = rs.resolution
    private val W = even(H * 16.0 / 9)

    private fun even(x: Double) = (x / 2).roundToInt() * 2
    private fun s(x: Double) = Ffmpeg.s(x)

    /** [onStep] reports (step label, 0..1 within the whole job). */
    suspend fun renderVlog(output: File, onStep: (String, Float) -> Unit): File {
        val segs = project.segments
        require(segs.isNotEmpty()) { "The timeline is empty." }
        val total = segs.sumOf { it.outDuration }
        var done = 0.0
        val files = segs.mapIndexed { i, seg ->
            val clip = project.clip(seg.clipId)
            val label = "Shot ${i + 1}/${segs.size}: ${clip.id} ${s(seg.inSec)}-${s(seg.outSec)}s"
            val f = renderSegment(i, seg, clip) { p -> onStep(label, ((done + p * seg.outDuration) / total * 0.85).toFloat()) }
            done += seg.outDuration
            f
        }
        onStep("Joining shots", 0.86f)
        val list = File(work, "list.txt")
        list.writeText(files.joinToString("\n") { "file '" + it.absolutePath.replace('\\', '/').replace("'", "'\\''") + "'" })
        val joined = File(work, "joined.mp4")
        ff.run(listOf("-f", "concat", "-safe", "0", "-i", list.path, "-c", "copy", joined.path), onLog = log)

        onStep("Measuring loudness", 0.9f)
        val ln = measureLoudnorm(joined, rs.targetLufs)

        onStep("Final mix" + if (project.music.sections.isNotEmpty()) " with music" else "", 0.92f)
        output.parentFile.mkdirs()
        val (inputs, fc) = finalAudioGraph(ln, total)
        ff.run(listOf("-i", joined.path) + inputs + listOf("-filter_complex", fc, "-map", "0:v", "-map", "[aout]",
            "-c:v", "copy", "-c:a", "aac", "-b:a", "256k", "-movflags", "+faststart", output.path),
            total, { onStep("Final mix", 0.92f + it * 0.08f) }, log)
        onStep("Done", 1f)
        return output
    }

    private fun key(vararg parts: Any?): String {
        val md = MessageDigest.getInstance("SHA-1").digest(parts.joinToString("|").toByteArray())
        return md.take(8).joinToString("") { "%02x".format(it) }
    }

    private suspend fun renderSegment(i: Int, seg: Segment, clip: Clip, onProgress: (Float) -> Unit): File {
        val first = i == 0
        val last = i == project.segments.lastIndex
        val mask = if (seg.blur != BlurMode.NONE) faces.maskFile(seg).takeIf { it.exists() } else null
        if (seg.blur != BlurMode.NONE && mask == null) log("Warning: ${seg.id} has blur on but no mask yet - run Privacy first.")
        val od = seg.outDuration
        val card: Triple<File, Double, Double>? = cardFor(seg, od)
        val k = key(seg, clip.path, H, rs.crf, rs.preset, mask?.lastModified(), card?.first?.name, first, last, rs.titleLine1, rs.titleLine2, rs.endTitle)
        val out = File(work, "seg_${seg.id}_$k.mp4")
        if (out.exists() && out.length() > 0) { onProgress(1f); return out }

        val inputs = mutableListOf("-ss", s(seg.inSec), "-t", s(seg.sourceDuration), "-i", clip.path)
        var idx = 1
        val maskIdx = mask?.let { inputs += listOf("-i", it.path); idx++ }
        val cardIdx = card?.let { (f, _, cd) -> inputs += listOf("-loop", "1", "-framerate", "30000/1001", "-t", s(cd), "-i", f.path); idx++ }
        val audioIdx = if (clip.hasAudio) 0 else { inputs += listOf("-f", "lavfi", "-t", s(seg.sourceDuration), "-i", "anullsrc=r=48000:cl=stereo"); idx++ }

        val fc = mutableListOf<String>()
        val sw = even(H * clip.width.toDouble() / clip.height.coerceAtLeast(1))
        fc += "[0:v]scale=$sw:$H,setsar=1[src]"
        var cur = "src"
        if (maskIdx != null) {
            fc += "[src]split[sa][sb]"
            fc += "[sb]scale=${even(sw / 4.0)}:${even(H / 4.0)},boxblur=${(18.0 * H / 2160).roundToInt().coerceAtLeast(4)}:3,scale=$sw:$H[bl]"
            fc += "[$maskIdx:v]scale=$sw:$H,format=gray[m]"
            fc += "[bl][m]alphamerge[blm]"
            fc += "[sa][blm]overlay=format=auto[blurred]"
            cur = "blurred"
        }
        if (sw != W) {
            // vertical or odd-shaped clip inside a 16:9 vlog: blurred fill behind the sharp picture
            fc += "[$cur]split[fa][fb]"
            fc += "[fa]scale=${W / 4}:${H / 4}:force_original_aspect_ratio=increase,crop=${W / 4}:${H / 4},boxblur=12:2,eq=brightness=-0.10:saturation=0.9,scale=$W:$H[bg]"
            fc += "[bg][fb]overlay=(W-w)/2:0[filled]"
            cur = "filled"
        }
        val grade = if (clip.night) "eq=gamma=1.07:contrast=1.04:saturation=1.05" else "eq=contrast=1.05:saturation=1.06"
        val pts = if (seg.speed != 1.0) "setpts=PTS/${seg.speed}," else ""
        var fades = ""
        if (first) fades += ",fade=t=in:st=0:d=1"
        if (last) fades += ",fade=t=out:st=${s(od - 1.2)}:d=1.2"
        fc += "[$cur]$pts$grade,fps=30000/1001,format=yuv420p$fades[v1]"
        cur = "v1"
        if (cardIdx != null && card != null) {
            val (_, t0, cd) = card
            fc += "[$cardIdx:v]format=rgba,fade=t=in:st=0:d=0.6:alpha=1,fade=t=out:st=${s(cd - 0.5)}:d=0.5:alpha=1,setpts=PTS-STARTPTS+${s(t0)}/TB[c]"
            fc += "[v1][c]overlay=x=0:y=0:eof_action=pass:enable='between(t,${s(t0)},${s(t0 + cd)})'[v2]"
            cur = "v2"
        }
        val af = if (seg.speed != 1.0) "atrim=0:${s(od)},asetpts=PTS-STARTPTS,volume=0.6," else ""
        val fin = if (first) 1.0 else 0.03
        val foutD = if (last) 1.2 else 0.03
        fc += "[$audioIdx:a]${af}aresample=48000,aformat=channel_layouts=stereo,afade=t=in:d=$fin,afade=t=out:st=${s(od - foutD)}:d=$foutD[a1]"

        val tmp = File(work, out.name + ".part.mp4")
        ff.run(inputs + listOf("-filter_complex", fc.joinToString(";"), "-map", "[$cur]", "-map", "[a1]", "-t", s(od),
            "-c:v", "libx264", "-preset", rs.preset, "-crf", rs.crf.toString(), "-profile:v", "high",
            "-c:a", "aac", "-b:a", "256k", "-ar", "48000", "-video_track_timescale", "30000", tmp.path),
            od, onProgress, log)
        out.delete(); tmp.renameTo(out)
        return out
    }

    /** (png, start, duration) of the card shown on this segment, if any. */
    private fun cardFor(seg: Segment, od: Double): Triple<File, Double, Double>? {
        val label = seg.label?.trim().orEmpty()
        return when {
            label.isEmpty() -> null
            label.equals("title", true) -> {
                val f = File(cards, "title_${H}_${key(rs.titleKicker, rs.titleLine1, rs.titleLine2)}.png")
                if (!f.exists()) Cards.title(f, W, H, rs.titleKicker, rs.titleLine1, rs.titleLine2)
                Triple(f, 1.0, minOf(8.0, od - 1.5))
            }
            label.equals("end", true) -> {
                val f = File(cards, "end_${H}_${key(rs.endTitle, rs.endSubtitle)}.png")
                if (!f.exists()) Cards.end(f, W, H, rs.endTitle, rs.endSubtitle)
                val cd = minOf(6.3, od - 1.2)
                Triple(f, od - cd - 1.2, cd)
            }
            else -> {
                val f = File(cards, "label_${H}_${key(label)}.png")
                if (!f.exists()) Cards.label(f, W, H, label)
                Triple(f, 0.6, minOf(3.6, od - 0.8))
            }
        }
    }

    data class Loudnorm(val i: String, val tp: String, val lra: String, val thresh: String, val offset: String)

    private suspend fun measureLoudnorm(file: File, target: Double): Loudnorm {
        val out = ff.measure(listOf("-i", file.path, "-vn", "-af",
            "highpass=f=80,loudnorm=I=$target:TP=-1:LRA=11:print_format=json", "-f", "null", "-"))
        val json = out.substring(out.lastIndexOf('{')).substringBefore('}') + "}"
        val o = ProjectStore.json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
        fun g(k: String) = (o[k] as kotlinx.serialization.json.JsonPrimitive).content
        return Loudnorm(g("input_i"), g("input_tp"), g("input_lra"), g("input_thresh"), g("target_offset"))
    }

    private fun finalAudioGraph(ln: Loudnorm, total: Double): Pair<List<String>, String> {
        val norm = "highpass=f=80,loudnorm=I=${rs.targetLufs}:TP=-1:LRA=11:measured_I=${ln.i}:measured_TP=${ln.tp}:" +
            "measured_LRA=${ln.lra}:measured_thresh=${ln.thresh}:offset=${ln.offset}:linear=true,aresample=48000"
        val secs = project.music.sections.sortedBy { it.startSec }.filter { it.startSec < total }
        if (secs.isEmpty()) return emptyList<String>() to "[0:a]$norm[aout]"
        val cf = project.music.crossfadeSec
        val inputs = mutableListOf<String>()
        val fc = mutableListOf("[0:a]$norm[nat]")
        secs.forEachIndexed { i, m ->
            inputs += listOf("-stream_loop", "-1", "-i", m.trackPath)
            val start = if (i == 0) 0.0 else maxOf(0.0, m.startSec - cf / 2)
            val end = if (i == secs.lastIndex) total else secs[i + 1].startSec + cf / 2
            val len = end - start
            val fadeIn = if (i == 0) 1.5 else cf
            val fadeOut = if (i == secs.lastIndex) 4.0 else cf
            fc += "[${i + 1}:a]atrim=0:${s(len)},asetpts=PTS-STARTPTS,aresample=48000,aformat=channel_layouts=stereo," +
                "afade=t=in:d=${s(fadeIn)},afade=t=out:st=${s(len - fadeOut)}:d=${s(fadeOut)},adelay=${(start * 1000).roundToInt()}:all=1[m$i]"
        }
        fc += secs.indices.joinToString("") { "[m$it]" } + "amix=inputs=${secs.size}:normalize=0:duration=longest," +
            "loudnorm=I=${project.music.levelLufs}:TP=-6:LRA=7[bed]"
        fc += "[nat][bed]amix=inputs=2:normalize=0:duration=first,alimiter=limit=0.89:level=false[aout]"
        return inputs to fc.joinToString(";")
    }

    /** Cuts a 9:16 Short out of the finished (already blurred) vlog. */
    suspend fun renderShort(vlog: File, short: ShortClip, output: File, onProgress: (Float) -> Unit) {
        val dur = short.endSec - short.startSec
        val inputs = mutableListOf("-ss", s(short.startSec), "-t", s(dur), "-i", vlog.path)
        val crop = "crop=ih*9/16:ih:(iw-ih*9/16)*${s(short.cropX.coerceIn(0.0, 1.0))}:0,scale=1080:1920:flags=lanczos,setsar=1"
        val fc = mutableListOf("[0:v]$crop[v0]")
        var cur = "v0"
        if (short.hook.isNotBlank()) {
            val png = File(cards, "hook_${key(short.hook)}.png")
            if (!png.exists()) Cards.shortHook(png, short.hook)
            inputs += listOf("-loop", "1", "-framerate", "30000/1001", "-t", "3.5", "-i", png.path)
            fc += "[1:v]format=rgba,fade=t=in:st=0:d=0.3:alpha=1,fade=t=out:st=3:d=0.5:alpha=1[h]"
            fc += "[v0][h]overlay=0:0:eof_action=pass[v1]"
            cur = "v1"
        }
        fc += "[0:a]loudnorm=I=-14:TP=-1:LRA=11,aresample=48000[a]"
        output.parentFile.mkdirs()
        ff.run(inputs + listOf("-filter_complex", fc.joinToString(";"), "-map", "[$cur]", "-map", "[a]", "-t", s(dur),
            "-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", output.path), dur, onProgress, log)
    }
}
