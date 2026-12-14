package studio.vlog.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import studio.vlog.model.ProjectStore
import studio.vlog.model.ShortClip
import java.io.DataInputStream
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class ShortStyle(
    val autoFrame: Boolean = true,
    val captions: Boolean = true,
    val language: String = "auto",
    val musicPath: String? = null,
    val musicLufs: Double = -24.0,
)

/**
 * 9:16 Shorts from any landscape video: follows the action (faces > motion > detail) with a smooth moving crop,
 * word-by-word captions (faster-whisper on this PC), hook text, optional music, -14 LUFS.
 */
class ShortMaker(private val ff: Ffmpeg, private val work: File, private val log: (String) -> Unit) {
    init { work.mkdirs() }
    private fun s(x: Double) = String.format(Locale.ROOT, "%.3f", x)

    // ---------- framing ----------

    /** Crop centre (0 = left edge, 1 = right edge) once per second, smoothed. */
    suspend fun framing(video: File, start: Double, dur: Double, onProgress: (Float) -> Unit): List<Double> = withContext(Dispatchers.IO) {
        OpenCv.ensure()
        val w = 320; val h = 180; val fps = 2.0
        val det = runCatching { FaceDetectorYN.create(OpenCv.yunetModel.path, "", Size(640.0, 360.0), 0.6f, 0.3f, 50) }.getOrNull()
        val p = ProcessBuilder(ff.ffmpeg.path, "-v", "error", "-ss", s(start), "-t", s(dur), "-i", video.path,
            "-vf", "fps=$fps,scale=$w:$h", "-f", "rawvideo", "-pix_fmt", "bgr24", "-")
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val buf = ByteArray(w * h * 3)
        val frame = Mat(h, w, CvType.CV_8UC3); val gray = Mat(); val prev = Mat(); val diff = Mat()
        val gx = Mat(); val gy = Mat(); val mag = Mat(); val big = Mat(); val faces = Mat()
        val cw = (h * 9.0 / 16).roundToInt()   // crop width at this scale
        val centers = mutableListOf<Double>()
        val n = (dur * fps).toInt().coerceAtLeast(1)
        try {
            DataInputStream(p.inputStream.buffered(1 shl 18)).use { input ->
                for (k in 0 until n) {
                    try { input.readFully(buf) } catch (_: java.io.EOFException) { break }
                    frame.put(0, 0, buf)
                    Imgproc.cvtColor(frame, gray, Imgproc.COLOR_BGR2GRAY)
                    Imgproc.Sobel(gray, gx, CvType.CV_32F, 1, 0); Imgproc.Sobel(gray, gy, CvType.CV_32F, 0, 1)
                    Core.magnitude(gx, gy, mag)
                    val col = DoubleArray(w)
                    val m = FloatArray(w * h); mag.get(0, 0, m)
                    for (y in h / 6 until h * 5 / 6) for (x in 0 until w) col[x] += m[y * w + x] * 0.02
                    if (!prev.empty()) {
                        Core.absdiff(gray, prev, diff)
                        val d = ByteArray(w * h); diff.get(0, 0, d)
                        for (y in 0 until h) for (x in 0 until w) col[x] += (d[y * w + x].toInt() and 0xff) * 0.6
                    }
                    gray.copyTo(prev)
                    det?.let {
                        Imgproc.resize(frame, big, Size(640.0, 360.0)); it.detect(big, faces)
                        for (r in 0 until faces.rows()) {
                            val fx = faces.get(r, 0)[0] / 2; val fw = faces.get(r, 2)[0] / 2
                            val c = (fx + fw / 2).roundToInt().coerceIn(0, w - 1)
                            for (x in (c - 12).coerceAtLeast(0)..(c + 12).coerceAtMost(w - 1)) col[x] += 4000.0
                        }
                    }
                    // best window of width cw
                    var sum = col.take(cw).sum(); var best = sum; var bx = 0
                    for (x in 1..(w - cw)) { sum += col[x + cw - 1] - col[x - 1]; if (sum > best) { best = sum; bx = x } }
                    centers += bx.toDouble() / (w - cw)
                    onProgress(k.toFloat() / n)
                }
            }
        } finally { p.destroy() }
        if (centers.isEmpty()) return@withContext listOf(0.5)
        // per second, then smooth (no jumps faster than ~12% of the frame per second)
        val perSec = centers.chunked(fps.toInt()).map { it.average() }
        val smooth = MutableList(perSec.size) { perSec[it] }
        for (i in smooth.indices) smooth[i] = perSec.subList((i - 2).coerceAtLeast(0), (i + 3).coerceAtMost(perSec.size)).average()
        for (i in 1 until smooth.size) smooth[i] = smooth[i - 1] + (smooth[i] - smooth[i - 1]).coerceIn(-0.12, 0.12)
        smooth
    }

