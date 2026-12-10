package com.opmonitor.performance.monitoring

import com.opmonitor.performance.adb.PrivilegedShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64

/** GPU clock from a perfetto trace (hand-built protobuf bytes), and the game's own GPU share. */
class GpuClockTest {
    private val S = 1_000_000_000L

    // --- a tiny protobuf writer, enough for the fields the decoder reads ---
    private fun varint(v0: Long) = ByteArrayOutputStream().apply { var v = v0; while (true) { if (v and 0x7FL.inv() == 0L) { write(v.toInt()); break }; write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 } }.toByteArray()
    private fun vf(f: Int, v: Long) = varint((f.toLong() shl 3) or 0) + varint(v)
    private fun lf(f: Int, b: ByteArray) = varint((f.toLong() shl 3) or 2) + varint(b.size.toLong()) + b
    private fun packet(vararg parts: ByteArray) = lf(1, parts.fold(ByteArray(0)) { a, b -> a + b })

    /** power/gpu_frequency (state in kHz), as the Adreno driver emits on each clock change. */
    private fun gpuFreqEvent(tNs: Long, khz: Long) = packet(lf(1, vf(1, 3) + lf(2, vf(1, tNs) + vf(2, 1234) + lf(332, vf(1, 0) + vf(2, khz)))))
    private fun kgslEvent(tNs: Long, khz: Long) = packet(lf(1, lf(2, vf(1, tNs) + lf(509, vf(1, khz) + vf(2, 0)))))
    private fun devfreq(tNs: Long, vararg kv: Pair<String, Long>) =
        packet(vf(8, tNs), lf(7, kv.fold(ByteArray(0)) { a, (k, v) -> a + lf(10, lf(1, k.toByteArray()) + vf(2, v)) }))

    @Test fun decodesClockEventsAndDevfreq() {
        val bytes = gpuFreqEvent(10 * S, 285_000) + kgslEvent(11 * S, 1_100_000) +
            devfreq(12 * S, "soc:qcom,cpu-llcc-ddr-bw" to 7_000_000, "3d00000.qcom,kgsl-3d0" to 680_000_000) +
            packet(vf(8, 13 * S), lf(99, "other packet".toByteArray()))
        val c = PerfettoGpuFreq.decode(bytes)
        assertEquals(bytes.size, c.consumed)
        assertEquals(listOf(FreqPoint(10 * S, 285.0), FreqPoint(11 * S, 1100.0), FreqPoint(12 * S, 680.0)), c.points)
        assertEquals(setOf("soc:qcom,cpu-llcc-ddr-bw", "3d00000.qcom,kgsl-3d0"), c.devfreqKeys) // the memory bus is not the GPU
        // a packet cut by an unfinished write is left for the next read
        val cut = PerfettoGpuFreq.decode(bytes + gpuFreqEvent(14 * S, 500_000).copyOf(9))
        assertEquals(bytes.size, cut.consumed)
        assertEquals(3, cut.points.size)
        assertEquals(0, PerfettoGpuFreq.decode(ByteArray(0)).consumed)
        assertEquals(680.0, PerfettoGpuFreq.toMhz(680_000_000)!!, 1e-9)
        assertEquals(680.0, PerfettoGpuFreq.toMhz(680_000)!!, 1e-9)
        assertNull(PerfettoGpuFreq.toMhz(0))
    }

    @Test fun clockIsTimeWeightedAndNeedsCoverage() {
        val tr = GpuFreqTracker()
        tr.add(listOf(FreqPoint(10 * S, 300.0), FreqPoint(11 * S, 900.0), FreqPoint(12 * S, 600.0), FreqPoint(12 * S + S / 2, 600.0)))
        assertEquals((300.0 + 900.0) / 2, tr.avgMhz(10 * S, 12 * S)!!, 1e-9)
        assertEquals(900.0, tr.maxSeenMhz!!, 1e-9)
        // devfreq stopped answering: a point is trusted 2 s, then the clock is unknown
        assertEquals(600.0, tr.avgMhz(12 * S, 14 * S)!!, 1e-9)
        assertNull(tr.avgMhz(16 * S, 19 * S))
        // with clock-change events only, the clock holds until the next change
        tr.holdNs = 60 * S
        assertEquals(600.0, tr.avgMhz(16 * S, 19 * S)!!, 1e-9)
        assertNull(GpuFreqTracker().avgMhz(0, S))
    }

