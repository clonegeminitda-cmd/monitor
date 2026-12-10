package com.opmonitor.performance.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.opmonitor.performance.core.Fmt
import com.opmonitor.performance.core.Prefs
import com.opmonitor.performance.monitoring.LiveSnapshot
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Floating overlay drawn with one custom View (no layout inflation, no animation). It is redrawn
 * only when a new snapshot arrives (2–4 times per second), never at display refresh rate.
 *
 * It is also the start/stop control: a tap starts measuring, the next tap stops and saves the
 * session; dragging moves it. While idle it shrinks to a small "Đo FPS" pill. When locked (touches
 * pass through to the game) the lock only applies while measuring: the start tap is on the overlay, the
 * stop is the service notification's button (1.0.23).
 */
class OverlayController(ctx: Context, private val prefs: Prefs, onTap: () -> Unit) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val view = OverlayView(ctx, prefs)
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // Every "Hiện lớp phủ" starts at the default corner, so an overlay dragged out of reach comes back.
        val density = ctx.resources.displayMetrics.density
        x = (12 * density).toInt(); y = (64 * density).toInt()
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        title = "OPM overlay"
    }
    private var shown = false
    private var measuring = false
    /**
     * 1.0.24: with the lock setting on, the overlay is a normal movable button when shown and
     * touches only pass through once a measurement has been running for [LOCK_DELAY_MS]; it is a
     * normal button again the moment the measurement stops.
     */
    private var passThrough = false
    private val engageLock = Runnable { if (measuring && prefs.overlayLocked) { passThrough = true; applySettings() } }
    private companion object { const val LOCK_DELAY_MS = 2000L }

    init {
        view.onDrag = { dx, dy ->
            // Kept fully on screen so it can always be grabbed again.
            val b = wm.currentWindowMetrics.bounds
            params.x = (params.x + dx).coerceIn(0, maxOf(0, b.width() - view.width))
            params.y = (params.y + dy).coerceIn(0, maxOf(0, b.height() - view.height))
            if (shown) wm.updateViewLayout(view, params)
        }
        // The pill grows into the full panel when measuring starts: pull it back if it now sticks out.
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val b = wm.currentWindowMetrics.bounds
            val nx = params.x.coerceIn(0, maxOf(0, b.width() - view.width))
            val ny = params.y.coerceIn(0, maxOf(0, b.height() - view.height))
            if (shown && (nx != params.x || ny != params.y)) { params.x = nx; params.y = ny; view.post { if (shown) wm.updateViewLayout(view, params) } }
        }
        view.onTap = onTap
    }

    fun applySettings() {
        if (prefs.overlayLocked && passThrough) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            // Android 12+ blocks touches that pass through an overlay more opaque than 0.8.
            params.alpha = minOf(prefs.overlayAlpha / 100f, 0.8f)
        } else {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            params.alpha = prefs.overlayAlpha / 100f
        }
        view.reconfigure()
        if (shown) wm.updateViewLayout(view, params)
    }

    fun show() {
        if (shown) return
        applySettings()
        runCatching { wm.addView(view, params); shown = true }
    }

    fun hide() {
        view.removeCallbacks(engageLock)
        if (shown) runCatching { wm.removeView(view) }
        shown = false
    }

    fun update(s: LiveSnapshot) {
        view.snapshot = s
        if (s.running != measuring) {
            measuring = s.running
            view.removeCallbacks(engageLock)
            if (measuring) view.postDelayed(engageLock, LOCK_DELAY_MS)
            else if (passThrough) { passThrough = false; applySettings() }
        }
    }
}

