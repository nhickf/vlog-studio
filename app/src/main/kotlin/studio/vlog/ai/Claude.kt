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

    private suspend fun call(content: JsonArray, maxTokens: Int = 8000, tools: JsonArray? = null): String = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "Add your Anthropic API key in Settings first." }
        val messages = mutableListOf<JsonObject>(buildJsonObject { put("role", "user"); put("content", content) })
        val text = StringBuilder()
        repeat(6) {   // web search can pause a long turn; continue it
            val body = buildJsonObject {
                put("model", model); put("max_tokens", maxTokens)
                put("messages", JsonArray(messages))
                tools?.let { put("tools", it) }
            }
            val req = HttpRequest.newBuilder(URI("https://api.anthropic.com/v1/messages"))
                .timeout(Duration.ofMinutes(8))
                .header("x-api-key", apiKey).header("anthropic-version", "2023-06-01").header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()
            val res = http.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() != 200) error("Claude API error ${res.statusCode()}: ${res.body().take(400)}")
            val root = ProjectStore.json.parseToJsonElement(res.body()).jsonObject
            val blocks = root["content"]!!.jsonArray
            blocks.filter { it.jsonObject["type"]?.jsonPrimitive?.content == "text" }
                .forEach { text.append(it.jsonObject["text"]!!.jsonPrimitive.content) }
            if (root["stop_reason"]?.jsonPrimitive?.content != "pause_turn") return@withContext text.toString()
            messages += buildJsonObject { put("role", "assistant"); put("content", blocks) }
        }
        text.toString()
    }

    private fun jsonBlock(text: String): String {
        val fence = Regex("```(?:json)?\\s*(\\{[\\s\\S]*\\})\\s*```").findAll(text).lastOrNull()?.groupValues?.get(1)
        if (fence != null) return fence
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        require(start >= 0 && end > start) { "Claude didn't return JSON. Try again." }
        return text.substring(start, end + 1)
    }

    private fun parsePlan(text: String): Plan = ProjectStore.json.decodeFromString(Plan.serializer(), jsonBlock(text))

    /** A labelled grid of thumbnails for one clip (up to 48 frames) as JPEG base64. */
    private fun sheet(thumbs: List<Media.Thumb>, limit: Boolean = true): String {
        val pick = if (limit) evenly(thumbs, 48) else thumbs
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


    // ---------- Shorts from a finished video ----------

    @Serializable data class ShortsPlan(val shorts: List<PlanShort> = emptyList())

    suspend fun suggestShorts(frames: List<Media.Thumb>, videoSec: Double, brief: String, count: Int = 4): List<PlanShort> {
        val content = buildJsonArray {
            addJsonObject {
                put("type", "text")
                put("text", """
These sheets show a finished ${"%.0f".format(videoSec)}-second video, one frame every few seconds (time in seconds on each tile).
What the video is about: "$brief".
Pick the $count best moments for vertical Shorts / Reels / TikTok, each 15-45 s, not overlapping:
a clear moment with something happening (a reveal, a funny or sweet beat, a satisfying action, a pretty view),
starting right on the action. Give each a hook of max 6 words to show in the first seconds.
Reply with JSON only: {"shorts":[{"start":12,"end":38,"hook":"...","why":"..."}]}
""".trimIndent())
            }
            frames.chunked(48).forEach { chunk ->
                addJsonObject {
                    put("type", "image")
                    putJsonObject("source") { put("type", "base64"); put("media_type", "image/jpeg"); put("data", sheet(chunk, limit = false)) }
                }
            }
        }
        val plan = ProjectStore.json.decodeFromString(ShortsPlan.serializer(), jsonBlock(call(content, 4000)))
        return plan.shorts.filter { it.end > it.start }.map { it.copy(start = it.start.coerceIn(0.0, videoSec), end = it.end.coerceIn(0.0, videoSec)) }
    }

    // ---------- faceless episodes (My Daily Dose) ----------

    /** Researches [topic] with web search and writes an episode JSON that follows SPEC.md. Returns the JSON text. */
    suspend fun writeEpisode(topic: String, episode: Int, nextTopic: String?, spec: String, example: String): String {
        val content = buildJsonArray {
            addJsonObject {
                put("type", "text")
                put("text", """
You write episodes for "My Daily Dose", a faceless YouTube Shorts channel: tech scandals, collapses and engineering failures,
English, US audience, 45-60 s, ending with a builder's lesson.

Write episode $episode about: $topic
${nextTopic?.let { "The end card should tease the next episode: $it" } ?: ""}

First research it with web search: at least 3 reliable sources, at least one primary (company post-mortem, filing, court or
regulator document), then major outlets. Copy numbers from the pages you read, never from memory. If the facts are disputed or
still in court, say so in one line starting with SKIP: and stop.

Then output the episode as one JSON object that follows this spec exactly:

<spec>
$spec
</spec>

Here is a complete, real example to copy the structure and style from:
<example>
$example
</example>

Rules: 110-150 spoken words, hook first (most surprising sourced fact, <= 20 words), every line or element with a number lists
its claims, every claim lists sources, description lists every source URL, title ends with " #shorts".
Reply with the JSON only, in a ```json block.
""".trimIndent())
            }
        }
        val tools = buildJsonArray { addJsonObject { put("type", "web_search_20250305"); put("name", "web_search"); put("max_uses", 10) } }
        val text = call(content, 16000, tools)
        Regex("""SKIP:(.*)""").find(text)?.let { if (!text.contains("\"scenes\"")) error("Claude skipped this topic: ${it.groupValues[1].trim()}") }
        return jsonBlock(text)
    }

    /** Fixes an episode JSON so it passes the pipeline's check. */
    suspend fun fixEpisode(json: String, problems: List<String>, spec: String): String {
        val content = buildJsonArray {
            addJsonObject {
                put("type", "text")
                put("text", "This episode JSON fails the checker. Fix every problem without inventing facts " +
                    "(drop a number rather than invent a claim). Keep everything else the same.\n\nProblems:\n" +
                    problems.joinToString("\n") { "- $it" } + "\n\n<spec>\n$spec\n</spec>\n\n```json\n$json\n```\n\nReply with the fixed JSON only, in a ```json block.")
            }
        }
        return jsonBlock(call(content, 16000))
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