    @Test fun traceFileIsReadIncrementally() {
        val r = PerfettoTraceReader()
        fun out(file: ByteArray, offset: Long) = "SIZE ${file.size}\n" + Base64.getMimeEncoder().encodeToString(file.copyOfRange((offset / 4096 * 4096).toInt(), file.size))
        // a big first packet pushes the next ones past a 4 KiB block boundary
        var file = packet(vf(8, S), lf(99, ByteArray(5000))) + devfreq(10 * S, "kgsl-3d0" to 500_000_000)
        assertTrue(r.ingest(out(file, r.offset)))
        assertEquals(file.size.toLong(), r.offset)
        file += devfreq(10 * S + S / 2, "kgsl-3d0" to 700_000_000) + devfreq(11 * S, "kgsl-3d0" to 700_000_000)
        val half = gpuFreqEvent(12 * S, 900_000)
        assertTrue(r.ingest(out(file + half.copyOf(4), r.offset))) // the last packet is still being written
        assertEquals(file.size.toLong(), r.offset)
        assertEquals(3, r.points)
        assertEquals((500.0 + 700.0) / 2, r.tracker.avgMhz(10 * S, 11 * S)!!, 1e-9)
        assertFalse(r.ingest("SIZE\n"))   // trace file gone: perfetto stopped
        assertFalse(r.ingest(""))
        assertTrue(r.ingest("SIZE 10\nAAAA")) // a new, smaller file: start over
        assertEquals(0L, r.offset)
    }

    @Test fun perfettoCommandsAreFixed() {
        assertTrue(PrivilegedShell.PERFETTO_START.contains("perfetto --txt -c - -o /data/misc/perfetto-traces/opm_gpu.pftrace --background 2>&1 | (read -t 4 A;"))
        // 1.0.19: perfetto's own output never goes straight into a file (it came back empty on the OnePlus 13)
        assertFalse(Regex("--background\\s*>").containsMatchIn(PrivilegedShell.PERFETTO_START))
        assertTrue(PrivilegedShell.PERFETTO_START.contains("echo FILE") && PrivilegedShell.PERFETTO_STOP.contains("pkill -x perfetto"))
        assertTrue(PrivilegedShell.PERFETTO_START.contains("power/gpu_frequency") && PrivilegedShell.PERFETTO_START.contains("devfreq_period_ms: 500"))
        assertFalse(PrivilegedShell.PERFETTO_START.contains("atrace") || PrivilegedShell.PERFETTO_START.contains("sched/"))
        assertTrue(PrivilegedShell.PERFETTO_STOP.contains("rm -f"))
        assertEquals("echo SIZE \$(stat -c %s /data/misc/perfetto-traces/opm_gpu.pftrace 2>/dev/null); dd if=/data/misc/perfetto-traces/opm_gpu.pftrace bs=4096 skip=2 2>/dev/null | base64",
            PrivilegedShell.perfettoRead(9000))
        assertTrue(PrivilegedShell.tick(null, true, null, null, false, gpuFreqOffset = 0).contains("echo @@GPUFREQ; echo SIZE"))
    }

    @Test fun gameShareOfGpuTime() {
        fun dump(sys: Long, game: Long) = GpuWorkDump.parse("GPU work information.\ngpu_id uid total_active_duration_ns total_inactive_duration_ns\n0 1000 $sys 0\n0 10234 $game 0\n")
        val tr = GpuWorkTracker()
        tr.focusUid = 10234
        tr.update(dump(0, 0), 0)
        val all = tr.update(dump(100_000_000, 400_000_000), S)!!
        assertEquals(50.0, all, 1e-9)
        assertEquals(40.0, tr.focusPct!!, 1e-9)
        tr.focusUid = null // no game being measured
        assertNull(tr.focusPct)
    }

