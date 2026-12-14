package studio.vlog

import studio.vlog.engine.Publish
import studio.vlog.model.*
import kotlin.test.Test
import kotlin.test.assertEquals

class PublishTest {
    private val clip = Clip("C1", "a.mp4", 600.0, 3840, 2160, 29.97)
    private fun seg(i: Int, a: Double, b: Double, label: String? = null, speed: Double = 1.0) =
        Segment("s$i", "C1", a, b, speed = speed, label = label)

    @Test fun timestamps() {
        assertEquals("0:00", Publish.timestamp(0.0))
        assertEquals("4:53", Publish.timestamp(293.4))
        assertEquals("1:02:03", Publish.timestamp(3723.0))
    }

    @Test fun chaptersFollowLabelsAndSpeed() {
        val p = Project("v", ".", listOf(clip), listOf(
            seg(0, 0.0, 14.0, "title"),
            seg(1, 20.0, 40.0, "MORNING"),
            seg(2, 50.0, 290.0, speed = 8.0),   // 30 s on the timeline
            seg(3, 300.0, 330.0, "GOLDEN HOUR"),
            seg(4, 340.0, 345.0, "NIGHT"),      // too close to the next one? no - last, 5 s long but starts 10 s after golden
        ))
        val ch = Publish.chapters(p)
        assertEquals(listOf("Intro", "Morning", "Golden hour"), ch.take(3).map { it.name })
        assertEquals(14.0, ch[1].atSec)
        assertEquals(64.0, ch[2].atSec)
    }

    @Test fun totalDurationUsesSpeed() {
        val p = Project("v", ".", listOf(clip), listOf(seg(0, 0.0, 80.0, speed = 8.0), seg(1, 0.0, 10.0)))
        assertEquals(20.0, p.totalDuration, 1e-9)
    }
}

class UpdaterTest {
    @Test fun versions() {
        kotlin.test.assertTrue(studio.vlog.engine.Updater.isNewer("1.0.12", "1.0.9"))
        kotlin.test.assertTrue(studio.vlog.engine.Updater.isNewer("1.1.0", "1.0.99"))
        kotlin.test.assertFalse(studio.vlog.engine.Updater.isNewer("1.0.9", "1.0.9"))
        kotlin.test.assertFalse(studio.vlog.engine.Updater.isNewer("1.0.8", "1.0.9"))
        kotlin.test.assertFalse(studio.vlog.engine.Updater.isNewer("9.9.9", "dev"))
    }
}

class ClaudeSheetTest {
    @Test fun evenlyNeverOutOfBounds() {
        for (size in listOf(0, 1, 47, 48, 49, 146, 1000)) {
            val items = (0 until size).toList()
            val picked = studio.vlog.ai.Claude.evenly(items, 48)
            kotlin.test.assertEquals(minOf(size, 48), picked.size)
            kotlin.test.assertTrue(picked.all { it in items })
            if (size > 0) kotlin.test.assertEquals(0, picked.first())
        }
    }
}
