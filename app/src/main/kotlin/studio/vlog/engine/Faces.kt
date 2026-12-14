package studio.vlog.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.opencv.core.*
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import studio.vlog.model.*
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Face box in 0..1 coordinates of the frame. */
@Serializable
data class FaceHit(val x: Float, val y: Float, val w: Float, val h: Float, val score: Float)

@Serializable
data class FaceScan(val fps: Double, val frames: Int, val hits: Map<Int, List<FaceHit>>)

object OpenCv {
    @Volatile private var loaded = false
    fun ensure() { if (!loaded) synchronized(this) { if (!loaded) { nu.pattern.OpenCV.loadLocally(); loaded = true } } }

    val yunetModel: File by lazy {
        val res = OpenCv::class.java.getResourceAsStream("/models/yunet.onnx")
            ?: error("Face model missing from this build (models/yunet.onnx).")
        File(SettingsStore.cacheDir, "yunet.onnx").also { f -> if (!f.exists()) res.use { f.outputStream().use(it::copyTo) } }
    }
}

/**
 * Finds faces in a segment using the 540p preview (every 2nd frame, upscaled 1.5x so small faces count),
 * then turns them into soft blur masks with the rules tuned on Vlog 1:
 *  - steady faces only (seen in >= 4 samples within +-12 frames) so objects don't get blurred,
 *  - ALL_BUT_DAD drops the big face close to the lens,
 *  - user "no blur" spans win.
 */
class FaceBlur(private val ff: Ffmpeg, private val media: Media, private val projectFolder: File) {
    private val dir = File(ProjectStore.workDir(projectFolder), "faces").apply { mkdirs() }
    fun scanFile(seg: Segment) = File(dir, "${seg.clipId}_${Ffmpeg.s(seg.inSec)}-${Ffmpeg.s(seg.outSec)}.json")
    fun maskFile(seg: Segment) = File(dir, "${seg.id}_mask.mkv")

    companion object {
        const val SCALE = 1.5
        const val STEP = 2
        const val THR = 0.6f
        const val WIN = 12
        const val MIN_SEEN = 4
        const val HOLD = 9
        const val DAD_BIG = 135f / 960f
        const val DAD_FAR = 90f / 960f
        const val MIN_W = 6f / 960f
    }

