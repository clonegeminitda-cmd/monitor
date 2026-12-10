package opm.build

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.Arc2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Draws the launcher and notification icons at build time (no image assets in the repo). */
object IconGenerator {
    fun launcher(size: Int = 432): ByteArray {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color(0x0B, 0x11, 0x20)
        g.fill(RoundRectangle2D.Float(0f, 0f, size.toFloat(), size.toFloat(), size * 0.0f, size * 0.0f))
        val s = size / 432f
        // Gauge track and value arc
        g.stroke = BasicStroke(30f * s, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.color = Color(0x1E, 0x29, 0x3B)
        g.draw(Arc2D.Float(96f * s, 96f * s, 240f * s, 240f * s, -45f, 270f, Arc2D.OPEN))
        g.color = Color(0x3B, 0x82, 0xF6)
        g.draw(Arc2D.Float(96f * s, 96f * s, 240f * s, 240f * s, 45f, 180f, Arc2D.OPEN))
        g.color = Color(0x22, 0xC5, 0x5E)
        g.draw(Arc2D.Float(96f * s, 96f * s, 240f * s, 240f * s, 5f, 40f, Arc2D.OPEN))
        g.color = Color.WHITE
        g.font = Font(Font.SANS_SERIF, Font.BOLD, (64 * s).toInt())
        val text = "FPS"
        val fm = g.fontMetrics
        g.drawString(text, (size - fm.stringWidth(text)) / 2f, size / 2f + fm.ascent / 2.8f)
        g.dispose()
        return png(img)
    }

    fun notification(size: Int = 96): ByteArray {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.stroke = BasicStroke(size * 0.11f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val m = size * 0.16f
        g.draw(Arc2D.Float(m, m, size - 2 * m, size - 2 * m, -45f, 270f, Arc2D.OPEN))
        g.stroke = BasicStroke(size * 0.09f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.drawLine(size / 2, size / 2, (size * 0.72f).toInt(), (size * 0.30f).toInt())
        g.dispose()
        return png(img)
    }

    private fun png(img: BufferedImage): ByteArray = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
}
