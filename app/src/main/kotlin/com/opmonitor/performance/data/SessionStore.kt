package com.opmonitor.performance.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import com.opmonitor.performance.OpmApp
import com.opmonitor.performance.analysis.EnergyAnalyzer
import com.opmonitor.performance.analysis.FpsStatistics
import com.opmonitor.performance.analysis.SmoothTarget
import com.opmonitor.performance.analysis.FpsScope
import com.opmonitor.performance.analysis.FrameSeries
import com.opmonitor.performance.analysis.LockDetector
import com.opmonitor.performance.analysis.LockSegment
import com.opmonitor.performance.analysis.LockKind
import com.opmonitor.performance.analysis.Stats
import com.opmonitor.performance.analysis.StutterAnalyzer
import com.opmonitor.performance.model.SecondSample
import com.opmonitor.performance.model.Severity
import com.opmonitor.performance.model.StutterEvent
import com.opmonitor.performance.model.StutterKind
import com.opmonitor.performance.monitoring.DualCellBatteryModel
import com.opmonitor.performance.monitoring.SessionRecorder
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Session metadata + the headline numbers shown in lists (full report is recomputed on open). */
data class SessionMeta(
    val id: Long, val pkg: String, val appLabel: String, val title: String?,
    val startWall: Long, val endWall: Long, val durationS: Int,
    val avgFps: Double?, val low1: Double?, val smooth: Double?, val maxTemp: Double?, val avgPower: Double?,
    val device: JSONObject, val extra: JSONObject,
)

data class GameEntry(val pkg: String, val label: String, val sessions: Int, val lastWall: Long, val bestAvg: Double?, val lastAvg: Double?)

class SessionData(val meta: SessionMeta, val seconds: List<SecondSample>, val frames: FrameSeries, val events: List<StutterEvent>) {
    /** Capped stretches, the game's own or the phone's heat cap (detected on every load, so old sessions get them too). */
    val locks: List<LockSegment> by lazy { LockDetector.detect(frames, seconds) }
    /** Start seconds of detected stretches whose default the user reversed (stored as "lockIncluded"). */
    val included: Set<Int> get() = includedOf(meta.extra)
    /** The session without the game-capped stretches: the "bỏ game tự khóa" numbers and stutter events. */
    val scope: FpsScope by lazy { FpsScope.of(frames, seconds, FpsScope.excludedOf(locks, included)) }
    /** Seconds the phone itself capped the frame rate because of heat (kept in every number). */
    val heatLockedSeconds: Int get() = locks.filter { it.kind == LockKind.THERMAL && it !in scope.excluded }.sumOf { it.seconds }
    /** Stutter events of [scope] (stored events may predate exclusion, so they are recomputed). */
    val scopedEvents: List<StutterEvent> by lazy { StutterAnalyzer.analyze(scope.frames, scope.timeline) }

    companion object {
        fun includedOf(extra: JSONObject): Set<Int> =
            extra.optJSONArray("lockIncluded")?.let { a -> (0 until a.length()).map { a.optInt(it) }.toSet() } ?: emptySet()
    }
}

