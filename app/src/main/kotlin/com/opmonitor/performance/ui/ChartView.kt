package com.opmonitor.performance.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.opmonitor.performance.core.Fmt
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Time-series chart for session reports.
 *  - thin lines (1–1.3 dp) and per-pixel min/max decimation, so long sessions do not turn into
 *    a solid smear; series can be toggled;
 *  - NaN values break the line: missing data is never bridged;
 *  - pinch to zoom, drag to pan, double-tap to reset, tap to inspect a second.
 */
class ChartView(ctx: Context) : View(ctx) {
    enum class Axis { LEFT, RIGHT, PERCENT }
    class Series(val name: String, val color: Int, val values: FloatArray, val axis: Axis, val unit: String, var visible: Boolean = true, val decimals: Int = 0, val tipScale: Float = 1f)
    class Marker(val x: Float, val color: Int)
    /** Shaded span of seconds [from, to) behind the lines, with a label for the tap tooltip. */
    class Band(val from: Int, val to: Int, val color: Int, val label: String)

    var series: List<Series> = emptyList(); set(v) { field = v; resetView(); invalidate() }
    var markers: List<Marker> = emptyList()
    var bands: List<Band> = emptyList()
    var leftUnit = "FPS"
    var rightUnit = "°C"
    var leftMinRange = 60f
    /** Grid step of the left axis; null = 20 or 30 (FPS scale). */
    var leftStep: Float? = null
    var onSelect: ((Int?) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.LINE; strokeWidth = d; pathEffect = DashPathEffect(floatArrayOf(2 * d, 4 * d), 0f) }
    private val axisText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.SUB; textSize = 10.5f * d }
    private val tipBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xEE1E2638.toInt() }
    private val tipText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.TEXT; textSize = 11.5f * d }
    private val cross = Paint().apply { color = 0x88FFFFFF.toInt(); strokeWidth = d }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2 * d }
    private val bandPaint = Paint()
    private val path = Path()

    private var viewStart = 0f
    private var viewEnd = 1f
    private var selected: Int? = null
    private val n get() = series.maxOfOrNull { it.values.size } ?: 0

    private val padL get() = 30 * d
    private val padR get() = if (series.any { it.axis == Axis.RIGHT && it.visible }) 30 * d else 10 * d
    private val padT = 10 * d
    private val padB = 22 * d

    fun resetView() { viewStart = 0f; viewEnd = max(1f, (n - 1).toFloat()); selected = null }

    private val scaleDet = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(det: ScaleGestureDetector): Boolean {
            val span = viewEnd - viewStart
            val focus = xToIndex(det.focusX)
            val newSpan = (span / det.scaleFactor).coerceIn(min(10f, (n - 1).toFloat().coerceAtLeast(1f)), max(1f, (n - 1).toFloat()))
            val ratio = if (span > 0) (focus - viewStart) / span else 0.5f
            viewStart = focus - ratio * newSpan; viewEnd = viewStart + newSpan
            clamp(); invalidate(); return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            val perPx = (viewEnd - viewStart) / plotW()
            viewStart += dx * perPx; viewEnd += dx * perPx; clamp(); invalidate(); return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val i = Math.round(xToIndex(e.x))
            selected = if (selected == i || i < 0 || i >= n) null else i
            onSelect?.invoke(selected); invalidate(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean { resetView(); onSelect?.invoke(null); invalidate(); return true }
    })

    private fun clamp() {
        val span = viewEnd - viewStart
        val maxX = max(1f, (n - 1).toFloat())
        if (viewStart < 0) { viewStart = 0f; viewEnd = span }
        if (viewEnd > maxX) { viewEnd = maxX; viewStart = max(0f, maxX - span) }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(e.pointerCount > 1 || (viewEnd - viewStart) < (n - 1) - 0.5f)
        scaleDet.onTouchEvent(e)
        if (!scaleDet.isInProgress) gestures.onTouchEvent(e)
        return true
    }

    private fun plotW() = width - padL - padR
    private fun plotH() = height - padT - padB
    private fun xToIndex(px: Float) = viewStart + (px - padL) / plotW() * (viewEnd - viewStart)
    private fun indexToX(i: Float) = padL + (i - viewStart) / max(1e-6f, viewEnd - viewStart) * plotW()

    private fun range(axis: Axis): Pair<Float, Float> {
        if (axis == Axis.PERCENT) return 0f to 100f
        val vals = series.filter { it.axis == axis && it.visible }.flatMap { s -> s.values.filter { !it.isNaN() } }
        if (vals.isEmpty()) return if (axis == Axis.LEFT) 0f to leftMinRange else 20f to 50f
        return if (axis == Axis.LEFT) {
            val mx = vals.max()
            val step = leftStep ?: if (mx > 90) 30f else 20f
            0f to max(leftMinRange, ceil(mx / step) * step)
        } else {
            val lo = floor(vals.min() - 1f); val hi = ceil(vals.max() + 1f)
            lo to max(hi, lo + 5f)
        }
    }

    private fun yOf(v: Float, r: Pair<Float, Float>) = padT + plotH() * (1f - (v - r.first) / (r.second - r.first))

    override fun onDraw(c: Canvas) {
        if (n < 2) {
            axisText.textAlign = Paint.Align.CENTER
            c.drawText("Chưa đủ dữ liệu để vẽ", width / 2f, height / 2f, axisText); axisText.textAlign = Paint.Align.LEFT
            return
        }
        val lr = range(Axis.LEFT); val rr = range(Axis.RIGHT)
        // grid + left labels
        val step = leftStep ?: if (lr.second > 90) 30f else 20f
        var g = lr.first
        axisText.textAlign = Paint.Align.RIGHT
        while (g <= lr.second + 0.1f) {
            val y = yOf(g, lr)
            c.drawLine(padL, y, width - padR, y, grid)
            c.drawText(g.toInt().toString(), padL - 5 * d, y + 4 * d, axisText)
            g += step
        }
        if (series.any { it.axis == Axis.RIGHT && it.visible }) {
            axisText.textAlign = Paint.Align.LEFT
            for (k in 0..3) {
                val v = rr.first + (rr.second - rr.first) * k / 3f
                c.drawText(v.toInt().toString(), width - padR + 5 * d, yOf(v, rr) + 4 * d, axisText)
            }
        }
        // x labels
        axisText.textAlign = Paint.Align.CENTER
        for (k in 0..4) {
            val i = viewStart + (viewEnd - viewStart) * k / 4f
            val label = Fmt.duration(i.toLong())
            val x = indexToX(i).coerceIn(padL + 12 * d, width - padR - 12 * d)
            c.drawText(label, x, height - 6 * d, axisText)
        }
        c.save()
        c.clipRect(padL, 0f, width - padR, height.toFloat())
        for (b in bands) if (b.to - 0.5f >= viewStart && b.from - 0.5f <= viewEnd) {
            bandPaint.color = b.color
            c.drawRect(indexToX(b.from - 0.5f), padT, indexToX(b.to - 0.5f), height - padB, bandPaint)
        }
        for (s in series) if (s.visible) drawSeries(c, s, when (s.axis) { Axis.LEFT -> lr; Axis.RIGHT -> rr; Axis.PERCENT -> 0f to 100f })
        for (m in markers) if (m.x in viewStart..viewEnd) {
            markerPaint.color = m.color
            val x = indexToX(m.x)
            c.drawLine(x, height - padB - 6 * d, x, height - padB, markerPaint)
        }
        c.restore()
        selected?.let { drawTip(c, it) }
    }

    private fun drawSeries(c: Canvas, s: Series, r: Pair<Float, Float>) {
        line.color = s.color
        line.strokeWidth = (if (s.axis == Axis.LEFT) 1.3f else 1.1f) * d
        path.reset()
        val v = s.values
        val first = max(0, floor(viewStart).toInt() - 1)
        val last = min(v.size - 1, ceil(viewEnd).toInt() + 1)
        val pxPerPoint = plotW() / max(1e-6f, viewEnd - viewStart)
        var pen = false
        if (pxPerPoint >= 1.5f) {
            for (i in first..last) {
                val y = v[i]
                if (y.isNaN()) { pen = false; continue }
                val x = indexToX(i.toFloat()); val py = yOf(y, r)
                if (!pen) { path.moveTo(x, py); pen = true } else path.lineTo(x, py)
            }
        } else {
            // min/max envelope per pixel column
            var curCol = Int.MIN_VALUE
            var lo = Float.NaN; var hi = Float.NaN
            fun flush() {
                if (!lo.isNaN()) {
                    val x = curCol.toFloat()
                    if (!pen) { path.moveTo(x, yOf(hi, r)); pen = true } else path.lineTo(x, yOf(hi, r))
                    if (lo != hi) path.lineTo(x, yOf(lo, r))
                }
                lo = Float.NaN; hi = Float.NaN
            }
            for (i in first..last) {
                val col = indexToX(i.toFloat()).toInt()
                if (col != curCol) { flush(); curCol = col }
                val y = v[i]
                if (y.isNaN()) { flush(); pen = false; continue }
                lo = if (lo.isNaN()) y else min(lo, y); hi = if (hi.isNaN()) y else max(hi, y)
            }
            flush()
        }
        c.drawPath(path, line)
    }

    private fun drawTip(c: Canvas, i: Int) {
        val x = indexToX(i.toFloat())
        if (x < padL || x > width - padR) return
        c.drawLine(x, padT, x, height - padB, cross)
        val lines = ArrayList<Pair<String, Int>>()
        lines += Fmt.duration(i.toLong()) to C.SUB
        bands.firstOrNull { i >= it.from && i < it.to }?.let { lines += it.label to C.YELLOW }
        for (s in series) if (s.visible) {
            val v = s.values.getOrNull(i)
            lines += "${s.name}: ${if (v == null || v.isNaN()) Fmt.NA else Fmt.n(v.toDouble() / s.tipScale, s.decimals) + s.unit}" to s.color
        }
        val w = lines.maxOf { tipText.measureText(it.first) } + 16 * d
        val h = lines.size * 15 * d + 10 * d
        val left = if (x + w + 8 * d < width) x + 8 * d else x - w - 8 * d
        c.drawRoundRect(RectF(left, padT, left + w, padT + h), 8 * d, 8 * d, tipBg)
        lines.forEachIndexed { k, (t, col) -> tipText.color = col; c.drawText(t, left + 8 * d, padT + 17 * d + k * 15 * d, tipText) }
    }
}
