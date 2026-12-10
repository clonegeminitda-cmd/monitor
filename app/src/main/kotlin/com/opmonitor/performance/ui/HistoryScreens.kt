package com.opmonitor.performance.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import com.opmonitor.performance.analysis.EnergyAnalyzer
import com.opmonitor.performance.analysis.FpsStatistics
import com.opmonitor.performance.analysis.SmoothTarget
import com.opmonitor.performance.analysis.Stats
import com.opmonitor.performance.core.Fmt
import com.opmonitor.performance.data.SessionData
import com.opmonitor.performance.data.SessionMeta

/** "Lịch sử": every app/game that has been measured, newest first. */
class HistoryScreen(act: MainActivity) : Screen(act) {
    override val title = "Game đã đo"
    private lateinit var list: LinearLayout
    private var filterDays = 0

    override fun build(): View {
        val c = act
        list = c.vbox()
        val root = c.vbox(c.dp(16)) {
            addv(c.chipRow(listOf("Tất cả", "7 ngày", "30 ngày"), listOf(0, 7, 30).indexOf(filterDays)) { i -> filterDays = listOf(0, 7, 30)[i]; load() })
            addv(list, top = c.dp(8))
        }
        load()
        return c.scroll(root)
    }

    private var loadedVersion = -1

    // sessions deleted or renamed in a sub-screen: reload when coming back
    override fun onShow() { if (loadedVersion >= 0 && loadedVersion != app.store.version) load() }

    private fun load() {
        loadedVersion = app.store.version
        app.io.execute {
            val from = if (filterDays > 0) System.currentTimeMillis() - filterDays * 86_400_000L else null
            val games = app.store.games().filter { from == null || it.lastWall >= from }
            act.runOnUiThread { render(games) }
        }
    }

    private fun render(games: List<com.opmonitor.performance.data.GameEntry>) {
        val c = act
        list.removeAllViews()
        if (games.isEmpty()) {
            list.addv(c.card {
                addv(c.text("Chưa có phiên nào", 16f, bold = true))
                addv(c.text("Hiện lớp phủ, mở game rồi chạm lớp phủ để đo.", 13f, C.SUB), top = c.dp(6))
            }, top = c.dp(8))
            return
        }
        for (g in games) {
            list.addv(c.card {
                setPadding(c.dp(12), c.dp(12), c.dp(12), c.dp(12))
                addv(c.hbox {
                    addv(ImageView(c).apply { setImageDrawable(runCatching { c.packageManager.getApplicationIcon(g.pkg) }.getOrNull()) }, c.dp(44), c.dp(44), end = c.dp(12))
                    addv(c.vbox {
                        addv(c.text(g.label, 16f, bold = true))
                        addv(c.text("${g.sessions} phiên · lần cuối ${Fmt.date(g.lastWall)}", 12.5f, C.SUB), top = c.dp(2))
                    }, 0, weight = 1f)
                    addv(c.vbox {
                        gravity = Gravity.END
                        addv(c.text(Fmt.n(g.lastAvg), 20f, fpsColor(g.lastAvg, SmoothTarget.FALLBACK), bold = true, gravity = Gravity.END))
                        addv(c.text("AVG FPS gần nhất", 11f, C.SUB, gravity = Gravity.END))
                    }, ViewGroup.LayoutParams.WRAP_CONTENT)
                })
                setOnClickListener { act.push(GameSessionsScreen(act, g.pkg, g.label)) }
            }, top = c.dp(8))
        }
    }
}

/** Sessions of one game; tick two or more to compare, or tick any to delete them (red bin at the top right). */
class GameSessionsScreen(act: MainActivity, private val pkg: String, private val label: String) : Screen(act) {
    override val title = label
    private val picked = LinkedHashSet<Long>()
    private lateinit var compareBtn: android.widget.TextView
    private val trash: View by lazy {
        TrashIcon(act).apply {
            contentDescription = "Xóa các phiên đã chọn"
            visibility = View.GONE
            layoutParams = ViewGroup.LayoutParams(act.dp(40), act.dp(40))
            setOnClickListener { confirmDelete() }
        }
    }
    override val headerAction: View get() = trash