/** SQLite storage (framework SQLiteOpenHelper; batch writes in one transaction per session). */
class SessionStore(private val app: OpmApp) : SQLiteOpenHelper(app, "sessions.db", null, 5) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE session(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT NOT NULL, app_label TEXT, title TEXT,
            start_wall INTEGER, end_wall INTEGER, duration_s INTEGER, avg_fps REAL, low1 REAL, smooth REAL, max_temp REAL,
            avg_power REAL, device TEXT, extra TEXT)""")
        db.execSQL("""CREATE TABLE sample(session_id INTEGER, t INTEGER, fps REAL, ft REAL, cpu REAL, prime REAL, perf REAL, cores TEXT,
            gpu REAL, gpu_mhz REAL, t_batt REAL, t_cpu REAL, t_gpu REAL, t_skin REAL, power REAL, ram REAL, batt REAL,
            charging INTEGER, thermal INTEGER, flags INTEGER, ${(CULPRIT_COLUMNS + GPU_COLUMNS + CPU_LOAD_COLUMNS + GPU_CAP_COLUMNS).joinToString("") { "${it.first} ${it.second}, " }}PRIMARY KEY(session_id, t))""")
        db.execSQL("CREATE TABLE frames(session_id INTEGER PRIMARY KEY, ft BLOB, endms BLOB)")
        db.execSQL("CREATE TABLE event(session_id INTEGER, t_ms INTEGER, kind TEXT, severity TEXT, ft REAL, dur INTEGER, note TEXT)")
        db.execSQL("CREATE INDEX sample_s ON sample(session_id)")
        db.execSQL("CREATE INDEX event_s ON event(session_id)")
        db.execSQL("CREATE INDEX session_pkg ON session(pkg, start_wall)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) for ((c, type) in CULPRIT_COLUMNS) db.execSQL("ALTER TABLE sample ADD COLUMN $c $type")
        if (oldVersion < 3) for ((c, type) in GPU_COLUMNS) db.execSQL("ALTER TABLE sample ADD COLUMN $c $type")
        if (oldVersion < 4) for ((c, type) in CPU_LOAD_COLUMNS) db.execSQL("ALTER TABLE sample ADD COLUMN $c $type")
        if (oldVersion < 5) for ((c, type) in GPU_CAP_COLUMNS) db.execSQL("ALTER TABLE sample ADD COLUMN $c $type")
    }

    @Volatile var version = 0; private set   // bumped on every change so screens can refresh

    fun deviceSnapshot(): JSONObject {
        val p = app.caps.deviceProps
        return JSONObject().put("model", Build.MODEL).put("device", Build.DEVICE).put("manufacturer", Build.MANUFACTURER)
            .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("build", Build.DISPLAY)
            .put("fingerprint", Build.FINGERPRINT).put("oplusrom", p["ro.build.version.oplusrom"] ?: "")
            .put("ota", p["ro.build.version.ota"] ?: "").put("soc", p["ro.soc.model"] ?: com.opmonitor.performance.core.Compat.socModel())
    }

    fun save(rec: SessionRecorder, cal: DualCellBatteryModel.Calibration) {
        val frames = rec.frameSeries()
        val secs = rec.seconds
        val target = SmoothTarget.of(secs) ?: SmoothTarget.FALLBACK
        val locks = LockDetector.detect(frames, secs)
        val scope = FpsScope.of(frames, secs, FpsScope.excludedOf(locks, emptySet()))
        // 1.0.30: list numbers are the whole session, as in the report's top cells
        val fps = FpsStatistics.summarize(frames, secs, target)
        val energy = EnergyAnalyzer.summarize(secs)
        val events = StutterAnalyzer.analyze(scope.frames, scope.timeline)
        val metrics = app.resources.displayMetrics
        val extra = JSONObject()
            .put("smoothTarget", target)
            .put("layers", rec.layersUsed.joinToString("\n"))
            .put("pollOk", rec.pollOk).put("pollFail", rec.pollFailures).put("overflows", rec.frames.overflowCount)
            .put("resolution", "${maxOf(metrics.widthPixels, metrics.heightPixels)}x${minOf(metrics.widthPixels, metrics.heightPixels)}")
            .put("refreshHz", secs.lastOrNull()?.let { app.engine.latest?.sys?.refreshHz } ?: JSONObject.NULL)
            .put("powerDomain", cal.domain.name).put("powerFactor", cal.factor).put("powerConfidence", cal.confidence.name)
            .put("powerNotes", cal.notes.joinToString("\n"))
            .put("samplingMode", app.prefs.samplingMode).put("isGame", app.engine.isGame(rec.pkg))
            .put("gpuSource", app.caps.gpuBusyNode ?: if (app.caps.gpuWork) "gpuwork" else "")
            .put("frameWindow", rec.frameWindow ?: "")
            .put("startBattery", secs.firstNotNullOfOrNull { it.batteryPct } ?: JSONObject.NULL)
            .put("startTemp", secs.firstNotNullOfOrNull { it.tempBattery } ?: JSONObject.NULL)
            .put("charging", secs.any { it.charging == true })
            .put("gameRes", rec.mainRenderSize ?: "")
            .put("gameResShown", rec.renderSize?.shownW?.let { "${it}×${rec.renderSize!!.shownH}" } ?: "")
            .put("gameResAll", rec.renderSizes.keys.joinToString(", "))
            .put("trimEndS", app.prefs.trimEndSeconds).put("trimStartS", rec.headTrimS)
            .put("primeMaxMhz", app.engine.clusterMaxMhz().first ?: JSONObject.NULL)
            .put("perfMaxMhz", app.engine.clusterMaxMhz().second ?: JSONObject.NULL)
            .put("gpuMaxMhz", app.engine.gpuMaxMhz()?.first ?: JSONObject.NULL)
            .put("gpuMaxSource", app.engine.gpuMaxMhz()?.second ?: "")
            .put("cpuLoadMethod", app.engine.loadMethod.cpu()).put("gpuLoadMethod", app.engine.loadMethod.gpu())
            .put("calib", app.engine.calibrationNote())
            .put("statsV", STATS_V).put("lockedS", scope.excludedSeconds)
            .put("heatLockedS", locks.filter { it.kind == LockKind.THERMAL }.sumOf { it.seconds })
            .put("battDropPct", energy.batteryDropPct ?: JSONObject.NULL)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("pkg", rec.pkg); put("app_label", rec.label); put("start_wall", rec.savedStartWallMs)
                put("end_wall", rec.savedStartWallMs + secs.size * 1000L); put("duration_s", secs.size)
                put("avg_fps", fps.avgFps); put("low1", fps.low1); put("smooth", fps.smoothnessPct)
                put("max_temp", Stats.of(secs.map { it.tempBattery }).max); put("avg_power", energy.avgPowerW)
                put("device", deviceSnapshot().toString()); put("extra", extra.toString())
            }
            val id = db.insertOrThrow("session", null, cv)
            for (s in secs) db.insertOrThrow("sample", null, ContentValues().apply {
                put("session_id", id); put("t", s.t); put("fps", s.fps); put("ft", s.frameTimeAvgMs); put("cpu", s.cpuTotal)
                put("prime", s.cpuPrime); put("perf", s.cpuPerf)
                put("cores", s.cpuCores?.joinToString(",") { if (it.isNaN()) "" else "%.1f".format(java.util.Locale.US, it) })
                put("gpu", s.gpu); put("gpu_mhz", s.gpuMhz); put("t_batt", s.tempBattery); put("t_cpu", s.tempCpu)
                put("t_gpu", s.tempGpu); put("t_skin", s.tempSkin); put("power", s.powerW); put("ram", s.ramUsedMb)
                put("batt", s.batteryPct); put("charging", s.charging?.let { if (it) 1 else 0 }); put("thermal", s.thermalStatus); put("flags", s.flags)
                put("f_prime", s.freqPrimeMhz); put("f_perf", s.freqPerfMhz); put("cap_prime", s.capPrimeMhz); put("thr_pct", s.threadPct)
                put("thr_name", s.threadName); put("game_cpu", s.gameCpuPct); put("psi_cpu", s.psiCpuMs); put("psi_mem", s.psiMemMs); put("psi_io", s.psiIoMs)
                put("gpu_load", s.gpuLoadPct); put("gpu_game", s.gpuGamePct)
                put("cpu_load", s.cpuLoadPct); put("cpu_load_prime", s.cpuLoadPrime); put("cpu_load_perf", s.cpuLoadPerf)
                put("gpu_cap", s.gpuCapMhz)
            })
            val ftBuf = ByteBuffer.allocate(frames.size * 4).order(ByteOrder.LITTLE_ENDIAN); frames.frameTimeMs.forEach { ftBuf.putFloat(it) }
            val endBuf = ByteBuffer.allocate(frames.size * 4).order(ByteOrder.LITTLE_ENDIAN); frames.endMs.forEach { endBuf.putInt(it) }
            db.insertOrThrow("frames", null, ContentValues().apply { put("session_id", id); put("ft", ftBuf.array()); put("endms", endBuf.array()) })
            for (e in events) db.insertOrThrow("event", null, ContentValues().apply {
                put("session_id", id); put("t_ms", e.tMs); put("kind", e.kind.name); put("severity", e.severity.name)
                put("ft", e.frameTimeMs); put("dur", e.durationMs); put("note", e.note)
            })
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        version++
    }

    private fun Cursor.d(col: String): Double? { val i = getColumnIndexOrThrow(col); return if (isNull(i)) null else getDouble(i) }

    private fun meta(c: Cursor) = SessionMeta(
        c.getLong(c.getColumnIndexOrThrow("id")), c.getString(c.getColumnIndexOrThrow("pkg")),
        c.getString(c.getColumnIndexOrThrow("app_label")) ?: "", c.getString(c.getColumnIndexOrThrow("title")),
        c.getLong(c.getColumnIndexOrThrow("start_wall")), c.getLong(c.getColumnIndexOrThrow("end_wall")),
        c.getInt(c.getColumnIndexOrThrow("duration_s")),
        c.d("avg_fps"), c.d("low1"), c.d("smooth"), c.d("max_temp"), c.d("avg_power"),
        runCatching { JSONObject(c.getString(c.getColumnIndexOrThrow("device"))) }.getOrDefault(JSONObject()),
        runCatching { JSONObject(c.getString(c.getColumnIndexOrThrow("extra"))) }.getOrDefault(JSONObject()),
    )

    fun games(): List<GameEntry> {
        val out = ArrayList<GameEntry>()
        readableDatabase.rawQuery("""SELECT pkg, MAX(app_label) l, COUNT(*) n, MAX(start_wall) last, MAX(avg_fps) best,
            (SELECT avg_fps FROM session s2 WHERE s2.pkg = s.pkg ORDER BY start_wall DESC LIMIT 1) lastavg
            FROM session s GROUP BY pkg ORDER BY last DESC""", null).use { c ->
            while (c.moveToNext()) out += GameEntry(c.getString(0), c.getString(1) ?: c.getString(0), c.getInt(2), c.getLong(3),
                if (c.isNull(4)) null else c.getDouble(4), if (c.isNull(5)) null else c.getDouble(5))
        }
        return out
    }

    fun sessions(pkg: String? = null, fromWall: Long? = null): List<SessionMeta> {
        val where = ArrayList<String>(); val args = ArrayList<String>()
        if (pkg != null) { where += "pkg = ?"; args += pkg }
        if (fromWall != null) { where += "start_wall >= ?"; args += fromWall.toString() }
        val sql = "SELECT * FROM session" + (if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")) + " ORDER BY start_wall DESC"
        val out = ArrayList<SessionMeta>()
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { c -> while (c.moveToNext()) out += meta(c) }
        return out
    }

    fun load(id: Long): SessionData? {
        val db = readableDatabase
        val m = db.rawQuery("SELECT * FROM session WHERE id = ?", arrayOf(id.toString())).use { c -> if (c.moveToNext()) meta(c) else null } ?: return null
        val secs = ArrayList<SecondSample>()
        db.rawQuery("SELECT * FROM sample WHERE session_id = ? ORDER BY t", arrayOf(id.toString())).use { c ->
            while (c.moveToNext()) {
                val cores = c.getString(c.getColumnIndexOrThrow("cores"))?.split(',')?.map { it.toDoubleOrNull() ?: Double.NaN }?.toDoubleArray()
                val ch = c.getColumnIndexOrThrow("charging"); val th = c.getColumnIndexOrThrow("thermal")
                secs += SecondSample(c.getInt(c.getColumnIndexOrThrow("t")), c.d("fps"), c.d("ft"), c.d("cpu"), cores, c.d("prime"), c.d("perf"),
                    c.d("gpu"), c.d("gpu_mhz"), c.d("t_batt"), c.d("t_cpu"), c.d("t_gpu"), c.d("t_skin"), c.d("power"), c.d("ram"), c.d("batt"),
                    if (c.isNull(ch)) null else c.getInt(ch) == 1, if (c.isNull(th)) null else c.getInt(th), c.getInt(c.getColumnIndexOrThrow("flags")),
                    c.d("f_prime"), c.d("f_perf"), c.d("cap_prime"), c.d("thr_pct"), c.getString(c.getColumnIndexOrThrow("thr_name")), c.d("game_cpu"),
                    c.d("psi_cpu"), c.d("psi_mem"), c.d("psi_io"), c.d("gpu_load"), c.d("gpu_game"), c.d("cpu_load"), c.d("cpu_load_prime"), c.d("cpu_load_perf"), c.d("gpu_cap"))
            }
        }
        var frames = FrameSeries(FloatArray(0), IntArray(0))
        db.rawQuery("SELECT ft, endms FROM frames WHERE session_id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToNext()) {
                val fb = ByteBuffer.wrap(c.getBlob(0)).order(ByteOrder.LITTLE_ENDIAN)
                val eb = ByteBuffer.wrap(c.getBlob(1)).order(ByteOrder.LITTLE_ENDIAN)
                val n = fb.remaining() / 4
                frames = FrameSeries(FloatArray(n) { fb.float }, IntArray(n) { eb.int })
            }
        }
        val events = ArrayList<StutterEvent>()
        db.rawQuery("SELECT * FROM event WHERE session_id = ? ORDER BY t_ms", arrayOf(id.toString())).use { c ->
            while (c.moveToNext()) events += StutterEvent(c.getLong(c.getColumnIndexOrThrow("t_ms")), StutterKind.valueOf(c.getString(c.getColumnIndexOrThrow("kind"))),
                Severity.valueOf(c.getString(c.getColumnIndexOrThrow("severity"))), c.d("ft"), c.getLong(c.getColumnIndexOrThrow("dur")), c.getString(c.getColumnIndexOrThrow("note")))
        }
        return SessionData(m, secs, frames, events)
    }

    /** List numbers (avg_fps, low1, smooth) of [d] as the report's top cells show them (whole session), plus the capped time. */
    private fun headline(d: SessionData): ContentValues {
        val f = FpsStatistics.summarize(d.frames, d.seconds, SmoothTarget.forSession(d.meta.extra, d.seconds))
        d.meta.extra.put("statsV", STATS_V).put("lockedS", d.scope.excludedSeconds).put("heatLockedS", d.heatLockedSeconds)
            .put("smoothTarget", SmoothTarget.forSession(d.meta.extra, d.seconds))
            .put("battDropPct", com.opmonitor.performance.analysis.batteryDrop(d.seconds) ?: JSONObject.NULL)
        return ContentValues().apply {
            put("avg_fps", f.avgFps); put("low1", f.low1); put("smooth", f.smoothnessPct); put("extra", d.meta.extra.toString())
        }
    }

    /** Puts detected lock stretches (by start second) back into the statistics, or excludes them again. */
    fun setLockIncluded(id: Long, included: Set<Int>) {
        val d = load(id) ?: return
        d.meta.extra.put("lockIncluded", JSONArray(included.sorted()))
        writableDatabase.update("session", headline(d), "id = ?", arrayOf(id.toString()))
        version++
    }

    /**
     * Sessions saved before lock detection (statsV < [STATS_V]) get their list numbers recomputed
     * from the stored frames, so history and comparisons use the same numbers as the report.
     */
    fun upgradeHeadlines(): Int {
        var n = 0
        for (m in sessions()) {
            if (m.extra.optInt("statsV") >= STATS_V) continue
            val d = load(m.id) ?: continue
            writableDatabase.update("session", headline(d), "id = ?", arrayOf(m.id.toString()))
            n++
        }
        if (n > 0) version++
        return n
    }

    fun rename(id: Long, title: String?) {
        writableDatabase.update("session", ContentValues().apply { if (title.isNullOrBlank()) putNull("title") else put("title", title) }, "id = ?", arrayOf(id.toString()))
        version++
    }

    fun delete(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (t in listOf("sample", "frames", "event")) db.delete(t, "session_id = ?", arrayOf(id.toString()))
            db.delete("session", "id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        version++
    }

    companion object {
        /** Sample columns added in database version 2 (culprit sources): name to SQL type. */
        private val CULPRIT_COLUMNS = listOf("f_prime" to "REAL", "f_perf" to "REAL", "cap_prime" to "REAL", "thr_pct" to "REAL",
            "thr_name" to "TEXT", "game_cpu" to "REAL", "psi_cpu" to "REAL", "psi_mem" to "REAL", "psi_io" to "REAL")
        /** Sample columns added in database version 3 (GPU share of capacity, the game's own GPU). */
        private val GPU_COLUMNS = listOf("gpu_load" to "REAL", "gpu_game" to "REAL")
        /** Sample columns added in database version 4 (CPU "% sức thực": chip, prime, other clusters). */
        private val CPU_LOAD_COLUMNS = listOf("cpu_load" to "REAL", "cpu_load_prime" to "REAL", "cpu_load_perf" to "REAL")
        /** Sample column added in database version 5 (1.0.33, root: GPU thermal clock ceiling). */
        private val GPU_CAP_COLUMNS = listOf("gpu_cap" to "REAL")
        /** 2: FPS list numbers exclude game-capped stretches. */
        const val STATS_V = 9 // 9: 1.0.32 battery used per session in the list; 6: 1.0.28 per-session smoothness target; 7: 1.0.30 whole-session list numbers, heat caps; 8: 1.0.31 target snapped to common steps
        fun open(ctx: Context) = (ctx.applicationContext as OpmApp).store
    }
}
