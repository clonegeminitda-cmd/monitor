package com.opmonitor.performance.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** Design tokens: dark, minimal; blue accent; green/yellow/red for FPS quality. */
object C {
    const val BG = 0xFF07090F.toInt()
    const val CARD = 0xFF111723.toInt()
    const val CARD2 = 0xFF182033.toInt()
    const val LINE = 0xFF222B3D.toInt()
    const val TEXT = 0xFFE8ECF3.toInt()
    const val SUB = 0xFF8C97AB.toInt()
    const val ACCENT = 0xFF3B82F6.toInt()
    const val ACCENT_SOFT = 0x333B82F6
    const val GREEN = 0xFF22C55E.toInt()
    const val YELLOW = 0xFFF59E0B.toInt()
    const val RED = 0xFFEF4444.toInt()
    const val FPS_LINE = 0xFFD9DEE7.toInt()
    const val TEMP = 0xFFF97316.toInt()
    const val CPU = 0xFFD946EF.toInt()
    const val GPU = 0xFF22D3EE.toInt()
    const val POWER = 0xFFFACC15.toInt()
    const val CPU_CORE = 0xFFA78BFA.toInt()
    const val THREAD = 0xFFF472B6.toInt()
    const val ORANGE_SOFT = 0xFFFDBA74.toInt()
}

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
    setColor(color); cornerRadius = radius; if (stroke > 0) setStroke(stroke, strokeColor)
}

fun Context.text(s: CharSequence, size: Float = 14f, color: Int = C.TEXT, bold: Boolean = false, gravity: Int = Gravity.START): TextView =
    TextView(this).apply {
        text = s; textSize = size; setTextColor(color); this.gravity = gravity
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = true
    }

fun Context.vbox(padding: Int = 0, block: LinearLayout.() -> Unit = {}): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL; setPadding(padding, padding, padding, padding); block()
}

fun Context.hbox(block: LinearLayout.() -> Unit = {}): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; block()
}

fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
    LinearLayout.LayoutParams(w, h, weight)

fun LinearLayout.addv(v: View, w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
                      weight: Float = 0f, top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0): View {
    addView(v, LinearLayout.LayoutParams(w, h, weight).apply { topMargin = top; bottomMargin = bottom; marginStart = start; marginEnd = end })
    return v
}

fun Context.card(block: LinearLayout.() -> Unit): LinearLayout = vbox(dp(14)) {
    background = rounded(C.CARD, dp(16).toFloat()); block()
}

fun Context.sectionTitle(s: String) = text(s, 13f, C.SUB, bold = true).apply { setPadding(dp(4), dp(18), 0, dp(8)); letterSpacing = 0.04f }

fun Context.button(label: String, primary: Boolean = true, onClick: (View) -> Unit): TextView = text(label, 15f, if (primary) Color.WHITE else C.TEXT, bold = true, gravity = Gravity.CENTER).apply {
    val base = rounded(if (primary) C.ACCENT else C.CARD2, dp(12).toFloat())
    background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), base, null)
    setPadding(dp(16), dp(12), dp(16), dp(12))
    isClickable = true; setOnClickListener(onClick)
}

fun Context.chip(label: String, selected: Boolean, onClick: (View) -> Unit): TextView = text(label, 13f, if (selected) Color.WHITE else C.SUB, bold = selected, gravity = Gravity.CENTER).apply {
    background = rounded(if (selected) C.ACCENT else C.CARD2, dp(20).toFloat())
    setPadding(dp(14), dp(7), dp(14), dp(7)); isClickable = true; setOnClickListener(onClick)
}

fun Context.chipRow(options: List<String>, selected: Int, onSelect: (Int) -> Unit): View {
    val row = hbox {}
    fun render(sel: Int) {
        row.removeAllViews()
        options.forEachIndexed { i, o -> row.addv(chip(o, i == sel) { render(i); onSelect(i) }, ViewGroup.LayoutParams.WRAP_CONTENT, end = dp(8)) }
    }
    render(selected)
    return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
}

/** Label/value row used in detail lists. */
fun Context.kv(label: String, value: CharSequence, valueColor: Int = C.TEXT): View = hbox {
    setPadding(0, dp(6), 0, dp(6))
    addv(text(label, 14f, C.SUB), 0, weight = 1f)
    addv(text(value, 14f, valueColor, gravity = Gravity.END), ViewGroup.LayoutParams.WRAP_CONTENT, start = dp(12))
}

fun Context.divider(): View = View(this).apply { setBackgroundColor(C.LINE) }

