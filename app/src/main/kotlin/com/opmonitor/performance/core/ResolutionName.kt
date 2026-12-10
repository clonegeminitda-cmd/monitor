package com.opmonitor.performance.core

/**
 * Everyday name of a resolution, from its short side (the "p" number), e.g. 2376×1080 → "FHD+".
 * Phone makers in Vietnam/China call 1440p "2K"; strictly, DCI 2K is 2048×1080, so the label
 * says "2K (QHD)". "+" marks a screen wider than 16:9 (phones are ~20–22:9).
 * Sizes that are not a standard (games often render at 75 % or 2/3) get "<n>p · giữa A và B".
 */
object ResolutionName {
    private val std = listOf(2160 to "4K", 1440 to "2K (QHD)", 1080 to "FHD", 720 to "HD", 540 to "qHD", 480 to "SD")
    private val parse = Regex("(\\d+)\\s*[x×X*]\\s*(\\d+)")

    fun name(w: Int, h: Int): String? {
        val s = minOf(w, h); val l = maxOf(w, h)
        if (s <= 0) return null
        val wide = l.toDouble() / s > 16.0 / 9 + 0.05
        std.firstOrNull { (p, _) -> Math.abs(s - p) <= p * 0.02 }?.let { (_, n) ->
            return if (wide) (if (n.endsWith(")")) n.dropLast(1) + "+)" else "$n+") else n
        }
        val above = std.lastOrNull { it.first > s }?.second?.substringBefore(" (")
        val below = std.firstOrNull { it.first < s }?.second?.substringBefore(" (")
        return when {
            above == null -> "${s}p · trên 4K"
            below == null -> "${s}p · dưới SD"
            else -> "${s}p · giữa $below và $above"
        }
    }

    /** "2376×1080" → "2376×1080 · FHD+"; text without a size is returned unchanged. */
    fun label(text: String): String {
        val m = parse.find(text) ?: return text
        val n = name(m.groupValues[1].toInt(), m.groupValues[2].toInt()) ?: return text
        return "$text · $n"
    }

    /** Short tag for the overlay ("FHD+", "2K+"); null for non-standard sizes, whose numbers already say it. */
    fun short(w: Int, h: Int): String? = name(w, h)?.takeUnless { it.contains(" · ") }?.replace(" (QHD+)", "+")?.replace(" (QHD)", "")
}