    // --- 1.0.17: GPU clock weighted by when the GPU was busy (power/gpu_work_period) ---

    private fun workEvent(tNs: Long, uid: Long, start: Long, end: Long, active: Long) =
        packet(lf(1, lf(2, vf(1, tNs) + lf(488, vf(1, 0) + vf(2, uid) + vf(3, start) + vf(4, end) + vf(5, active)))))

    @Test fun decodesWorkPeriods() {
        val bytes = gpuFreqEvent(10 * S, 300_000) + workEvent(12 * S, 10234, 10 * S, 11 * S, S / 4) + workEvent(12 * S, 1000, 11 * S, 11 * S, 0)
        val c = PerfettoGpuFreq.decode(bytes)
        assertEquals(bytes.size, c.consumed)
        assertEquals(listOf(FreqPoint(10 * S, 300.0)), c.points)
        assertEquals(listOf(WorkPeriod(12 * S, 10234, 10 * S, 11 * S, S / 4)), c.periods) // an empty period is dropped
        assertTrue(PrivilegedShell.PERFETTO_START.contains("power/gpu_work_period"))
    }

    @Test fun clockIsWeightedByBusyTime() {
        val clock = GpuFreqTracker().apply { holdNs = 60 * S; add(listOf(FreqPoint(10 * S, 300.0), FreqPoint(11 * S, 900.0), FreqPoint(12 * S, 900.0))) }
        val wp = GpuWorkPeriods()
        // 10–11 s: GPU 10 % busy at 300 MHz; 11–12 s: 90 % busy at 900 MHz; both emitted at 12 s
        wp.add(listOf(WorkPeriod(12 * S, 10234, 10 * S, 11 * S, S / 10), WorkPeriod(12 * S, 10234, 11 * S, 12 * S, 9 * S / 10)))
        assertEquals(600.0, clock.avgMhz(10 * S, 12 * S)!!, 1e-9)                       // the old time average
        assertEquals((0.1 * 300 + 0.9 * 900) / 1.0, wp.busyWeightedMhz(10 * S, 12 * S, clock)!!, 1e-9) // 840
        // only the part of a period inside the window counts
        assertEquals(900.0, wp.busyWeightedMhz(11 * S, 12 * S, clock)!!, 1e-9)
        // too little busy time (or no period) gives no value: the caller falls back to the time average
        assertNull(wp.busyWeightedMhz(20 * S, 21 * S, clock))
        assertNull(GpuWorkPeriods().busyWeightedMhz(10 * S, 12 * S, clock))
    }

    @Test fun periodClockOffsetIsEstimated() {
        // the driver stamps periods with CLOCK_MONOTONIC, 100 s behind the trace clock (time asleep)
        val off = 100 * S
        val clock = GpuFreqTracker().apply { holdNs = 60 * S; add(listOf(FreqPoint(110 * S, 300.0), FreqPoint(111 * S, 900.0))) }
        val wp = GpuWorkPeriods()
        wp.add(listOf(WorkPeriod(111 * S + S / 2, 1, 10 * S, 11 * S, S), // emitted 0.5 s late
                      WorkPeriod(112 * S, 1, 11 * S, 12 * S, S)))         // emitted right away
        assertEquals(off, wp.offsetNs())
        assertEquals(300.0, wp.busyWeightedMhz(110 * S, 111 * S, clock)!!, 1e-9)
        assertEquals(900.0, wp.busyWeightedMhz(111 * S, 112 * S, clock)!!, 1e-9)
    }

    @Test fun readerKeepsWorkPeriods() {
        val r = PerfettoTraceReader()
        val file = gpuFreqEvent(10 * S, 500_000) + workEvent(11 * S, 1, 10 * S, 11 * S, S / 2)
        assertTrue(r.ingest("SIZE ${file.size}\n" + Base64.getMimeEncoder().encodeToString(file)))
        assertEquals(1, r.periods.total)
        assertEquals(500.0, r.periods.busyWeightedMhz(10 * S, 11 * S, r.tracker)!!, 1e-9)
        r.reset(); assertEquals(0, r.periods.total)
    }