/** Scene-style stat cell: small caps label, big blue number, unit below. */
fun Context.statCell(label: String, value: String, unit: String, color: Int = C.ACCENT, hint: String? = null): View = vbox {
    gravity = Gravity.CENTER_HORIZONTAL
    setPadding(dp(2), dp(10), dp(2), dp(10))
    addv(text(label, 12f, C.SUB, gravity = Gravity.CENTER))
    addv(text(value, 24f, if (value == "—") C.SUB else color, bold = true, gravity = Gravity.CENTER), top = dp(2))
    addv(text(unit, 11.5f, C.SUB, gravity = Gravity.CENTER))
    if (hint != null) setOnClickListener { v -> android.widget.Toast.makeText(v.context, hint, android.widget.Toast.LENGTH_LONG).show() }
}

fun Context.grid(cols: Int, cells: List<View>): View = vbox {
    cells.chunked(cols).forEach { rowCells ->
        addv(hbox { rowCells.forEach { addv(it, 0, weight = 1f) }; repeat(cols - rowCells.size) { addv(View(context), 0, weight = 1f) } })
    }
}

fun Context.switchRow(label: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): View = hbox {
    setPadding(0, dp(8), 0, dp(8))
    addv(vbox {
        addv(text(label, 15f))
        if (sub != null) addv(text(sub, 12.5f, C.SUB), top = dp(2))
    }, 0, weight = 1f)
    addv(Switch(context).apply { isChecked = checked; setOnCheckedChangeListener { _, b -> onChange(b) } }, ViewGroup.LayoutParams.WRAP_CONTENT)
}

/** 1.0.29: a switch whose one-line note says what the CURRENT state does. */
fun Context.switchRow(label: String, onNote: String, offNote: String, checked: Boolean, onChange: (Boolean) -> Unit): View = hbox {
    setPadding(0, dp(8), 0, dp(8))
    val note = text(if (checked) onNote else offNote, 12.5f, C.SUB)
    addv(vbox { addv(text(label, 15f)); addv(note, top = dp(2)) }, 0, weight = 1f)
    addv(Switch(context).apply { isChecked = checked; setOnCheckedChangeListener { _, b -> note.text = if (b) onNote else offNote; onChange(b) } }, ViewGroup.LayoutParams.WRAP_CONTENT)
}

/** 1.0.29: chips with one short note under them, the note of the chosen option only. */
fun Context.chipNoteRow(options: List<String>, selected: Int, notes: (Int) -> String, onSelect: (Int) -> Unit): View = vbox {
    val note = text(notes(selected), 12.5f, C.SUB)
    addv(chipRow(options, selected) { i -> onSelect(i); note.text = notes(i) })
    addv(note, top = dp(6))
}

/** 1.0.29: a slider with one short note that follows its value. */
fun Context.sliderRow(label: String, min: Int, max: Int, value: Int, suffix: String, note: (Int) -> String, onChange: (Int) -> Unit): View = vbox {
    val n = text(note(value), 12.5f, C.SUB)
    addv(sliderRow(label, min, max, value, suffix) { v -> n.text = note(v); onChange(v) })
    addv(n)
}

fun Context.sliderRow(label: String, min: Int, max: Int, value: Int, suffix: String, onChange: (Int) -> Unit): View = vbox {
    setPadding(0, dp(6), 0, dp(6))
    val t = text("$label: $value$suffix", 14f)
    addv(t)
    addv(SeekBar(context).apply {
        this.min = min; this.max = max; progress = value
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { t.text = "$label: $p$suffix"; if (fromUser) onChange(p) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
    })
}

fun Context.input(hint: String, numeric: Boolean = true): EditText = EditText(this).apply {
    this.hint = hint; setTextColor(C.TEXT); setHintTextColor(C.SUB); textSize = 16f
    inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
    background = rounded(C.CARD2, dp(10).toFloat()); setPadding(dp(12), dp(10), dp(12), dp(10))
}

fun Context.scroll(content: View): ScrollView = ScrollView(this).apply { isFillViewport = true; addView(content) }

fun Context.dot(color: Int): View = View(this).apply { background = rounded(color, dp(5).toFloat()); layoutParams = FrameLayout.LayoutParams(dp(10), dp(10)) }

fun fpsColor(fps: Double?, target: Int): Int = when {
    fps == null -> C.SUB
    fps >= target - 0.5 -> C.GREEN
    fps >= target * 0.75 -> C.YELLOW
    else -> C.RED
}