    suspend fun scan(clip: Clip, seg: Segment, onProgress: (Float) -> Unit): FaceScan = withContext(Dispatchers.IO) {
        scanFile(seg).takeIf { it.exists() }?.let {
            return@withContext ProjectStore.json.decodeFromString(FaceScan.serializer(), it.readText())
        }
        OpenCv.ensure()
        val (w, h) = media.previewSize(clip)
        val dw = (w * SCALE).roundToInt(); val dh = (h * SCALE).roundToInt()
        val det = FaceDetectorYN.create(OpenCv.yunetModel.path, "", Size(dw.toDouble(), dh.toDouble()), 0.5f, 0.3f, 5000)
        val n = (seg.sourceDuration * clip.fps).roundToInt()
        val hits = HashMap<Int, List<FaceHit>>()
        val frame = Mat(h, w, CvType.CV_8UC3); val big = Mat(); val faces = Mat()
        val buf = ByteArray(w * h * 3)
        val p = ProcessBuilder(ff.ffmpeg.path, "-v", "error", "-ss", Ffmpeg.s(seg.inSec), "-t", Ffmpeg.s(seg.sourceDuration),
            "-i", media.previewOf(clip).path, "-vf", "scale=$w:$h", "-f", "rawvideo", "-pix_fmt", "bgr24", "-")
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            DataInputStream(p.inputStream.buffered(1 shl 20)).use { input ->
                var k = 0
                while (k < n) {
                    try { input.readFully(buf) } catch (_: java.io.EOFException) { break }
                    if (k % STEP == 0) {
                        currentCoroutineContext().ensureActive()
                        frame.put(0, 0, buf)
                        Imgproc.resize(frame, big, Size(dw.toDouble(), dh.toDouble()))
                        det.detect(big, faces)
                        if (faces.rows() > 0) hits[k] = (0 until faces.rows()).map { r ->
                            val v = DoubleArray(15).also { a -> for (c in 0 until 15) a[c] = faces.get(r, c)[0] }
                            FaceHit((v[0] / dw).toFloat(), (v[1] / dh).toFloat(), (v[2] / dw).toFloat(), (v[3] / dh).toFloat(), v[14].toFloat())
                        }
                        onProgress(k.toFloat() / n)
                    }
                    k++
                }
            }
        } finally { p.destroy() }
        FaceScan(clip.fps, n, hits).also { scanFile(seg).writeText(ProjectStore.json.encodeToString(FaceScan.serializer(), it)) }
    }

    /** Faces that get blurred, per sampled frame. */
    fun blurBoxes(seg: Segment, scan: FaceScan): Map<Int, List<FaceHit>> {
        val raw = scan.hits.mapValues { (_, faces) ->
            var fs = faces.filter { it.score >= THR && it.w >= MIN_W }
            if (seg.blur == BlurMode.ALL_BUT_DAD) {
                val all = faces.filter { it.score >= THR }
                fs = fs.filter { it.w < DAD_BIG }
                if (all.none { it.w >= DAD_BIG } && fs.isNotEmpty()) {
                    val biggest = fs.maxBy { it.w }
                    if (biggest.w >= DAD_FAR) fs = fs - biggest
                }
            }
            fs
        }
        fun near(f: FaceHit, g: FaceHit): Boolean {
            val r = max(f.w, g.w)
            return abs((f.x + f.w / 2) - (g.x + g.w / 2)) < r && abs((f.y + f.h / 2) - (g.y + g.h / 2)) < r * 1.78f &&
                f.w / g.w in 0.5f..2f
        }
        val keys = raw.keys.sorted()
        return keys.associateWith { k ->
            raw.getValue(k).filter { f ->
                val seen = keys.count { kk -> abs(kk - k) <= WIN && raw.getValue(kk).any { near(f, it) } }
                seen >= MIN_SEEN || (f.score >= 0.8f && f.w >= 25f / 960f)
            }
        }
    }

    /** Soft gray mask for frame [k] at [w]x[h]; null when nothing is blurred. */
    fun maskAt(seg: Segment, boxes: Map<Int, List<FaceHit>>, keys: List<Int>, k: Int, fps: Double, w: Int, h: Int, out: Mat): Boolean {
        if (seg.unblur.any { (k / fps) in it }) return false
        out.setTo(Scalar(0.0))
        var any = false
        for (kk in keys) {
            if (kk < k - HOLD) continue
            if (kk > k + HOLD) break
            for (f in boxes.getValue(kk)) {
                val cx = (f.x + f.w / 2) * w; val cy = (f.y + f.h * 0.45f) * h
                Imgproc.ellipse(out, Point(cx.toDouble(), cy.toDouble()),
                    Size(f.w * w * 0.95, f.h * h * 1.05), 0.0, 0.0, 360.0, Scalar(255.0), -1, Imgproc.LINE_AA)
                any = true
            }
        }
        if (any) Imgproc.GaussianBlur(out, out, Size(0.0, 0.0), 4.0 * w / 960.0)
        return any
    }

    /** Writes the mask video (ffv1, gray) with one frame per source frame of the segment. */
    suspend fun writeMask(clip: Clip, seg: Segment, scan: FaceScan, onProgress: (Float) -> Unit, onLog: (String) -> Unit): File {
        OpenCv.ensure()
        val (w, h) = media.previewSize(clip)
        val boxes = blurBoxes(seg, scan); val keys = boxes.keys.sorted()
        val out = maskFile(seg)
        val m = Mat(h, w, CvType.CV_8UC1); val bytes = ByteArray(w * h); val zero = ByteArray(w * h)
        ff.run(listOf("-f", "rawvideo", "-pix_fmt", "gray", "-s", "${w}x$h", "-r", scan.fps.toString(), "-i", "-",
            "-c:v", "ffv1", "-pix_fmt", "gray", out.path), null, {}, onLog,
            feed = { os: OutputStream ->
                for (k in 0 until scan.frames) {
                    if (maskAt(seg, boxes, keys, k, scan.fps, w, h, m)) { m.get(0, 0, bytes); os.write(bytes) } else os.write(zero)
                    if (k % 30 == 0) onProgress(k.toFloat() / scan.frames)
                }
            })
        return out
    }

    /** Review frame: the preview frame at segment-local [t] with blurred areas tinted red. JPEG bytes. */
    suspend fun reviewFrame(clip: Clip, seg: Segment, scan: FaceScan, t: Double): ByteArray = withContext(Dispatchers.IO) {
        OpenCv.ensure()
        val jpg = media.frame(media.previewOf(clip), seg.inSec + t, media.previewSize(clip).first)
        val img = Imgcodecs.imdecode(MatOfByte(*jpg), Imgcodecs.IMREAD_COLOR)
        val boxes = blurBoxes(seg, scan); val keys = boxes.keys.sorted()
        val m = Mat(img.rows(), img.cols(), CvType.CV_8UC1)
        val k = (t * scan.fps).roundToInt()
        if (maskAt(seg, boxes, keys, k, scan.fps, img.cols(), img.rows(), m)) {
            val red = Mat(img.size(), img.type(), Scalar(40.0, 40.0, 230.0))
            val mask3 = Mat(); Imgproc.threshold(m, mask3, 40.0, 255.0, Imgproc.THRESH_BINARY)
            val tinted = Mat(); Core.addWeighted(img, 0.45, red, 0.55, 0.0, tinted)
            tinted.copyTo(img, mask3)
        }
        val outBytes = MatOfByte(); Imgcodecs.imencode(".jpg", img, outBytes); outBytes.toArray()
    }
}