    /** ffmpeg expression for the crop x position over time from per-second centres. */
    private fun cropX(centers: List<Double>): String {
        if (centers.size <= 1) return "(iw-ow)*${s(centers.firstOrNull() ?: 0.5)}"
        var expr = s(centers.last())
        for (i in centers.size - 2 downTo 0) {
            val a = centers[i]; val b = centers[i + 1]
            expr = "if(lt(t,${i + 1}),${s(a)}+(${s(b - a)})*(t-$i),$expr)"
        }
        return "(iw-ow)*($expr)"
    }

    // ---------- captions ----------

    data class Word(val w: String, val start: Double, val end: Double)

    suspend fun transcribe(video: File, start: Double, dur: Double, language: String, onLine: (String) -> Unit): List<Word> {
        PythonEnv.ensure(listOf("faster-whisper"), onLine) { onLine(it) }
        val wav = File(work, "short_audio.wav"); val out = File(work, "words.json")
        ff.run(listOf("-ss", s(start), "-t", s(dur), "-i", video.path, "-vn", "-ac", "1", "-ar", "16000", wav.path))
        val script = File(work, "transcribe.py").apply { writeText(PythonEnv.resourceText("/py/transcribe.py")) }
        PythonEnv.exec(listOf(PythonEnv.python.path, script.path, wav.path, out.path, language), work, onLine)
        val o = ProjectStore.json.parseToJsonElement(out.readText()).jsonObject
        return o["words"]!!.jsonArray.map { it.jsonObject }.map {
            Word(it["w"]!!.jsonPrimitive.content, it["start"]!!.jsonPrimitive.double, it["end"]!!.jsonPrimitive.double)
        }.filter { it.w.isNotBlank() }
    }

    /** ASS subtitles: 1-3 words at a time, the spoken word in yellow, on a dark box above the app UI. */
    private fun writeAss(words: List<Word>, file: File) {
        fun ts(t: Double): String { val cs = (t * 100).roundToInt(); return "%d:%02d:%02d.%02d".format(cs / 360000, cs / 6000 % 60, cs / 100 % 60, cs % 100) }
        fun esc(x: String) = x.replace("\\", "").replace("{", "(").replace("}", ")")
        val chunks = mutableListOf<MutableList<Word>>()
        for (w in words) {
            val cur = chunks.lastOrNull()
            if (cur == null || cur.size >= 3 || w.start - cur.last().end > 0.6 || cur.sumOf { it.w.length } + w.w.length > 18) chunks += mutableListOf(w)
            else cur += w
        }
        val sb = StringBuilder("""[Script Info]
ScriptType: v4.00+
PlayResX: 1080
PlayResY: 1920
WrapStyle: 2

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Cap,Inter ExtraBold,84,&H00FFFFFF,&H00FFFFFF,&HB4100D0A,&HB4100D0A,0,0,0,0,100,100,0,0,3,18,0,2,80,80,470,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
""")
        for (c in chunks) for ((i, w) in c.withIndex()) {
            val end = if (i < c.lastIndex) c[i + 1].start else w.end + 0.15
            val text = c.mapIndexed { j, x -> if (j == i) "{\\c&H4DCDFF&}${esc(x.w)}{\\c&HFFFFFF&}" else esc(x.w) }.joinToString(" ")
            sb.append("Dialogue: 0,${ts(w.start)},${ts(maxOf(end, w.start + 0.1))},Cap,,0,0,0,,$text\n")
        }
        file.writeText(sb.toString())
    }

