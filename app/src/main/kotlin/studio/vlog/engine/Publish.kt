package studio.vlog.engine

import studio.vlog.model.Project

object Publish {
    data class Chapter(val atSec: Double, val name: String)

    fun timestamp(sec: Double): String {
        val t = sec.toInt()
        val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** Chapters start where a segment has a chapter name or label. YouTube needs 0:00 first and >= 10 s each. */
    fun chapters(p: Project): List<Chapter> {
        val starts = p.segmentStarts()
        val raw = p.segments.mapIndexedNotNull { i, s ->
            val name = s.chapter ?: s.label?.takeUnless { it.equals("title", true) || it.equals("end", true) }
                ?.lowercase()?.replaceFirstChar { it.uppercase() }
            name?.let { Chapter(starts[i], it) }
        }
        val out = mutableListOf<Chapter>()
        if (raw.firstOrNull()?.atSec != 0.0) out += Chapter(0.0, "Intro")
        for (c in raw) {
            if (out.isNotEmpty() && c.atSec - out.last().atSec < 10) continue
            out += c
        }
        return if (out.size >= 3) out else emptyList()
    }

    fun description(p: Project, summary: String): String = buildString {
        appendLine(summary.trim())
        val ch = chapters(p)
        if (ch.isNotEmpty()) {
            appendLine(); appendLine("⏱️ Chapters")
            ch.forEach { appendLine("${timestamp(it.atSec)} ${it.name}") }
        }
        if (p.music.sections.isNotEmpty()) { appendLine(); appendLine("🎵 Music: original royalty-free tracks") }
        if (p.segments.any { it.blur != studio.vlog.model.BlurMode.NONE }) appendLine("👨‍👧 Faces are blurred for privacy.")
    }.trim()
}
