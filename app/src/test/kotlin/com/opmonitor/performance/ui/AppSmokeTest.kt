package com.opmonitor.performance.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.opmonitor.performance.OpmApp
import com.opmonitor.performance.data.Exporter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.opmonitor.performance.monitoring.LiveSnapshot
import com.opmonitor.performance.monitoring.SessionRecorder
import com.opmonitor.performance.overlay.OverlayView
import com.opmonitor.performance.monitoring.SfLatency
import com.opmonitor.performance.monitoring.SysMetrics
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Smoke test on Robolectric (JVM Android framework, NOT a real phone): saves a synthetic session
 * to the real SQLite schema, then opens every screen to catch crashes in view building, database
 * queries and export. It says nothing about SurfaceFlinger/ADB behaviour on OnePlus 13.
 */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [36], application = OpmApp::class, manifest = Config.NONE)
class AppSmokeTest {
    private val S = 1_000_000_000L

    private fun app() = RuntimeEnvironment.getApplication() as OpmApp

    /** Waits for the app's IO thread, then runs what it posted to the main thread. */
    private fun settle() {
        repeat(3) {
            app().io.submit {}.get()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** ~62 s at ~60 fps with a 10 s hole (ADB polls failing) and one 120 ms hitch. */
    private fun recordSession(pkg: String, fpsBase: Double): Long {
        val start = 100 * S
        val rec = SessionRecorder(pkg, "Game $pkg", start, System.currentTimeMillis())
        val frames = ArrayList<Long>()
        var t = start
        val period = (1000.0 / fpsBase * 1_000_000).toLong()
        while (t < start + 64 * S) { t += if (t in start + 20 * S until start + 20 * S + period) 120_000_000L else period; frames += t }
        var poll = start + S / 2
        while (poll <= start + 63 * S) {
            val inHole = poll in start + 30 * S..start + 40 * S
            if (!inHole) {
                val window = frames.filter { it <= poll }.takeLast(127).toLongArray() // FrameTracker keeps 127 frames
                rec.frames.ingest(SfLatency(16_666_666L, window, window.size, 0, 127), poll, false)
                rec.pollOk++
            } else rec.pollFailures++
            rec.addMetrics(SysMetrics(tNs = poll, cpuTotal = 35.0, cpuPrime = 60.0, cpuPerf = 25.0, primeCores = listOf(6, 7),
                gpu = 55.0, tempBattery = 36.0 + (poll - start) / S * 0.05, powerW = 4.2, batteryPct = 80.0, charging = false,
                freqPrimeMhz = 3900.0, capPrimeMhz = 4320.0, threadPct = if (poll in start + 19 * S..start + 21 * S) 99.0 else 60.0,
                threadName = "UnityMain", gameCpuPct = 22.0, psiCpuMs = 20.0, psiMemMs = 0.0, psiIoMs = 1.0,
                gpuMhz = 550.0, gpuLoadPct = 27.5, gpuGamePct = 48.0, freqPerfMhz = 2600.0,
                cpuLoadPct = 24.0, cpuLoadPrime = 54.0, cpuLoadPerf = 18.0))
            rec.finalizeSeconds(poll)
            poll += S / 2
        }
        rec.layersUsed += "SurfaceView[$pkg/$pkg.Main]#0"
        rec.renderSize = com.opmonitor.performance.monitoring.RenderSize(2112, 960, 3168, 1440)
        rec.renderSizes["2112×960"] = 3
        app().store.save(rec, app().engine.batteryModel.calibration())
        return app().store.sessions(pkg).first().id
    }

    private fun texts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    @Test fun sessionRoundTripAndAllScreens() {
        val id1 = recordSession("com.example.game", 60.0)
        val id2 = recordSession("com.example.game", 58.0)

        val data = app().store.load(id1)
        assertNotNull(data)
        data!!
        // The 10 s hole must stay null (never 0) in storage.
        val holes = data.seconds.count { it.fps == null }
        assertTrue("expected missing seconds, got $holes", holes in 8..13)
        assertTrue(data.seconds.none { it.fps == 0.0 })
        assertTrue(data.frames.size > 2500)
        // culprit sources survive the database round trip, and the 120 ms hitch at 20 s names the saturated thread
        assertTrue(data.seconds.any { it.threadName == "UnityMain" && it.threadPct == 99.0 && it.freqPrimeMhz == 3900.0 })
        assertTrue(data.seconds.any { it.gpuLoadPct == 27.5 && it.gpuGamePct == 48.0 && it.gpuMhz == 550.0 })
        assertTrue(Exporter.csv(data).lines().first().contains("gpu_load_pct,gpu_game_pct"))
        // CPU "% sức thực" (1.0.15) survives the round trip and is exported
        assertTrue(data.seconds.any { it.cpuLoadPct == 24.0 && it.cpuLoadPrime == 54.0 && it.cpuLoadPerf == 18.0 })
        assertTrue(Exporter.csv(data).lines().first().contains("cpu_load_pct,cpu_load_prime_pct,cpu_load_perf_pct"))
        val hitch = data.scopedEvents.first { it.tMs in 19_000..22_000 }
        assertEquals(com.opmonitor.performance.analysis.Culprit.THREAD,
            com.opmonitor.performance.analysis.CulpritAnalyzer.classify(hitch, data.seconds, 4320.0, 3532.8).main)
        assertTrue(Exporter.csv(data).lines().first().contains("top_thread_pct"))

        val json = JSONObject(Exporter.json(data, 45))
        assertEquals(1, json.getInt("schemaVersion"))
        val csv = Exporter.csv(data)
        assertTrue(csv.lines().size > 50)

        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = ctl.get()
        for (tab in 0..3) { act.showTab(tab); settle() }
        act.showTab(1); settle()
        val root = act.window.decorView
        assertTrue(texts(root).any { it.contains("Game com.example.game") })

        act.push(GameSessionsScreen(act, "com.example.game", "Game")); settle()
        act.push(ReportScreen(act, id1)); settle()
        val report = texts(root)
        assertTrue(report.any { it.contains("VARIANCE") })
        assertTrue(report.contains("PIN TỤT"))
        // FPS chart, CPU % / GPU % chart and CPU / GPU clock chart
        fun charts(v: View): Int = (if (v is com.opmonitor.performance.ui.ChartView) 1 else 0) + if (v is ViewGroup) (0 until v.childCount).sumOf { charts(v.getChildAt(it)) } else 0
        assertTrue(report.contains("CPU % · GPU %") && report.contains("XUNG CPU · GPU"))
        assertTrue(report.any { it.contains("Xung Prime") } && report.any { it.contains("Xung GPU") } && report.any { it.contains("GPU bận") })
        assertTrue(report.contains("GPU sức thực (TB / cao nhất)") && report.contains("CPU sức thực (TB / cao nhất)"))
        // summary card: CPU/GPU sức thực numbers and their chart
        assertTrue(report.count { it == "CPU sức thực" } >= 2 && report.count { it == "GPU sức thực" } >= 2)
        assertTrue(report.any { it.contains("■ CPU sức thực") } && report.any { it.contains("■ GPU sức thực") })
        assertTrue(report.any { it.endsWith(" · 2112×960") })                       // game resolution next to the duration
        assertTrue(report.any { it.startsWith("2112×960 · 960p · giữa HD và FHD (hiển thị trên 3168×1440 · 2K (QHD+))") })
        val stats = com.opmonitor.performance.analysis.FpsStatistics.summarize(data.frames, data.seconds, 45)
        assertTrue(stats.low1!! <= stats.avgFps!!)
        assertTrue(charts(root) >= 5) // + the folded frame-time chart
        // compact report: verdict line on top, details folded until tapped
        assertTrue(report.any { it.startsWith("Nghi phạm chính") || it.startsWith("Không phát hiện khựng") || it.contains("khựng nhẹ") })
        fun views(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out }
        val foldHead = views(root).first { it is TextView && it.text.startsWith("▸  CPU, GPU") }
        val cpuRow = views(root).first { it is TextView && it.text == "Nhân bận nhất (TB / cao nhất)" }
        fun shown(v: View): Boolean { var x: View? = v; while (x != null) { if (x.visibility != View.VISIBLE) return false; x = x.parent as? View }; return true }
        assertTrue(!shown(cpuRow))
        foldHead.performClick(); settle()
        assertTrue(shown(cpuRow))
        assertTrue((foldHead as TextView).text.startsWith("▾"))
        act.push(CompareScreen(act, listOf(id1, id2))); settle()
        assertTrue(texts(root).any { it.contains("AVG FPS") })
        while (act.pop()) settle()

        app().prefs.overlayMode = 2
        act.showTab(3); settle()
        act.refresh(); settle()
        ctl.pause().stop().destroy()

        app().store.delete(id1)
        assertNull(app().store.load(id1))
    }

    /** Sessions as seen on Android 16 before the fix: flip counter only, or no FPS at all. */
    private fun recordDegraded(pkg: String, withFlips: Boolean): Long {
        val start = 100 * S
        val rec = SessionRecorder(pkg, "Game $pkg", start, System.currentTimeMillis())
        var poll = start + S / 2; var flips = 50_000L
        while (poll <= start + 33 * S) {
            if (withFlips) { rec.flips.add(poll, flips); flips += 29 }
            rec.addMetrics(SysMetrics(tNs = poll, cpuTotal = 40.0, tempBattery = 38.0, powerW = 5.0, batteryPct = 60.0, charging = false))
            rec.finalizeSeconds(poll); poll += S / 2
        }
        app().store.save(rec, app().engine.batteryModel.calibration())
        return app().store.sessions(pkg).first().id
    }

    @Test fun reportsForEstimatedAndFpsLessSessions() {
        val est = recordDegraded("com.example.flip", true)
        val none = recordDegraded("com.example.nofps", false)
        val d = app().store.load(est)!!
        assertTrue(d.seconds.count { it.fps != null } >= 25)
        assertNull(app().store.load(none)!!.seconds.firstOrNull { it.fps != null })
        JSONObject(Exporter.json(d, 45)); Exporter.csv(app().store.load(none)!!)
        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = ctl.get()
        act.push(ReportScreen(act, est)); settle()
        val t = texts(act.window.decorView)
        assertTrue(t.any { it.contains("Bộ đếm khung hợp thành") })
        assertTrue("AVG should be ~58", t.any { it == "58,0" })
        act.push(ReportScreen(act, none)); settle()
        act.push(CompareScreen(act, listOf(est, none))); settle()
        act.showTab(1); settle()
        assertTrue(texts(act.window.decorView).any { it.contains("Game com.example.nofps") })
        ctl.pause().stop().destroy()
    }

    private fun snapshot(full: Boolean, running: Boolean = true, note: String? = null) = LiveSnapshot(
        running = running, adbConnected = full, pkg = "com.example.game", label = "Game", recording = full, sessionSeconds = 75,
        fps = if (full) 59.7 else null, frameTimeMs = if (full) 16.7 else null, low1Recent = if (full) 41.0 else null,
        fpsStatus = if (full) "SurfaceFlinger" else "Chưa có dữ liệu khung hình",
        sys = if (full) SysMetrics(tNs = 1, cpuTotal = 33.0, cpuCores = DoubleArray(8) { it * 10.0 }, cpuPrime = 70.0, cpuPerf = 25.0,
            primeCores = listOf(6, 7), gpu = 48.0, tempBattery = 37.5, tempCpu = 61.0, powerW = 5.1, ramUsedMb = 7300.0, batteryPct = 70.0)
        else SysMetrics(tNs = 1),
        recentFps = if (full) List(60) { 58.0 + it % 3 } else List(60) { null },
        recentFrameTimes = if (full) FloatArray(120) { 16.7f + (it % 7) } else FloatArray(0), layer = null, note = note,
    )

    /** Live card and every overlay mode must render both full data and all-missing data. */
    @Test fun liveViewsRenderWithAndWithoutData() {
        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = ctl.get()
        val home = HomeScreen(act)
        act.push(home); settle()
        val render = HomeScreen::class.java.getDeclaredMethod("renderLive", LiveSnapshot::class.java).apply { isAccessible = true }
        render.invoke(home, snapshot(true)); render.invoke(home, snapshot(false)); settle()
        val p = app().prefs
        fun draw(v: OverlayView): Pair<Int, Int> {
            v.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            assertTrue(v.measuredWidth > 0 && v.measuredHeight > 0)
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            v.draw(Canvas(Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)))
            return v.measuredWidth to v.measuredHeight
        }
        p.setOverlayItem("cpu", true); p.setOverlayItem("gpu", true)
        for (mode in 0..2) for (horizontal in listOf(false, true)) for (full in listOf(true, false)) for (line in listOf(true, false)) {
            p.overlayMode = mode; p.overlayHorizontal = horizontal; p.overlayFpsLine = line
            val v = OverlayView(act, p)
            v.reconfigure(); v.snapshot = snapshot(full)
            draw(v)
        }
        // idle pill, then the outcome note right after a run stops, never stale notes on a fresh overlay
        val v = OverlayView(act, p)
        v.snapshot = snapshot(false, running = false, note = "Đã lưu cũ")
        val idle = draw(v)
        v.snapshot = snapshot(true)
        val running = draw(v)
        assertTrue(running.second > idle.second)
        v.snapshot = snapshot(false, running = false, note = "Đã lưu Game · 1:15")
        val noted = draw(v)
        assertTrue(noted != idle) // the outcome replaces the "Đo FPS" pill (text widths are not real under Robolectric)
        // 1.0.25: with the lock setting on, the view itself still takes taps and drags (the window flag does the pass-through)
        p.overlayLocked = true
        var taps = 0; var drags = 0
        val lv = OverlayView(act, p)
        lv.onTap = { taps++ }; lv.onDrag = { _, _ -> drags++ }
        fun ev(action: Int, t: Long, x: Float) = android.view.MotionEvent.obtain(0L, t, action, x, 10f, 0)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2)) // past the double-tap guard
        assertTrue(lv.onTouchEvent(ev(android.view.MotionEvent.ACTION_DOWN, 0, 10f)))
        lv.onTouchEvent(ev(android.view.MotionEvent.ACTION_UP, 100, 10f))
        assertEquals(1, taps)
        lv.onTouchEvent(ev(android.view.MotionEvent.ACTION_DOWN, 0, 10f))
        lv.onTouchEvent(ev(android.view.MotionEvent.ACTION_MOVE, 50, 300f))
        lv.onTouchEvent(ev(android.view.MotionEvent.ACTION_UP, 100, 300f))
        assertEquals(1, taps); assertTrue(drags >= 1)
        p.overlayLocked = false
        ctl.pause().stop().destroy()
    }

    /** 120 fps for 60 s, except a 30 FPS map (game cap) from 20 s to 32 s. */
    private fun recordLocked(pkg: String): Long {
        val start = 100 * S
        val rec = SessionRecorder(pkg, "Game $pkg", start, System.currentTimeMillis())
        val frames = ArrayList<Long>()
        var t = start
        while (t < start + 61 * S) { t += if (t in start + 20 * S until start + 32 * S) 33_333_333L else 8_333_333L; frames += t }
        var poll = start + S / 2
        while (poll <= start + 60 * S) {
            val window = frames.filter { it <= poll }.takeLast(127).toLongArray()
            rec.frames.ingest(SfLatency(8_333_333L, window, window.size, 0, 127), poll, false)
            rec.addMetrics(SysMetrics(tNs = poll, cpuTotal = 35.0, gpu = 55.0, tempBattery = 36.0, powerW = 4.2, batteryPct = 80.0, charging = false))
            rec.finalizeSeconds(poll)
            poll += S / 2
        }
        app().store.save(rec, app().engine.batteryModel.calibration())
        return app().store.sessions(pkg).first().id
    }

    @Test fun gameCappedStretchIsExcludedAndCanBePutBack() {
        val id = recordLocked("com.example.open")
        val meta = app().store.sessions("com.example.open").first()
        // 1.0.30: list numbers are the whole session; the game-capped time is only left out of the yellow line
        assertTrue("avg ${meta.avgFps}", meta.avgFps!! < 110)
        assertTrue(meta.extra.optInt("lockedS") in 12..14)
        val d = app().store.load(id)!!
        assertEquals(1, d.locks.size)
        assertEquals(30, d.locks[0].capFps)
        val json = JSONObject(Exporter.json(d, 60))
        assertEquals(1, json.getJSONArray("fpsLockSegments").length())
        assertTrue(json.getJSONObject("statisticsWholeSession").getDouble("avgFps") < 110) // 6120 frames in 60 s = 102
        assertTrue(Exporter.csv(d).contains("fps_lock_excluded"))

        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = ctl.get()
        act.push(ReportScreen(act, id)); settle()
        val root = act.window.decorView
        assertTrue(texts(root).any { it.startsWith("Game tự khóa 30 FPS") })
        val yellow = texts(root).first { it.startsWith("Bỏ ") && it.contains("game tự khóa FPS: AVG") }
        assertTrue(yellow, Regex("AVG (\\d+)").find(yellow)!!.groupValues[1].toInt() >= 118)
        // the yellow line sits above the AVG cell
        val all = texts(root); assertTrue(all.indexOf(yellow) < all.indexOf("AVG"))
        // tap the stretch: it counts again, list numbers follow
        fun find(v: View): View? {
            if (v is ViewGroup) {
                if (v.hasOnClickListeners() && texts(v).any { it.startsWith("Game tự khóa") }) return v
                for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        find(root)!!.performClick(); settle()
        assertTrue(texts(root).any { it == "Đang tính" })
        assertTrue(texts(root).none { it.contains("game tự khóa FPS: AVG") })
        val after = app().store.sessions("com.example.open").first()
        assertTrue("avg ${after.avgFps}", after.avgFps!! < 110)
        assertEquals(0, after.extra.optInt("lockedS"))
        assertEquals(0, app().store.load(id)!!.scope.excludedSeconds)
        ctl.pause().stop().destroy()

        // sessions saved by older versions get their list numbers recomputed
        app().store.writableDatabase.execSQL("UPDATE session SET avg_fps = 1, extra = '{}' WHERE id = $id")
        assertEquals(1, app().store.upgradeHeadlines())
        assertTrue(app().store.sessions("com.example.open").first().avgFps!! in 95.0..110.0)
        assertEquals(0, app().store.upgradeHeadlines())
    }

    @Test fun tickedSessionsAreDeletedFromTheRedBin() {
        recordLocked("com.example.del"); recordLocked("com.example.del")
        assertEquals(2, app().store.sessions("com.example.del").size)
        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = ctl.get()
        act.push(GameSessionsScreen(act, "com.example.del", "Game")); settle()
        val root = act.window.decorView
        fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        val bin = all(root).first { it is TrashIcon }
        assertEquals(View.GONE, bin.visibility)
        all(root).filterIsInstance<android.widget.CheckBox>().first().isChecked = true
        assertEquals(View.VISIBLE, bin.visibility)
        bin.performClick(); settle()
        val dlg = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() as android.app.AlertDialog
        assertTrue(dlg.isShowing)
        dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick(); settle()
        assertEquals(1, app().store.sessions("com.example.del").size)
        assertEquals(View.GONE, all(act.window.decorView).first { it is TrashIcon }.visibility)
        ctl.pause().stop().destroy()
    }

    /** Every text of the one-line and Pro layouts must end inside the measured overlay. */
    @Test fun overlayTextFitsMeasuredSize() {
        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = ctl.get()
        val p = app().prefs
        val keys = listOf("fps", "ft", "low1", "cpu", "prime", "gpu", "ram", "temp", "tcpu", "power", "time")
        val picks = listOf(listOf("fps", "low1"), listOf("fps", "ft", "low1"), listOf("low1", "cpu", "gpu", "time"), keys)
        for (mode in 0..2) for (horizontal in listOf(false, true)) for (pick in picks) {
            p.overlayMode = mode; p.overlayHorizontal = horizontal
            for (k in keys) p.setOverlayItem(k, k in pick)
            val v = OverlayView(act, p)
            v.reconfigure(); v.snapshot = snapshot(true)
            v.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            val w = v.measuredWidth.toFloat(); val h = v.measuredHeight.toFloat()
            var drawn = 0
            val canvas = object : Canvas(Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)) {
                override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                    val tw = paint.measureText(text)
                    val (l, r) = when (paint.textAlign) { Paint.Align.RIGHT -> x - tw to x; Paint.Align.CENTER -> x - tw / 2 to x + tw / 2; else -> x to x + tw }
                    assertTrue("mode $mode horiz $horizontal $pick: '$text' at $l..$r outside 0..$w", l >= -0.5f && r <= w + 0.5f)
                    assertTrue("mode $mode horiz $horizontal $pick: '$text' baseline $y below $h", y <= h + 0.5f)
                    drawn++
                }
            }
            v.draw(canvas)
            assertTrue(drawn > 0)
        }
        ctl.pause().stop().destroy()
    }

    /** A database written by 1.0.6 (schema 1) opens in 1.0.7: columns are added, old rows read back with nulls. */
    @Test fun databaseUpgradeKeepsOldSessions() {
        app().store.close()
        val f = app().getDatabasePath("sessions.db")
        f.delete()
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(f, null).use { db ->
            db.execSQL("""CREATE TABLE session(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT NOT NULL, app_label TEXT, title TEXT,
                start_wall INTEGER, end_wall INTEGER, duration_s INTEGER, avg_fps REAL, low1 REAL, smooth REAL, max_temp REAL,
                avg_power REAL, device TEXT, extra TEXT)""")
            db.execSQL("""CREATE TABLE sample(session_id INTEGER, t INTEGER, fps REAL, ft REAL, cpu REAL, prime REAL, perf REAL, cores TEXT,
                gpu REAL, gpu_mhz REAL, t_batt REAL, t_cpu REAL, t_gpu REAL, t_skin REAL, power REAL, ram REAL, batt REAL,
                charging INTEGER, thermal INTEGER, flags INTEGER, PRIMARY KEY(session_id, t))""")
            db.execSQL("CREATE TABLE frames(session_id INTEGER PRIMARY KEY, ft BLOB, endms BLOB)")
            db.execSQL("CREATE TABLE event(session_id INTEGER, t_ms INTEGER, kind TEXT, severity TEXT, ft REAL, dur INTEGER, note TEXT)")
            db.execSQL("INSERT INTO session(pkg, app_label, start_wall, end_wall, duration_s, avg_fps, device, extra) VALUES('com.old.game', 'Old', 1, 2, 20, 60, '{}', '{}')")
            for (t in 0 until 20) db.execSQL("INSERT INTO sample(session_id, t, fps, cpu, flags) VALUES(1, $t, 60, 30, 0)")
            db.version = 1
        }
        val store = com.opmonitor.performance.data.SessionStore(app())
        val d = store.load(1)!!
        assertEquals(20, d.seconds.size)
        assertTrue(d.seconds.all { it.fps == 60.0 && it.threadPct == null && it.psiMemMs == null && it.gpuLoadPct == null && it.gpuGamePct == null })
        assertEquals(1, store.upgradeHeadlines())
        store.close()
    }
}