    // ---------- render ----------

    suspend fun render(video: File, short: ShortClip, style: ShortStyle, out: File, onStep: (String, Float) -> Unit) {
        val dur = short.endSec - short.startSec
        val centers = if (style.autoFrame) framing(video, short.startSec, dur) { onStep("Finding the action", it * 0.25f) } else listOf(short.cropX)
        var ass: File? = null
        if (style.captions) {
            onStep("Listening for speech (captions)", 0.3f)
            val words = runCatching { transcribe(video, short.startSec, dur, style.language) { l -> if (l.startsWith("words")) log(l) } }
                .onFailure { log("Captions skipped: ${it.message}") }.getOrDefault(emptyList())
            if (words.size >= 3) {
                ass = File(work, "captions.ass").also { writeAss(words, it) }
                File(work, "fonts").mkdirs()
                File(work, "fonts/Inter-ExtraBold.otf").takeIf { !it.exists() }?.let { f ->
                    ShortMaker::class.java.getResourceAsStream("/fonts/Inter-ExtraBold.otf")!!.use { i -> f.outputStream().use(i::copyTo) }
                }
            } else log("No speech found - no captions for ${short.id}")
        }
        val inputs = mutableListOf("-ss", s(short.startSec), "-t", s(dur), "-i", video.path)
        val fc = mutableListOf("[0:v]crop=w=ih*9/16:h=ih:x='${cropX(centers)}':y=0,scale=1080:1920:flags=lanczos,setsar=1" +
            (if (ass != null) ",subtitles=captions.ass:fontsdir=fonts" else "") + "[v0]")
        var cur = "v0"; var idx = 1
        if (short.hook.isNotBlank()) {
            val png = File(work, "hook.png"); Cards.shortHook(png, short.hook)
            inputs += listOf("-loop", "1", "-framerate", "30", "-t", "3.5", "-i", png.path)
            fc += "[$idx:v]format=rgba,fade=t=in:st=0:d=0.3:alpha=1,fade=t=out:st=3:d=0.5:alpha=1[h]"
            fc += "[v0][h]overlay=0:0:eof_action=pass[v1]"; cur = "v1"; idx++
        }
        if (style.musicPath != null && File(style.musicPath).exists()) {
            inputs += listOf("-stream_loop", "-1", "-i", style.musicPath)
            fc += "[0:a]loudnorm=I=-15:TP=-2:LRA=11,aresample=48000[nat]"
            fc += "[$idx:a]atrim=0:${s(dur)},aresample=48000,aformat=channel_layouts=stereo,loudnorm=I=${style.musicLufs}:TP=-6:LRA=7," +
                "afade=t=in:d=0.5,afade=t=out:st=${s(dur - 1.5)}:d=1.5[mus]"
            fc += "[nat][mus]amix=inputs=2:normalize=0:duration=first,alimiter=limit=0.89:level=false,loudnorm=I=-14:TP=-1:LRA=11,aresample=48000[a]"
        } else fc += "[0:a]loudnorm=I=-14:TP=-1:LRA=11,aresample=48000[a]"
        out.parentFile.mkdirs()
        onStep("Making the Short", 0.45f)
        ff.run(inputs + listOf("-filter_complex", fc.joinToString(";"), "-map", "[$cur]", "-map", "[a]", "-t", s(dur),
            "-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-pix_fmt", "yuv420p", "-r", "30",
            "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", out.path),
            dur, { onStep("Making the Short", 0.45f + it * 0.55f) }, log, cwd = work)
    }
}