    // --- 1.0.18: wider hunt for a GPU clock source ---

    private fun genericEvent(tNs: Long, name: String, vararg kv: Pair<String, Long>) =
        packet(lf(1, lf(2, vf(1, tNs) + lf(327, lf(1, name.toByteArray()) + kv.fold(ByteArray(0)) { a, (k, v) -> a + lf(2, lf(1, k.toByteArray()) + vf(5, v)) }))))
    private fun clockRate(tNs: Long, name: String, hz: Long) = packet(lf(1, lf(2, vf(1, tNs) + lf(16, lf(1, name.toByteArray()) + vf(2, hz)))))

    @Test fun kgslEventsWithoutAProtoGiveTheClock() {
        val bytes = genericEvent(10 * S, "kgsl_pwrlevel", "pwrlevel" to 3, "freq" to 660_000_000, "prev_freq" to 285_000_000) +
            genericEvent(11 * S, "kgsl_clk", "on" to 0, "freq" to 660_000_000) +   // clock switched off: not a clock reading
            genericEvent(12 * S, "kgsl_clk", "on" to 1, "freq" to 900_000_000) +
            genericEvent(13 * S, "sched_something", "freq" to 500_000_000) +      // not a GPU event
            clockRate(14 * S, "gpu_cc_gx_gfx3d_clk_src", 1_100_000_000) + clockRate(15 * S, "cam_cc_clk", 400_000_000) +
            packet(lf(1, lf(2, vf(1, 16 * S) + lf(535, vf(1, 7)))))
        val c = PerfettoGpuFreq.decode(bytes)
        assertEquals(bytes.size, c.consumed)
        assertEquals(listOf(FreqPoint(10 * S, 660.0), FreqPoint(12 * S, 900.0), FreqPoint(14 * S, 1100.0)), c.points)
        assertEquals(1, c.events["kgsl_pwrlevel"]); assertEquals(2, c.events["kgsl_clk"])
        assertEquals(1, c.events["clock_set_rate:cam_cc_clk"]); assertEquals(1, c.events["kgsl_adreno_cmdbatch_submitted"])
        // the live trace asks for kgsl_pwrlevel; the wide set (every kgsl event, clock rates) is for the scan only
        assertTrue(PrivilegedShell.PERFETTO_START.contains("kgsl/kgsl_pwrlevel") && !PrivilegedShell.PERFETTO_START.contains("kgsl/*") && !PrivilegedShell.PERFETTO_START.contains("clock_set_rate"))
        assertTrue(PrivilegedShell.PERFETTO_PROBE.contains("kgsl/*") && PrivilegedShell.PERFETTO_PROBE.contains("power/clock_set_rate"))
    }

    @Test fun devfreqNodesFoundByTheScan() {
        val n = GpuHunt.devfreq("/sys/class/devfreq/3d00000.qcom,kgsl-3d0/cur_freq=660000000\n" +
            "/sys/class/devfreq/soc:qcom,cpu-llcc-ddr-bw/cur_freq=cat: /sys/class/devfreq/soc:qcom,cpu-llcc-ddr-bw/cur_freq: Permission denied\n" +
            "/sys/class/devfreq/1d84000.ufshc/cur_freq=300000000\n/sys/class/devfreq/*/cur_freq=cat: No such file\nnoise")
        assertEquals(3, n.size)
        assertTrue(n[0].gpu); assertEquals(660.0, n[0].mhz!!, 1e-9)
        assertNull(n[1].mhz); assertFalse(n[2].gpu)
        assertTrue(PrivilegedShell.GpuNodes.allowed(n[0].path))
        assertFalse(PrivilegedShell.GpuNodes.allowed("/sys/class/devfreq/x'; rm -rf /; '/cur_freq"))
        assertFalse(PrivilegedShell.GpuNodes.allowed("/sys/class/devfreq/../../etc/cur_freq"))
        assertTrue(GpuHunt.devfreq("").isEmpty())
    }

