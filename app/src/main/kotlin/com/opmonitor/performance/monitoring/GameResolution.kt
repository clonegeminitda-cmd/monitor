package com.opmonitor.performance.monitoring

/** Size the game renders at (its buffer / source crop) and the size it is shown at on screen. */
data class RenderSize(val w: Int, val h: Int, val shownW: Int?, val shownH: Int?) {
    val text get() = "${w}×$h"
    /** Render scale against the area it fills on screen, in %. */
    val scalePct: Double? get() = if (shownW != null && shownW > 0) w * 100.0 / shownW else null
}

/**
 * Reads the game's render size from SurfaceFlinger's HWC layer table
 * (`dumpsys SurfaceFlinger --hwclayers`, or the full dump):
 *
 * ```
 *  SurfaceView[com.miHoYo.GenshinImpact/com.miHoYo.GetMobileInfo.MainActivity]#1311
 *   rel      0 |            0 |     DEVICE |          0 |    0    0 3168 1440 |    0.0    0.0 2112.0  960.0 |   [*]
 * ```
 * Columns: Disp Frame (LTRB) = where it is shown, Source Crop (LTRB) = the part of the game's
 * buffer that is shown, i.e. the resolution the game renders at. Display resolution is NOT
 * used: many games render lower and the GPU upscales.
 */
object GameResolution {
    private val row = Regex("\\|\\s*(-?\\d+)\\s+(-?\\d+)\\s+(-?\\d+)\\s+(-?\\d+)\\s*\\|\\s*(-?[\\d.]+)\\s+(-?[\\d.]+)\\s+(-?[\\d.]+)\\s+(-?[\\d.]+)\\s*\\|")

    /** [layer]: the layer being measured (hash prefix and "#n" may differ between dumps). */
    fun parse(text: String, layer: String?): RenderSize? {
        val key = layer?.let { l -> l.substring(maxOf(0, l.indexOf("SurfaceView["))).substringBefore("#").substringBefore("(BLAST)") }
        val lines = text.lines()
        var best: RenderSize? = null
        for (i in lines.indices) {
            if (key != null && !lines[i].contains(key)) continue
            if (key == null && !lines[i].contains("SurfaceView[")) continue
            for (j in i..minOf(i + 2, lines.size - 1)) {
                val m = row.find(lines[j]) ?: continue
                val g = m.groupValues.drop(1).map { it.toDouble() }
                val sw = Math.round(g[6] - g[4]).toInt(); val sh = Math.round(g[7] - g[5]).toInt()
                val dw = (g[2] - g[0]).toInt(); val dh = (g[3] - g[1]).toInt()
                if (sw <= 0 || sh <= 0) break
                // landscape first, the way resolutions are usually written
                val r = RenderSize(maxOf(sw, sh), minOf(sw, sh), maxOf(dw, dh).takeIf { it > 0 }, minOf(dw, dh).takeIf { it > 0 })
                if (best == null || r.w * r.h > best.w * best.h) best = r
                break
            }
        }
        return best
    }
}
