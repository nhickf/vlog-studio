package studio.vlog.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One source file from the camera. Times are seconds in the original file. */
@Serializable
data class Clip(
    val id: String,              // short id shown in the UI, e.g. "C1"
    val path: String,
    val durationSec: Double = 0.0,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double = 30.0,
    val night: Boolean = false,  // gets the lifted-shadow grade
    val hasAudio: Boolean = true,
) {
    val isVertical: Boolean get() = height > width
    val fileName: String get() = File(path).name
    val stem: String get() = File(path).nameWithoutExtension
}

enum class BlurMode { NONE, ALL, ALL_BUT_DAD }

/** A span of segment-local seconds. */
@Serializable
data class Span(val start: Double, val end: Double) {
    operator fun contains(t: Double) = t in start..end
}

/** One kept piece of a clip, in playback order. */
@Serializable
data class Segment(
    val id: String,
    val clipId: String,
    val inSec: Double,
    val outSec: Double,
    val speed: Double = 1.0,
    val blur: BlurMode = BlurMode.NONE,
    val label: String? = null,          // section card, e.g. "MORNING"
    val chapter: String? = null,        // YouTube chapter name (defaults to label)
    val unblur: List<Span> = emptyList(),
    val note: String? = null,           // why it was kept (from Claude)
) {
    val sourceDuration: Double get() = outSec - inSec
    val outDuration: Double get() = sourceDuration / speed
}

/** A music track placed on the final timeline from [startSec] until the next section. */
@Serializable
data class MusicSection(val trackPath: String, val startSec: Double, val name: String = "")

@Serializable
data class MusicSettings(
    val sections: List<MusicSection> = emptyList(),
    val levelLufs: Double = -26.0,       // music bed loudness; natural sound is mastered at -14
    val crossfadeSec: Double = 3.0,
)

/** A vertical clip cut from the finished vlog (already blurred). */
@Serializable
data class ShortClip(
    val id: String,
    val startSec: Double,               // on the final vlog timeline
    val endSec: Double,
    val cropX: Double = 0.5,            // 0 = left edge, 1 = right edge of the 16:9 frame
    val hook: String = "",
    val caption: String = "",
)

@Serializable
data class PublishInfo(
    val title: String = "",
    val description: String = "",
    val tags: String = "",
)

@Serializable
data class RenderSettings(
    val resolution: Int = 2160,         // output height: 2160 (4K) or 1080
    val crf: Int = 20,
    val preset: String = "veryfast",
    val targetLufs: Double = -14.0,
    val titleLine1: String = "Daily life",
    val titleLine2: String = "of a father",
    val titleKicker: String = "VLOG 1  ·  ASMR POV",
    val endTitle: String = "Thanks for watching",
    val endSubtitle: String = "Subscribe for more dad life",
)

@Serializable
data class Project(
    val name: String,
    val folder: String,
    val clips: List<Clip> = emptyList(),
    val segments: List<Segment> = emptyList(),
    val music: MusicSettings = MusicSettings(),
    val shorts: List<ShortClip> = emptyList(),
    val publish: PublishInfo = PublishInfo(),
    val render: RenderSettings = RenderSettings(),
    val lastRender: String? = null,     // path of the last finished vlog
    val wizardStep: Int = 0,            // where the guided mode was left
) {
    fun clip(id: String) = clips.first { it.id == id }
    val totalDuration: Double get() = segments.sumOf { it.outDuration }

    /** Start time of each segment on the final timeline. */
    fun segmentStarts(): List<Double> {
        var t = 0.0
        return segments.map { s -> t.also { t += s.outDuration } }
    }
}

object ProjectStore {
    val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    fun workDir(folder: File) = File(folder, ".vlogstudio").apply { mkdirs() }
    private fun file(folder: File) = File(workDir(folder), "project.json")

    fun load(folder: File): Project? =
        file(folder).takeIf { it.exists() }?.let { json.decodeFromString(Project.serializer(), it.readText()) }

    fun save(p: Project) {
        val f = file(File(p.folder))
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(json.encodeToString(Project.serializer(), p))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }
}