    override fun build(): View {
        val c = act
        picked.clear(); trash.visibility = View.GONE
        val list = c.vbox()
        compareBtn = c.button("So sánh các phiên đã chọn") { if (picked.size >= 2) act.push(CompareScreen(act, picked.toList())) else act.toast("Chọn ít nhất 2 phiên để so sánh") }
        val root = c.vbox(c.dp(16)) { addv(list); addv(compareBtn, top = c.dp(12)) }
        app.io.execute {
            val sessions = app.store.sessions(pkg)
            act.runOnUiThread {
                for (s in sessions) list.addv(row(s), top = c.dp(8))
                if (sessions.isEmpty()) list.addv(c.text("Không còn phiên nào.", 14f, C.SUB))
            }
        }
        return c.scroll(root)
    }

    private fun pickedChanged() {
        compareBtn.text = "So sánh ${picked.size} phiên đã chọn"
        trash.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun confirmDelete() {
        val ids = picked.toList().takeIf { it.isNotEmpty() } ?: return
        android.app.AlertDialog.Builder(act).setTitle("Xóa ${ids.size} phiên đã chọn?").setMessage("Không thể hoàn tác.")
            .setPositiveButton("Xóa") { _, _ ->
                app.io.execute {
                    ids.forEach { app.store.delete(it) }
                    act.runOnUiThread { act.toast("Đã xóa ${ids.size} phiên"); act.refresh() }
                }
            }.setNegativeButton("Hủy", null).show()
    }

    private fun row(s: SessionMeta): View = act.card {
        val c = act
        setPadding(c.dp(10), c.dp(10), c.dp(12), c.dp(10))
        addv(c.hbox {
            addv(CheckBox(c).apply { setOnCheckedChangeListener { _, b -> if (b) picked += s.id else picked -= s.id; pickedChanged() } }, ViewGroup.LayoutParams.WRAP_CONTENT)
            addv(c.vbox {
                addv(c.text(s.title ?: Fmt.date(s.startWall), 15f, bold = true))
                addv(c.text("${Fmt.duration(s.durationS.toLong())} · 1% Low ${Fmt.n(s.low1)} · mượt ${Fmt.pct(s.smooth)} · ${Fmt.temp(s.maxTemp)} · ${Fmt.watt(s.avgPower)}" +
                    (s.extra.optDouble("battDropPct").takeIf { !it.isNaN() }?.let { " · pin " + com.opmonitor.performance.analysis.batteryDropText(it) } ?: ""), 12.5f, C.SUB), top = c.dp(2))
                s.extra.optInt("lockedS").takeIf { it > 0 }?.let { addv(c.text("Có ${Fmt.duration(it.toLong())} game tự khóa FPS", 11.5f, C.YELLOW), top = c.dp(1)) }
                s.extra.optInt("heatLockedS").takeIf { it > 0 }?.let { addv(c.text("Máy khóa FPS vì nóng ${Fmt.duration(it.toLong())}", 11.5f, C.RED), top = c.dp(1)) }
            }, 0, weight = 1f)
            addv(c.vbox {
                gravity = Gravity.END
                addv(c.text(Fmt.n(s.avgFps), 20f, fpsColor(s.avgFps, SmoothTarget.forSession(s.extra, emptyList())), bold = true, gravity = Gravity.END))
                addv(c.text("AVG FPS", 11f, C.SUB, gravity = Gravity.END))
            }, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        setOnClickListener { act.push(ReportScreen(act, s.id)) }
    }
}

/** A small red rubbish bin drawn with lines (the app ships no drawable resources). */
internal class TrashIcon(ctx: android.content.Context) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = C.RED; style = android.graphics.Paint.Style.STROKE; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
    }
    override fun onDraw(cv: android.graphics.Canvas) {
        val s = minOf(width, height) * 0.5f            // icon size: half the touch target
        val x = (width - s) / 2f; val y = (height - s) / 2f
        p.strokeWidth = s * 0.09f
        cv.drawLine(x + s * 0.1f, y + s * 0.22f, x + s * 0.9f, y + s * 0.22f, p)                      // lid
        cv.drawRect(x + s * 0.38f, y + s * 0.06f, x + s * 0.62f, y + s * 0.22f, p)                    // handle
        val path = android.graphics.Path().apply {                                                       // body
            moveTo(x + s * 0.2f, y + s * 0.32f); lineTo(x + s * 0.28f, y + s * 0.96f)
            lineTo(x + s * 0.72f, y + s * 0.96f); lineTo(x + s * 0.8f, y + s * 0.32f)
        }
        cv.drawPath(path, p)
        for (k in listOf(0.42f, 0.58f)) cv.drawLine(x + s * k, y + s * 0.42f, x + s * k, y + s * 0.84f, p)
    }
}

/**
 * Side-by-side comparison. Differences are shown as numbers (and % where meaningful); a verdict
 * is never given when test conditions (battery, charging, start temperature, duration) differ.
 */
class CompareScreen(act: MainActivity, private val ids: List<Long>) : Screen(act) {
    override val title = "So sánh"

    override fun build(): View {
        val c = act
        val root = c.vbox(c.dp(16)) { addv(c.text("Đang tải…", 14f, C.SUB)) }
        app.io.execute {
            val data = ids.mapNotNull { app.store.load(it) }.sortedBy { it.meta.startWall }
            act.runOnUiThread { render(root, data) }
        }
        return c.scroll(root)
    }

    private class Row(val label: String, val values: List<Double?>, val decimals: Int, val unit: String, val higherIsBetter: Boolean?)

    private fun render(root: LinearLayout, data: List<SessionData>) {
        val c = act
        root.removeAllViews()
        // each session against its own target (1.0.28: from its first minute)
        val targets = data.map { SmoothTarget.forSession(it.meta.extra, it.seconds) }
        // 1.0.30: whole session, as in the report's cells; the "bỏ game khóa" rows leave the game's own caps out
        val f = data.mapIndexed { i, it -> FpsStatistics.summarize(it.frames, it.seconds, targets[i]) }
        val anyCap = data.any { it.scope.excluded.isNotEmpty() }
        val nc = data.mapIndexed { i, it -> if (it.scope.excluded.isEmpty()) f[i] else FpsStatistics.summarize(it.scope.frames, it.scope.seconds, targets[i]) }
        val e = data.map { EnergyAnalyzer.summarize(it.seconds) }
        val rows = listOfNotNull(
            Row("AVG FPS", f.map { it.avgFps }, 1, "", true), Row("MAX FPS", f.map { it.maxFps }, 1, "", true),
            Row("MIN FPS", f.map { it.minFps }, 1, "", true), Row("1% Low", f.map { it.low1 }, 1, "", true),
            Row("1% Low (khung)", f.map { it.low1Frame }, 1, "", true),
            Row("AVG bỏ game khóa", nc.map { it.avgFps }, 1, "", true).takeIf { anyCap },
            Row("1% Low bỏ game khóa", nc.map { it.low1 }, 1, "", true).takeIf { anyCap },
            Row("Máy khóa vì nóng", data.map { it.heatLockedSeconds.toDouble() }, 0, " s", false).takeIf { data.any { it.heatLockedSeconds > 0 } },
            Row("5% Low (khung)", f.map { it.low5 }, 1, "", true), Row("0.1% Low (khung)", f.map { it.low01 }, 1, "", true),
            Row("Mốc mượt (FPS)", targets.map { it.toDouble() }, 0, "", null),
            Row("Mượt", f.map { it.smoothnessPct }, 1, "%", true),
            Row("Số lần giật", data.map { it.scopedEvents.size.toDouble() }, 0, "", false),
            Row("Nhiệt pin cao nhất", data.map { Stats.of(it.seconds.map { s -> s.tempBattery }).max }, 1, "°C", false),
            Row("Công suất TB", e.map { it.avgPowerW }, 2, " W", false),
            Row("Năng lượng", e.map { it.energyWh?.times(1000) }, 0, " mWh", null),
            Row("Pin tụt", e.map { it.batteryDropPct }, 0, "%", false),
            Row("CPU bận TB", data.map { Stats.of(it.seconds.map { s -> s.cpuTotal }).avg }, 0, "%", null),
            Row("GPU bận TB", data.map { Stats.of(it.seconds.map { s -> s.gpu }).avg }, 0, "%", null),
            Row("CPU sức thực TB", data.map { Stats.of(it.seconds.map { s -> s.cpuLoadPct }).avg }, 0, "%", null),
            Row("GPU sức thực TB", data.map { Stats.of(it.seconds.map { s -> s.gpuLoadPct }).avg }, 0, "%", null),
        )
        root.addv(c.card {
            addv(c.hbox {
                addv(c.text("", 12f), 0, weight = 1.3f)
                data.forEachIndexed { i, d -> addv(c.text("#${i + 1}\n" + Fmt.date(d.meta.startWall).substring(0, 10), 11.5f, C.SUB, gravity = Gravity.END), 0, weight = 1f) }
                if (data.size == 2) addv(c.text("Chênh", 11.5f, C.SUB, gravity = Gravity.END), 0, weight = 1f)
            })
            val locked = data.mapIndexedNotNull { i, d -> d.scope.excludedSeconds.takeIf { it > 0 }?.let { "#${i + 1} bỏ ${Fmt.duration(it.toLong())}" } }
            if (locked.isNotEmpty()) addv(c.text("Hàng \"bỏ game khóa\" không tính đoạn game tự khóa FPS (" + locked.joinToString(", ") + ").", 11.5f, C.YELLOW), top = c.dp(4))
            for (r in rows) {
                addv(c.divider(), h = 1, top = c.dp(6))
                addv(c.hbox {
                    setPadding(0, c.dp(6), 0, 0)
                    addv(c.text(r.label, 13f, C.SUB), 0, weight = 1.3f)
                    r.values.forEach { v -> addv(c.text(if (v == null) Fmt.NA else Fmt.n(v, r.decimals) + r.unit, 13.5f, gravity = Gravity.END), 0, weight = 1f) }
                    if (data.size == 2) {
                        val a = r.values[0]; val b = r.values[1]
                        val txt = if (a == null || b == null) Fmt.NA else {
                            val dlt = b - a
                            (if (dlt >= 0) "+" else "") + Fmt.n(dlt, r.decimals) + if (a != 0.0 && r.unit != "%") " (${if (dlt >= 0) "+" else ""}${Fmt.n(dlt / a * 100, 0)}%)" else ""
                        }
                        val good = if (a == null || b == null || r.higherIsBetter == null || a == b) C.TEXT else if ((b > a) == r.higherIsBetter) C.GREEN else C.RED
                        addv(c.text(txt, 12.5f, good, gravity = Gravity.END), 0, weight = 1f)
                    }
                })
            }
        })

        // conditions
        root.addv(c.sectionTitle("ĐIỀU KIỆN THỬ"))
        root.addv(c.card {
            data.forEachIndexed { i, d ->
                val x = d.meta.extra
                addv(c.text("#${i + 1}: ${Fmt.duration(d.meta.durationS.toLong())} · pin đầu ${Fmt.pct(x.optDouble("startBattery").takeIf { !it.isNaN() })} · nhiệt đầu ${Fmt.temp(x.optDouble("startTemp").takeIf { !it.isNaN() })} · ${if (x.optBoolean("charging")) "có sạc" else "không sạc"} · ${com.opmonitor.performance.core.ResolutionName.label(x.optString("gameRes").ifEmpty { "màn " + x.optString("resolution") })}", 12.5f, C.SUB), top = c.dp(4))
            }
            val warn = conditionsDiffer(data)
            addv(c.text(if (warn.isEmpty()) "Điều kiện các phiên gần giống nhau."
                else "Điều kiện khác nhau, chưa so được: " + warn.joinToString("; ") + ".", 13f, if (warn.isEmpty()) C.TEXT else C.YELLOW), top = c.dp(10))
        })
    }

    private fun conditionsDiffer(d: List<SessionData>): List<String> {
        val out = ArrayList<String>()
        val batt = d.map { it.meta.extra.optDouble("startBattery") }.filter { !it.isNaN() }
        if (batt.size == d.size && (batt.maxOrNull()!! - batt.minOrNull()!!) > 15) out += "mức pin ban đầu lệch >15%"
        val temp = d.map { it.meta.extra.optDouble("startTemp") }.filter { !it.isNaN() }
        if (temp.size == d.size && (temp.maxOrNull()!! - temp.minOrNull()!!) > 3) out += "nhiệt độ ban đầu lệch >3°C"
        if (d.map { it.meta.extra.optBoolean("charging") }.distinct().size > 1) out += "phiên có/không cắm sạc"
        val dur = d.map { it.meta.durationS.toDouble() }
        if (dur.maxOrNull()!! > dur.minOrNull()!! * 1.5) out += "thời lượng chênh nhiều"
        if (d.map { it.meta.extra.optString("resolution") }.distinct().size > 1) out += "độ phân giải khác"
        if (d.map { it.meta.extra.optString("gameRes") }.filter { it.isNotEmpty() }.distinct().size > 1) out += "độ phân giải game khác"
        return out
    }
}
