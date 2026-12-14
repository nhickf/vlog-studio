package studio.vlog.engine

import java.awt.*
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Title, section and end cards as transparent PNGs, in the yellow/dark style of Vlog 1. */
object Cards {
    val SUN = Color(255, 205, 77)
    val INK = Color(30, 24, 16)
    val PLATE = Color(20, 17, 12, 190)

    private val fonts = HashMap<String, Font>()
    fun font(weight: String, size: Float): Font = fonts.getOrPut(weight) {
        Font.createFont(Font.TRUETYPE_FONT, Cards::class.java.getResourceAsStream("/fonts/Inter-$weight.otf")!!)
    }.deriveFont(size)

    private fun canvas(w: Int, h: Int): Pair<BufferedImage, Graphics2D> {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        return img to g
    }

    /** Text on a filled bar; returns the bar's bottom y. */
    private fun bar(g: Graphics2D, text: String, x: Int, y: Int, font: Font, fg: Color, bg: Color, padX: Int, barH: Int, radius: Int = 0): Int {
        g.font = font
        val fm = g.fontMetrics
        val w = fm.stringWidth(text)
        g.color = bg
        if (radius > 0) g.fill(RoundRectangle2D.Float(x.toFloat(), y.toFloat(), (w + 2 * padX).toFloat(), barH.toFloat(), radius * 2f, radius * 2f))
        else g.fillRect(x, y, w + 2 * padX, barH)
        g.color = fg
        g.drawString(text, x + padX, y + (barH - fm.height) / 2 + fm.ascent)
        return y + barH
    }

    private fun spacedBar(g: Graphics2D, text: String, x: Int, y: Int, font: Font, fg: Color, bg: Color, pad: Int, barH: Int, track: Int): Int {
        g.font = font
        val fm = g.fontMetrics
        val w = text.sumOf { fm.charWidth(it) + track } - track
        g.color = bg
        g.fill(RoundRectangle2D.Float(x.toFloat(), y.toFloat(), (w + 2 * pad).toFloat(), barH.toFloat(), barH.toFloat(), barH.toFloat()))
        g.color = fg
        var cx = x + pad
        val by = y + (barH - fm.height) / 2 + fm.ascent
        for (c in text) { g.drawString(c.toString(), cx, by); cx += fm.charWidth(c) + track }
        return y + barH
    }

    /** All sizes are designed for 2160 px tall frames and scaled by [h]. */
    fun title(out: File, w: Int, h: Int, kicker: String, line1: String, line2: String) {
        val k = h / 2160f
        val (img, g) = canvas(w, h)
        val x = (190 * k).toInt()
        var y = (1300 * k).toInt()
        y = spacedBar(g, kicker.uppercase(), x, y, font("SemiBold", 60 * k), SUN, PLATE, (36 * k).toInt(), (110 * k).toInt(), (12 * k).toInt())
        y += (40 * k).toInt()
        for (line in listOf(line1, line2).filter { it.isNotBlank() })
            y = bar(g, line, x, y, font("ExtraBold", 168 * k), INK, SUN, (45 * k).toInt(), (210 * k).toInt())
        g.dispose(); ImageIO.write(img, "png", out)
    }

    fun label(out: File, w: Int, h: Int, text: String) {
        val k = h / 2160f
        val (img, g) = canvas(w, h)
        val x = (150 * k).toInt(); val y = (1660 * k).toInt()
        g.color = SUN; g.fillRect(x, y, (14 * k).toInt(), (110 * k).toInt())
        spacedBar(g, text.uppercase(), x + (30 * k).toInt(), y, font("SemiBold", 64 * k), Color.WHITE, PLATE, (40 * k).toInt(), (110 * k).toInt(), (14 * k).toInt())
        g.dispose(); ImageIO.write(img, "png", out)
    }

    fun end(out: File, w: Int, h: Int, title: String, subtitle: String) {
        val k = h / 2160f
        val (img, g) = canvas(w, h)
        val x = (190 * k).toInt()
        var y = (1420 * k).toInt()
        y = bar(g, title, x, y, font("ExtraBold", 140 * k), INK, SUN, (45 * k).toInt(), (180 * k).toInt())
        y += (20 * k).toInt()
        bar(g, subtitle, x, y, font("SemiBold", 70 * k), Color.WHITE, PLATE, (45 * k).toInt(), (120 * k).toInt())
        g.dispose(); ImageIO.write(img, "png", out)
    }

    /** Hook text for a 1080x1920 Short, placed in the upper third (clear of the app's UI). */
    fun shortHook(out: File, text: String) {
        val (img, g) = canvas(1080, 1920)
        val f = font("ExtraBold", 78f)
        g.font = f
        val lines = wrap(text, g.fontMetrics, 900)
        var y = 330
        for (l in lines) y = bar(g, l, 64, y, f, INK, SUN, 26, 104)
        g.dispose(); ImageIO.write(img, "png", out)
    }

    /** YouTube thumbnail 1280x720 from a frame, with a left-side shade, big words and a small line. */
    fun thumbnail(frame: BufferedImage, out: File, bigLines: List<String>, small: String) {
        val img = BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        // cover-crop to 16:9
        val sw = frame.width; val sh = frame.height
        val scale = maxOf(1280.0 / sw, 720.0 / sh)
        val dw = (sw * scale).toInt(); val dh = (sh * scale).toInt()
        g.drawImage(frame, (1280 - dw) / 2, (720 - dh) / 2, dw, dh, null)
        g.paint = GradientPaint(0f, 0f, Color(0, 0, 0, 150), 620f, 0f, Color(0, 0, 0, 0))
        g.fillRect(0, 0, 1280, 720)
        val big = font("Black", 118f)
        var y = 720 - 70 - 66 - bigLines.size * 132
        for (l in bigLines) y = bar(g, l.uppercase(), 48, y, big, INK, SUN, 22, 132)
        if (small.isNotBlank()) bar(g, small.uppercase(), 48, y + 14, font("ExtraBold", 44f), Color.WHITE, Color(20, 17, 12), 18, 66)
        g.dispose(); ImageIO.write(img, "jpg", out)
    }

    private fun wrap(text: String, fm: FontMetrics, maxW: Int): List<String> {
        val out = mutableListOf<String>(); var cur = ""
        for (word in text.split(' ').filter { it.isNotBlank() }) {
            val t = if (cur.isEmpty()) word else "$cur $word"
            if (fm.stringWidth(t) <= maxW || cur.isEmpty()) cur = t else { out += cur; cur = word }
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }
}