    // --- 1.0.19: the start command, run for real in /bin/sh with a stand-in perfetto ---

    private fun runStart(perfettoScript: String): String {
        val dir = java.nio.file.Files.createTempDirectory("opm-perfetto").toFile()
        val bin = java.io.File(dir, "bin").apply { mkdirs() }
        java.io.File(bin, "perfetto").apply { writeText("#!/bin/sh\n$perfettoScript\n"); setExecutable(true) }
        java.io.File(bin, "pkill").apply { writeText("#!/bin/sh\nexit 0\n"); setExecutable(true) }
        val cmd = PrivilegedShell.PERFETTO_START.replace("/data/misc/perfetto-traces/", "$dir/").replace("/data/local/tmp/", "$dir/")
        // bash, not dash: the command uses `read -t`, which Android's mksh has and dash lacks
        val pb = ProcessBuilder("bash", "-c", cmd).redirectErrorStream(true)
        pb.environment()["PATH"] = bin.absolutePath + ":" + System.getenv("PATH")
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        dir.deleteRecursively()
        return out
    }

    @Test fun startCommandReportsPidAndFile() {
        // a perfetto that reads its config, warns on stderr, creates the trace file and prints its pid
        val ok = runStart("cat >/dev/null; echo 'a warning' >&2; while [ \$# -gt 0 ]; do [ \"\$1\" = -o ] && echo data > \"\$2\"; shift; done; echo 4321")
        assertTrue(ok, Regex("PID (\\d+)").find(ok)?.groupValues?.get(1) == "4321")
        assertTrue(ok, Regex("FILE (\\d+)").containsMatchIn(ok))
        // perfetto refuses: no pid, no file, and its message is in the output for the log
        val bad = runStart("cat >/dev/null; echo 'Permission denied' >&2; exit 1")
        assertNull(Regex("PID (\\d+)").find(bad)); assertNull(Regex("FILE (\\d+)").find(bad))
        assertTrue(bad, bad.contains("Permission denied"))
        // 1.0.20: a background perfetto that keeps the pipe open and never ends must not hold the command
        val t0 = System.nanoTime()
        val held = runStart("cat >/dev/null; while [ \$# -gt 0 ]; do [ \"\$1\" = -o ] && echo data > \"\$2\"; shift; done; echo 777; (sleep 30) & exit 0")
        assertTrue(held, Regex("PID (\\d+)").find(held)?.groupValues?.get(1) == "777")
        assertTrue("took " + (System.nanoTime() - t0) / 1e9, System.nanoTime() - t0 < 6 * S)
        assertTrue(PrivilegedShell.PERFETTO_PROBE.contains("timeout 7 perfetto") && PrivilegedShell.PERFETTO_PROBE.contains("head -c 262144"))
    }

    @Test fun steadyClockStaysKnown() {
        // 1.0.21: the driver reports changes only. A clock that held for a long time must still be
        // known right before the next change, and for minutes after the last one.
        val r = PerfettoTraceReader()
        fun feed(file: ByteArray) = assertTrue(r.ingest("SIZE ${file.size}\n" + Base64.getMimeEncoder().encodeToString(file)))
        val file = gpuFreqEvent(10 * S, 300_000) + gpuFreqEvent(100 * S, 900_000)
        feed(file)
        assertEquals(300.0, r.tracker.avgMhz(96 * S, 99 * S)!!, 1e-9)            // 86 s after the only event before it
        assertEquals((300.0 + 2 * 900.0) / 3, r.tracker.avgMhz(99 * S, 102 * S)!!, 1e-9)
        assertEquals(900.0, r.tracker.avgMhz(400 * S, 403 * S)!!, 1e-9)          // five minutes without a change
        assertNull(r.tracker.avgMhz(5 * S, 8 * S))                                // before the first event nothing is known
    }
}
