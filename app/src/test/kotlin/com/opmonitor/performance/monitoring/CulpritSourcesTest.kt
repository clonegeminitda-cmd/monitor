package com.opmonitor.performance.monitoring

import com.opmonitor.performance.adb.PrivilegedShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CPU clocks, per-thread CPU time and pressure stalls, as printed by the whitelisted commands. */
class CulpritSourcesTest {
    private val S = 1_000_000_000L

    @Test fun cpuClockIsTheAverageOverTheInterval() {
        val a = CpuFreqDump.parse("P policy0 1209600 3532800\n384000 1000\n1209600 500\n3532800 200\nP policy6 2000000 4320000\n1000000 10\n4320000 10\n")
        assertEquals(1_209_600L, a.cur[0]); assertEquals(3_532_800L, a.cap[0]); assertEquals(3, a.timeInState[0]!!.size)
        val tr = CpuFreqTracker()
        val first = tr.update(a)
        assertEquals(1209.6, first[0].avgMhz!!, 1e-6) // no baseline yet: current clock
        // next second: policy0 spent 50 at 1.2096 GHz and 50 at 3.5328 GHz
        val b = CpuFreqDump.parse("P policy0 3532800 2400000\n384000 1000\n1209600 550\n3532800 250\nP policy6 4320000 4320000\n1000000 10\n4320000 110\n")
        val c = tr.update(b)
        assertEquals((1209.6 + 3532.8) / 2, c[0].avgMhz!!, 1e-6)
        assertEquals(2400.0, c[0].capMhz!!, 1e-6) // ceiling lowered
        assertEquals(4320.0, c[1].avgMhz!!, 1e-6)
        // policy without time_in_state and a missing cur value
        val d = CpuFreqDump.parse("P policy0 \nP policy6 800000 4320000\n")
        assertNull(d.cur[0]); assertEquals(800_000L, d.cur[6])
    }

    @Test fun busiestThreadOfTheGame() {
        fun dump(main: Long, render: Long, worker: Long?, names: Boolean) = ThreadDump.parse(buildString {
            append("PID 4321\n")
            append("/proc/4321/task/4321/schedstat:$main 100 5\n")
            append("/proc/4321/task/4400/schedstat:$render 200 9\n")
            if (worker != null) append("/proc/4321/task/4500/schedstat:$worker 0 1\n")
            if (names) append("/proc/4321/task/4321/comm:com.example.ga\n/proc/4321/task/4400/comm:UnityMain\n/proc/4321/task/4500/comm:Job.Worker 0\n")
        })
        val tr = ThreadCpuTracker()
        assertTrue(tr.wantNames)
        assertNull(tr.update(dump(0, 0, 0, true), 10 * S, 8))
        val l = tr.update(dump(200_000_000, 970_000_000, 300_000_000, false), 11 * S, 8)!!
        assertEquals(97.0, l.topPct, 1e-9)
        assertEquals("UnityMain", l.topName) // name kept from the earlier round
        assertEquals((0.2 + 0.97 + 0.3) * 100 / 8, l.gamePctOfAll, 1e-9)
        // a thread that exits and a new pid (game restarted) never give a bogus delta
        assertNotNull(tr.update(dump(400_000_000, 1_500_000_000, null, false), 12 * S, 8))
        val restarted = ThreadDump.parse("PID 9999\n/proc/9999/task/9999/schedstat:5 0 1\n")
        assertNull(tr.update(restarted, 13 * S, 8))
        assertNull(tr.update(ThreadDump.parse(""), 14 * S, 8)) // game not running
    }

    @Test fun statFallbackWhenSchedstatIsMissing() {
        val tr = ThreadCpuTracker()
        assertNull(tr.update(ThreadDump.parse("PID 4321\n"), S, 8))
        assertTrue(tr.useStat)
        fun stat(ut: Int, st: Int) = ThreadDump.parse("PID 4321\n/proc/4321/task/4400/stat:4400 (Render (GL)) R 1 2 3 4 5 6 7 8 9 10 $ut $st 0 0\n")
        tr.update(stat(100, 20), 2 * S, 8)
        val l = tr.update(stat(150, 30), 3 * S, 8)!! // +60 ticks of 10 ms in 1 s
        assertEquals(60.0, l.topPct, 1e-9)
        assertEquals("Render (GL)", l.topName)
    }

    @Test fun pressureStallPerSecond() {
        val a = PsiParser.parse("/proc/pressure/cpu:some avg10=1.00 avg60=0.50 avg300=0.20 total=1000000\n/proc/pressure/cpu:full avg10=0.00 avg60=0.00 avg300=0.00 total=0\n" +
            "/proc/pressure/memory:some avg10=0.00 avg60=0.00 avg300=0.00 total=500\n/proc/pressure/memory:full avg10=0.00 avg60=0.00 avg300=0.00 total=100\n" +
            "/proc/pressure/io:some avg10=0.00 avg60=0.00 avg300=0.00 total=2000\n")
        assertEquals(1_000_000L, a["cpu"]); assertEquals(500L, a["memory"]) // "some" line, not "full"
        val tr = PsiTracker()
        assertNull(tr.update(a, 0))
        val p = tr.update(mapOf("cpu" to 1_150_000L, "memory" to 40_500L, "io" to 2_000L), 2 * S)!!
        assertEquals(75.0, p.cpuMs!!, 1e-9)   // 150 ms over 2 s
        assertEquals(20.0, p.memMs!!, 1e-9)
        assertEquals(0.0, p.ioMs!!, 1e-9)
        assertTrue(PsiParser.parse("grep: /proc/pressure/cpu: Permission denied\n").isEmpty())
    }

    @Test fun commandsStayWhitelisted() {
        val t = PrivilegedShell.threads("com.miHoYo.GenshinImpact", names = true, useStat = false)!!
        assertTrue(t.startsWith("p=\$(pidof -s com.miHoYo.GenshinImpact);"))
        assertTrue(t.contains("/proc/\$p/task/*/schedstat") && t.contains("/comm"))
        assertFalse(PrivilegedShell.threads("com.x.y", names = false, useStat = true)!!.contains("comm"))
        for (bad in listOf("com.x;rm -rf /", "com.x y", "\$(id)", "com", "com.x'", "a.b\nc")) assertNull(bad, PrivilegedShell.threads(bad, true, false))
        val tick = PrivilegedShell.tick(null, true, null, null, false, culprits = true, threads = t)
        assertTrue(tick.contains("echo @@FREQ;") && tick.contains("echo @@PSI;") && tick.contains("echo @@THREADS; p="))
        assertFalse(PrivilegedShell.tick(null, true, null, null, false).contains("@@FREQ"))
    }
}
