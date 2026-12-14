package studio.vlog.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import studio.vlog.engine.Media
import studio.vlog.model.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import javax.imageio.ImageIO

/** Minimal Anthropic Messages API client: contact sheets in, a JSON edit plan out. */
class Claude(private val apiKey: String, private val model: String) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build()

    @Serializable data class PlanSegment(val clip: String, val start: Double, val end: Double, val speed: Double = 1.0,
                                         val label: String? = null, val chapter: String? = null,
                                         val blur: String = "none", val why: String = "")
    @Serializable data class PlanShort(val start: Double, val end: Double, val hook: String = "", val why: String = "")
    @Serializable data class Plan(val segments: List<PlanSegment> = emptyList(), val title: String = "",
                                  val summary: String = "", val tags: List<String> = emptyList(),
                                  val shorts: List<PlanShort> = emptyList())

    private suspend fun call(content: JsonArray, maxTokens: Int = 8000): String = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "Add your Anthropic API key in Settings first." }
        val body = buildJsonObject {
            put("model", model); put("max_tokens", maxTokens)
            putJsonArray("messages") { addJsonObject { put("role", "user"); put("content", content) } }
        }
        val req = HttpRequest.newBuilder(URI("https://api.anthropic.com/v1/messages"))
            .timeout(Duration.ofMinutes(5))
            .header("x-api-key", apiKey).header("anthropic-version", "2023-06-01").header("content-type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() != 200) error("Claude API error ${res.statusCode()}: ${res.body().take(400)}")
        val root = ProjectStore.json.parseToJsonElement(res.body()).jsonObject
        root["content"]!!.jsonArray.filter { it.jsonObject["type"]?.jsonPrimitive?.content == "text" }
            .joinToString("") { it.jsonObject["text"]!!.jsonPrimitive.content }
    }

    private fun parsePlan(text: String): Plan {
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        require(start >= 0 && end > start) { "Claude didn't return a plan. Try again." }
        return ProjectStore.json.decodeFromString(Plan.serializer(), text.substring(start, end + 1))
    }

    /** A labelled grid of thumbnails for one clip (up to 48 frames) as JPEG base64. */
    private fun sheet(thumbs: List<Media.Thumb>): String {
        val pick = evenly(thumbs, 48)
        val cols = 8; val tw = 240; val th = 135
        val rows = (pick.size + cols - 1) / cols
        val img = BufferedImage(cols * tw, rows.coerceAtLeast(1) * th, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.font = java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, 14)
        pick.forEachIndexed { i, t ->
            val x = (i % cols) * tw; val y = (i / cols) * th
            ImageIO.read(t.file)?.let { g.drawImage(it, x, y, tw, th, null) }
            g.color = java.awt.Color(0, 0, 0, 170); g.fillRect(x, y, 70, 20)
            g.color = java.awt.Color.YELLOW; g.drawString("%.0fs".format(t.timeSec), x + 4, y + 15)
        }
        g.dispose()
        val bos = ByteArrayOutputStream(); ImageIO.write(img, "jpg", bos)
        return Base64.getEncoder().encodeToString(bos.toByteArray())
    }

    suspend fun suggestCut(p: Project, media: Media, brief: String, targetMinutes: Double): Plan {
        val content = buildJsonArray {
            addJsonObject {
                put("type", "text")
                put("text", """
You are editing a YouTube vlog. Brief from the creator: "$brief".
Target length: about $targetMinutes minutes. Footage is POV; natural sound matters (ASMR-friendly).
Below is one contact sheet per clip; each tile shows its time in seconds within that clip.
Clips: ${p.clips.joinToString("; ") { "${it.id} = ${it.fileName}, ${"%.0f".format(it.durationSec)} s" }}

Make a story in time order with a strong cold open (best 10-15 s moment first, label "title"),
section labels in caps on the first shot of each part of the day (e.g. MORNING, GOLDEN HOUR, NIGHT),
and label "end" on the last shot. Drop blurry, lens-covered, dark or repetitive parts. Long static tasks can be
sped up (speed 4-8). Set blur to "all" where a child or other people's faces are close to the camera,
"all_but_dad" when the filmer's own face is on camera next to a child, otherwise "none".
Also suggest 3 Shorts (15-45 s) as start/end seconds on the FINAL vlog timeline with a hook of max 6 words,
a YouTube title (max 70 chars), a 2-3 sentence summary for the description, and 15 tags.

Reply with JSON only:
{"segments":[{"clip":"C1","start":0,"end":12,"speed":1,"label":"title","chapter":"Golden hour","blur":"all","why":"..."}],
 "title":"...","summary":"...","tags":["..."],"shorts":[{"start":0,"end":20,"hook":"...","why":"..."}]}
""".trimIndent())
            }
            for (c in p.clips) {
                val thumbs = media.thumbs(c)
                if (thumbs.isEmpty()) continue
                addJsonObject { put("type", "text"); put("text", "Clip ${c.id} (${c.fileName}):") }
                addJsonObject {
                    put("type", "image")
                    putJsonObject("source") { put("type", "base64"); put("media_type", "image/jpeg"); put("data", sheet(thumbs)) }
                }
            }
        }
        return parsePlan(call(content, 12000))
    }

    companion object {
        /** Up to [n] items spread evenly across [items] (first item always included). */
        fun <T> evenly(items: List<T>, n: Int): List<T> =
            if (items.size <= n) items else (0 until n).map { items[(it.toLong() * items.size / n).toInt()] }

        fun toSegments(plan: Plan, p: Project): List<Segment> = plan.segments.mapIndexedNotNull { i, s ->
            val clip = p.clips.firstOrNull { it.id.equals(s.clip, true) } ?: return@mapIndexedNotNull null
            val a = s.start.coerceIn(0.0, clip.durationSec); val b = s.end.coerceIn(a + 0.5, clip.durationSec)
            Segment(
                id = "s%02d".format(i), clipId = clip.id, inSec = a, outSec = b, speed = s.speed.coerceIn(0.25, 16.0),
                blur = when (s.blur.lowercase()) { "all" -> BlurMode.ALL; "all_but_dad" -> BlurMode.ALL_BUT_DAD; else -> BlurMode.NONE },
                label = s.label, chapter = s.chapter, note = s.why,
            )
        }
    }
}
