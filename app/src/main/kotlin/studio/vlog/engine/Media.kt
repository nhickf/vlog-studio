package studio.vlog.engine

import studio.vlog.model.Clip
import studio.vlog.model.ProjectStore
import java.io.File

/** Previews, thumbnails and single frames. Everything is cached in the project's .vlogstudio folder. */
class Media(private val ff: Ffmpeg, private val projectFolder: File) {
    private val work = ProjectStore.workDir(projectFolder)
    val previewDir = File(work, "previews").apply { mkdirs() }
    val thumbDir = File(work, "thumbs").apply { mkdirs() }

    fun previewOf(clip: Clip) = File(previewDir, "${clip.stem}_540p.mp4")
    fun thumbsOf(clip: Clip) = File(thumbDir, clip.stem).apply { mkdirs() }

    /** Preview size keeps the clip's shape, 540 px tall. */
    fun previewSize(clip: Clip): Pair<Int, Int> {
        if (clip.width <= 0 || clip.height <= 0) return 960 to 540
        val w = (540.0 * clip.width / clip.height / 2).toInt() * 2
        return w to 540
    }

    suspend fun makePreview(clip: Clip, onProgress: (Float) -> Unit, onLog: (String) -> Unit) {
        val out = previewOf(clip)
        if (out.exists() && out.length() > 0) return
        val tmp = File(out.parentFile, out.name + ".part.mp4")
        val (w, h) = previewSize(clip)
        val audio = if (clip.hasAudio) listOf("-c:a", "aac", "-b:a", "96k") else listOf("-an")
        ff.run(
            listOf("-i", clip.path, "-vf", "scale=$w:$h", "-c:v", "libx264", "-preset", "veryfast", "-crf", "28") +
                audio + listOf("-movflags", "+faststart", tmp.path),
            clip.durationSec, onProgress, onLog,
        )
        tmp.renameTo(out)
    }

    /** One small JPEG every [everySec] seconds: thumbs/<clip>/t_0001.jpg is at 0 s. */
    suspend fun makeThumbs(clip: Clip, everySec: Int = 4, onProgress: (Float) -> Unit, onLog: (String) -> Unit) {
        val dir = thumbsOf(clip)
        if (dir.listFiles()?.any { it.name.startsWith("t_") } == true) return
        ff.run(
            listOf("-i", previewOf(clip).path, "-vf", "fps=1/$everySec,scale=320:-2", "-q:v", "4",
                File(dir, "t_%04d.jpg").path),
            clip.durationSec, onProgress, onLog,
        )
        File(dir, "every.txt").writeText(everySec.toString())
    }

    data class Thumb(val file: File, val timeSec: Double)

    fun thumbs(clip: Clip): List<Thumb> {
        val dir = thumbsOf(clip)
        val every = File(dir, "every.txt").takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull() ?: 4
        return dir.listFiles { f -> f.name.startsWith("t_") }.orEmpty().sortedBy { it.name }
            .mapIndexed { i, f -> Thumb(f, i * every.toDouble()) }
    }

    /** Frames of any video every [everySec] s into [dir] (cached). */
    suspend fun framesOf(video: File, everySec: Double, dir: File, durationSec: Double, onProgress: (Float) -> Unit = {}): List<Thumb> {
        dir.mkdirs()
        if (dir.listFiles()?.none { it.name.startsWith("f_") } != false)
            ff.run(listOf("-i", video.path, "-vf", "fps=1/${Ffmpeg.s(everySec)},scale=320:-2", "-q:v", "4", File(dir, "f_%05d.jpg").path),
                durationSec, onProgress)
        return dir.listFiles { f -> f.name.startsWith("f_") }.orEmpty().sortedBy { it.name }.mapIndexed { i, f -> Thumb(f, i * everySec) }
    }

    /** A single frame as JPEG bytes (used for review and thumbnails). */
    suspend fun frame(source: File, atSec: Double, width: Int = 960): ByteArray {
        val out = File.createTempFile("vs_frame", ".jpg")
        try {
            ff.run(listOf("-ss", Ffmpeg.s(atSec), "-i", source.path, "-frames:v", "1",
                "-vf", "scale=$width:-2", "-q:v", "3", out.path))
            return out.readBytes()
        } finally { out.delete() }
    }
}