@SuppressLint("ViewConstructor")
class OverlayView(ctx: Context, private val prefs: Prefs) : View(ctx) {
    /** Latest engine snapshot. A run that just stopped shows its outcome for a few seconds. */
    var snapshot: LiveSnapshot? = null
        set(v) {
            val wasRunning = field?.running == true
            field = v
            if (wasRunning && v != null && !v.running && v.note != null) {
                noteUntil = SystemClock.uptimeMillis() + NOTE_MS
                postDelayed({ requestLayout(); invalidate() }, NOTE_MS + 50)
            }
            contentDescription = if (v?.running == true) "Monitor đang đo. Chạm để dừng và lưu" else "Monitor. Chạm để bắt đầu đo"
            requestLayout(); invalidate()
        }
    var onDrag: ((Int, Int) -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null
    var onTap: (() -> Unit)? = null

    private companion object {
        const val NOTE_MS = 5000L
        const val LINE_SECONDS = 30
        const val CPU_COLOR = 0xFF60A5FA.toInt()
        const val GPU_COLOR = 0xFF22D3EE.toInt()
        const val RAM_COLOR = 0xFFA78BFA.toInt()
        const val RAM_HOT = 90.0
        /** CPU/GPU rings turn red from this % (fixed since 1.0.24, the setting was removed). */
        const val RING_HOT = 70.0
        const val HOT_COLOR = 0xFFEF4444.toInt()
        const val MUTED = 0xFF94A3B8.toInt()
    }

    private val d = resources.displayMetrics.density
    private val label = Paint(Paint.ANTI_ALIAS_FLAG)
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val ringText = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textAlign = Paint.Align.CENTER; color = Color.WHITE }
    private val ringTrack = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x40FFFFFF }
    private val ringArc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 8, 12, 22) }
    private val fpsLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFD9DEE7.toInt(); strokeJoin = Paint.Join.ROUND }
    private val targetLine = Paint().apply { color = 0x5522C55E }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val oval = RectF()
    private var scale = 1f
    private var noteUntil = 0L
    private var lastTapMs = 0L
    private val pad get() = 6 * d * scale
    private val rowH get() = 15 * d * scale

    /** One overlay element: text (label + value), a CPU/GPU ring, or a status line when there is no FPS. */
    private class El(val kind: Int, val label: String, val value: String, val color: Int, val pct: Double? = null, val hotAt: Double? = null)
    private val TEXT = 0
    private val RING = 1
    private val STATUS = 2

    init { reconfigure() }

    fun reconfigure() {
        scale = prefs.overlayScale / 100f
        label.textSize = 10.5f * d * scale
        value.textSize = 12f * d * scale
        fpsLine.strokeWidth = 1.2f * d
        targetLine.strokeWidth = d
        label.color = when (prefs.overlayColor) { 1 -> 0xFF93C5FD.toInt(); 2 -> 0xFF86EFAC.toInt(); 3 -> 0xFFFDE68A.toInt(); else -> 0xFFCBD5E1.toInt() }
        requestLayout(); invalidate()
    }

    private val measuring get() = snapshot?.running == true
    private val horizontal get() = prefs.overlayHorizontal && prefs.overlayMode != 0
    private val showLine get() = measuring && prefs.overlayFpsLine
    private val ringD get() = (if (horizontal) 22f else 28f) * d * scale
    private val lineH get() = (if (horizontal) 14f else 18f) * d * scale
    private val lineGap get() = 3 * d * scale

    private fun fpsColor(fps: Double?): Int {
        if (fps == null) return MUTED
        val target = snapshot?.smoothTarget ?: com.opmonitor.performance.analysis.SmoothTarget.FALLBACK
        return when { fps >= target - 0.5 -> 0xFF22C55E.toInt(); fps >= target * 0.75 -> 0xFFF59E0B.toInt(); else -> HOT_COLOR }
    }

    private fun idleText(): String {
        val n = snapshot?.note
        return if (n != null && SystemClock.uptimeMillis() < noteUntil) n else "Đo FPS"
    }
    private val showingNote get() = idleText() != "Đo FPS"

    private fun elements(): List<El> {
        val s = snapshot ?: return emptyList()
        val m = s.sys
        val w = Color.WHITE
        val ftText = s.frameTimeMs?.let { Fmt.n(it, 1) + " ms" } ?: Fmt.NA
        val status = if (s.fps == null) El(STATUS, "", s.fpsStatus, MUTED) else null
        if (prefs.overlayMode == 0) return listOf(status ?: El(TEXT, "", "${Fmt.n(s.fps, 0)} FPS | $ftText", fpsColor(s.fps)))
        val fps = El(TEXT, "FPS", Fmt.n(s.fps, 0), fpsColor(s.fps))
        val ft = El(TEXT, "Frame", ftText, w)
        // "sức thực" (busy × clock / max) when the clocks are known, else busy time, labelled
        val cpu = if (prefs.cpuRing == 0 && m.cpuLoadPct != null) El(RING, "CPU", "", CPU_COLOR, m.cpuLoadPct)
            else El(RING, "CPU bận", "", CPU_COLOR, m.cpuTotal)
        // share of full capacity when the clock is known (as Game Assistant shows it), else busy time, labelled
        val gpu = if (prefs.gpuRing == 0 && m.gpuLoadPct != null) El(RING, "GPU", "", GPU_COLOR, m.gpuLoadPct)
            else El(RING, "GPU bận", "", GPU_COLOR, m.gpu)
        val temp = El(TEXT, "Pin", Fmt.temp(m.tempBattery), w)
        val list = if (prefs.overlayMode == 1) listOf(fps, ft, cpu, gpu, temp) else buildList {
            fun on(k: String) = prefs.overlayItem(k)
            if (on("fps")) add(fps)
            if (on("ft")) add(ft)
            if (on("low1")) add(El(TEXT, "1% Low", Fmt.n(s.low1Recent, 0), fpsColor(s.low1Recent)))
            if (on("cpu")) add(cpu)
            if (on("freq")) add(El(TEXT, "Xung Prime", m.freqPrimeMhz?.let { Fmt.n(it / 1000, 2) + " GHz" } ?: Fmt.NA, w))
            if (on("prime")) add(El(TEXT, "Prime", m.cpuCores?.let { cores -> m.primeCores.joinToString("/") { c -> cores.getOrNull(c)?.takeIf { !it.isNaN() }?.let { Fmt.n(it, 0) } ?: Fmt.NA } + "%" } ?: Fmt.NA, w))
            if (on("gpu")) add(gpu)
            if (on("gpumhz")) add(El(TEXT, "Xung GPU", m.gpuMhz?.let { Fmt.n(it, 0) + " MHz" } ?: Fmt.NA, w))
            // 1.0.23: RAM is a ring too (used / total). Phones keep RAM mostly full on purpose, so it only turns red from 90 %.
            if (on("ram")) add(El(RING, "RAM", "", RAM_COLOR, m.ramUsedMb?.let { u -> m.ramTotalMb?.takeIf { it > 0 }?.let { u / it * 100.0 } }, RAM_HOT))
            if (on("temp")) add(temp)
            if (on("tcpu")) add(El(TEXT, "Nhiệt CPU", Fmt.temp(m.tempCpu), w))
            if (on("tgpu")) add(El(TEXT, "Nhiệt GPU", Fmt.temp(m.tempGpu), w))
            if (on("power")) add(El(TEXT, "Pin W", Fmt.watt(m.powerW), w))
            if (on("time")) add(El(TEXT, "Thời gian", Fmt.clock(s.sessionSeconds.toLong()), w))
        }
        return if (status != null) listOf(status) + list else list
    }

    /** Vertical layout: text rows in order, all rings side by side in one row where the first ring was. */
    private fun rows(els: List<El>): List<List<El>> {
        val out = ArrayList<List<El>>()
        val rings = els.filter { it.kind == RING }
        var ringsPlaced = false
        for (e in els) {
            if (e.kind == RING) { if (!ringsPlaced) { out += rings; ringsPlaced = true } } else out += listOf(e)
        }
        return out
    }

    private fun textW(e: El): Float = when (e.kind) {
        STATUS -> label.measureText(e.value)
        RING -> ringD // 1.0.28: the name is inside the ring, no number
        else -> label.measureText(e.label) + (if (e.label.isEmpty()) 0f else 3 * d * scale) + value.measureText(e.value)
    }

    /** Width of a ring in the vertical layout: the ring, or its label underneath when that is wider. */
    @Suppress("UNUSED_PARAMETER") private fun slotW(e: El) = ringD

    private val ringRowH get() = ringD + 3 * d * scale
    private val ringGap get() = 10 * d * scale

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var w: Float; var h: Float
        if (!measuring) {
            val t = idleText()
            w = value.measureText(t) + 2 * pad + if (showingNote) 0f else 13 * d * scale
            h = rowH + 2 * pad
            setMeasuredDimension(w.toInt() + 1, h.toInt() + 1); return
        }
        val els = elements()
        if (prefs.overlayMode == 0 || horizontal) {
            w = els.sumOf { textW(it).toDouble() }.toFloat() + (els.size - 1).coerceAtLeast(0) * inlineGap + 2 * pad
            h = maxOf(rowH, if (els.any { it.kind == RING }) ringD else 0f) + 2 * pad
        } else {
            w = 0f; h = 2 * pad
            for (r in rows(els)) {
                if (r.first().kind == RING) { w = maxOf(w, r.sumOf { slotW(it).toDouble() }.toFloat() + (r.size - 1) * ringGap); h += ringRowH }
                else { val e = r.first(); w = maxOf(w, if (e.kind == STATUS) label.measureText(e.value) else label.measureText(e.label) + value.measureText(e.value) + 10 * d * scale); h += rowH }
            }
            w += 2 * pad
        }
        if (showLine) { w = maxOf(w, 110 * d * scale); h += lineGap + lineH }
        setMeasuredDimension(w.toInt() + 1, h.toInt() + 1)
    }

    override fun onDraw(c: Canvas) {
        if (prefs.overlayBackground) c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 8 * d, 8 * d, bg)
        if (!measuring) { drawIdle(c); return }
        val els = elements()
        val s = snapshot ?: return
        if (prefs.overlayMode == 0 || horizontal) drawInline(c, els) else drawRows(c, els)
        if (showLine) drawFpsLine(c, pad, height - pad - lineH, width - 2 * pad, lineH)
        // recording indicator: red while a session records, amber while waiting or paused
        dot.color = if (s.recording && s.fps != null) HOT_COLOR else 0xFFF59E0B.toInt()
        val r = 2.5f * d * scale
        c.drawCircle(width - pad / 2 - r * 0.6f, pad / 2 + r * 0.6f, r, dot)
    }

    private fun drawIdle(c: Canvas) {
        val t = idleText()
        val base = pad + rowH * 0.78f
        var x = pad
        if (!showingNote) {
            val th = 9 * d * scale; val cy = pad + rowH / 2
            path.reset(); path.moveTo(x, cy - th / 2); path.lineTo(x + th * 0.87f, cy); path.lineTo(x, cy + th / 2); path.close()
            dot.color = 0xFF22C55E.toInt(); c.drawPath(path, dot)
            x += 13 * d * scale
            value.color = Color.WHITE
        } else value.color = if (t.startsWith("Đã lưu")) 0xFF86EFAC.toInt() else 0xFFFDE68A.toInt()
        c.drawText(t, x, base, value)
    }

    private fun drawRows(c: Canvas, els: List<El>) {
        var y = pad
        for (r in rows(els)) {
            if (r.first().kind == RING) {
                val rowW = r.sumOf { slotW(it).toDouble() }.toFloat() + (r.size - 1) * ringGap
                var x = (width - rowW) / 2
                for (e in r) {
                    val sw = slotW(e)
                    drawRing(c, x + sw / 2, y + ringD / 2, ringD, e)
                    x += sw + ringGap
                }
                y += ringRowH
            } else {
                val e = r.first()
                val base = y + rowH * 0.78f
                if (e.kind == STATUS) { label.color = MUTED; c.drawText(e.value, pad, base, label); reconfigureLabelColor() }
                else {
                    c.drawText(e.label, pad, base, label)
                    value.color = e.color; value.textAlign = Paint.Align.RIGHT
                    c.drawText(e.value, width - pad, base, value)
                    value.textAlign = Paint.Align.LEFT
                }
                y += rowH
            }
        }
    }

    /** Gap between elements of the one-line layout; [onMeasure] uses the same widths and gap. */
    private val inlineGap get() = 9 * d * scale

    private fun drawInline(c: Canvas, els: List<El>) {
        val barH = maxOf(rowH, if (els.any { it.kind == RING }) ringD else 0f)
        val cy = pad + barH / 2
        val base = cy + value.textSize * 0.36f
        var start = pad
        for (e in els) {
            // every element starts where the previous one ended (textW + gap), exactly as measured
            when (e.kind) {
                STATUS -> { label.color = MUTED; c.drawText(e.value, start, base, label); reconfigureLabelColor() }
                RING -> {
                    drawRing(c, start + ringD / 2, cy, ringD, e)
                }
                else -> {
                    var x = start
                    if (e.label.isNotEmpty()) { c.drawText(e.label, x, base, label); x += label.measureText(e.label) + 3 * d * scale }
                    value.color = e.color; c.drawText(e.value, x, base, value)
                }
            }
            start += textW(e) + inlineGap
        }
    }

    private fun reconfigureLabelColor() {
        label.color = when (prefs.overlayColor) { 1 -> 0xFF93C5FD.toInt(); 2 -> 0xFF86EFAC.toInt(); 3 -> 0xFFFDE68A.toInt(); else -> 0xFFCBD5E1.toInt() }
    }

    /** Ring for CPU/GPU/RAM: arc length = %, red at or above its threshold, its name in the middle; grey name and no arc when unknown. */
    private fun drawRing(c: Canvas, cx: Float, cy: Float, dia: Float, e: El) {
        val stroke = dia * 0.1f
        val rad = dia / 2 - stroke / 2
        ringTrack.strokeWidth = stroke; ringArc.strokeWidth = stroke
        c.drawCircle(cx, cy, rad, ringTrack)
        val pct = e.pct
        if (pct != null) {
            ringArc.color = if (pct >= (e.hotAt ?: RING_HOT)) HOT_COLOR else e.color
            oval.set(cx - rad, cy - rad, cx + rad, cy + rad)
            c.drawArc(oval, -90f, (pct * 3.6).toFloat().coerceIn(0f, 360f), false, ringArc)
        }
        // 1.0.28 (user's choice): the ring shows its name ("CPU", "GPU", "RAM") instead of the %; the arc is the amount
        val name = e.label.substringBefore(' ')
        ringText.textSize = dia * (if (name.length <= 3) 0.3f else 0.24f)
        ringText.color = if (pct == null) MUTED else Color.WHITE
        c.drawText(name, cx, cy + ringText.textSize * 0.36f, ringText)
    }

    /** FPS of the last 30 recorded seconds, right-aligned, with gaps for seconds without data. */
    private fun drawFpsLine(c: Canvas, left: Float, top: Float, w: Float, h: Float) {
        val v = snapshot?.recentFps?.takeLast(LINE_SECONDS) ?: return
        val maxV = v.filterNotNull().maxOrNull() ?: return
        val topV = maxOf(60.0, ceil(maxV / 30.0) * 30.0)
        fun y(f: Double) = (top + h - (f / topV) * h * 0.92 - h * 0.04).toFloat()
        val target = (snapshot?.smoothTarget ?: com.opmonitor.performance.analysis.SmoothTarget.FALLBACK).toDouble()
        if (target <= topV) { val ty = y(target); c.drawLine(left, ty, left + w, ty, targetLine) }
        val step = w / (LINE_SECONDS - 1)
        val off = LINE_SECONDS - v.size
        path.reset(); var pen = false; var points = 0
        v.forEachIndexed { i, f ->
            if (f == null) { pen = false; return@forEachIndexed }
            val x = left + (off + i) * step
            if (!pen) { path.moveTo(x, y(f)); pen = true } else path.lineTo(x, y(f))
            points++
        }
        if (points >= 2) c.drawPath(path, fpsLine)
    }

    private var downX = 0f; private var downY = 0f; private var lastX = 0f; private var lastY = 0f; private var dragging = false

    override fun performClick(): Boolean {
        super.performClick()
        val now = SystemClock.uptimeMillis()
        if (now - lastTapMs < 700) return true // a double tap must not start and stop at once
        lastTapMs = now
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        onTap?.invoke()
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (abs(e.rawX - downX) > 6 * d || abs(e.rawY - downY) > 6 * d)) dragging = true
                if (dragging) { onDrag?.invoke((e.rawX - lastX).toInt(), (e.rawY - lastY).toInt()); lastX = e.rawX; lastY = e.rawY }
            }
            MotionEvent.ACTION_UP -> if (dragging) onDragEnd?.invoke() else if (e.eventTime - e.downTime < 600) performClick()
            MotionEvent.ACTION_CANCEL -> if (dragging) onDragEnd?.invoke()
        }
        return true
    }
}
