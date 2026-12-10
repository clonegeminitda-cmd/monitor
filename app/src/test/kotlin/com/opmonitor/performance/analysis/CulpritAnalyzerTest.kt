package com.opmonitor.performance.analysis

import com.opmonitor.performance.model.SecondSample
import com.opmonitor.performance.model.Severity
import com.opmonitor.performance.model.StutterEvent
import com.opmonitor.performance.model.StutterKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which saturated source gets named for a stutter, and that nothing is named without evidence. */
class CulpritAnalyzerTest {
    private val PRIME = 4320.0
    private val PERF = 3532.8

    /** A calm second: CPU 30 %, clocks high, nothing waiting. */
    private fun calm(t: Int) = SecondSample(t, 120.0, 8.3, 30.0, DoubleArray(8) { 30.0 }, 40.0, 25.0, 60.0, null, 36.0, null, null, null, 4.0, null, 80.0, false, 0,
        freqPrimeMhz = 3900.0, freqPerfMhz = 3000.0, capPrimeMhz = PRIME, threadPct = 55.0, threadName = "UnityMain", gameCpuPct = 20.0,
        psiCpuMs = 30.0, psiMemMs = 0.0, psiIoMs = 0.0)

    private fun session(at: Int, f: (SecondSample) -> SecondSample) = (0 until 30).map { if (it == at || it == at + 1) f(calm(it)) else calm(it) }
    private val spike = StutterEvent(20_300, StutterKind.SPIKE, Severity.MEDIUM, 90.0, 90, "")
    private fun classify(secs: List<SecondSample>) = CulpritAnalyzer.classify(spike, secs, PRIME, PERF)

    @Test fun saturatedThreadWhileCpuTotalLooksIdle() {
        val r = classify(session(20) { it.copy(threadPct = 98.0) })
        assertEquals(Culprit.THREAD, r.main)
        assertTrue(r.text, r.text.contains("UnityMain") && r.text.contains("98"))
    }

    @Test fun eachSourceIsRecognised() {
        assertEquals(Culprit.GPU, classify(session(20) { it.copy(gpu = 99.0) }).main)
        assertEquals(Culprit.MEMORY, classify(session(20) { it.copy(psiMemMs = 85.0) }).main)
        assertEquals(Culprit.IO, classify(session(20) { it.copy(psiIoMs = 120.0) }).main)
        assertEquals(Culprit.FREQ_LOW, classify(session(20) { it.copy(cpuPrime = 85.0, freqPrimeMhz = 1500.0) }).main)
        assertEquals(Culprit.FREQ_CAP, classify(session(20) { it.copy(capPrimeMhz = 2800.0, cpuPrime = 85.0, freqPrimeMhz = 2750.0) }).main)
        assertEquals(Culprit.CPU_WAIT, classify(session(20) { it.copy(psiCpuMs = 250.0) }).main)
        assertEquals(Culprit.THERMAL, classify(session(20) { it.copy(thermalStatus = 3) }).main)
        // memory stalls outrank a busy thread; both are listed
        val both = classify(session(20) { it.copy(psiMemMs = 40.0, threadPct = 95.0) })
        assertEquals(Culprit.MEMORY, both.main)
        assertEquals(listOf(Culprit.MEMORY, Culprit.THREAD), both.all)
    }

    @Test fun lowCeilingCountsOnlyWhenTheClockRunsAtIt() {
        // user report: "trần xung bị hạ" on most stutters while the clock was low anyway
        val capped = (0 until 30).map { calm(it).copy(capPrimeMhz = 3500.0, freqPrimeMhz = 1800.0, cpuPrime = 40.0) }
        assertEquals(Culprit.NONE, classify(capped).main)                       // clock far below the ceiling, cluster calm
        assertEquals(Culprit.NONE, classify(capped.map { if (it.t == 20) it.copy(cpuPrime = 80.0, freqPrimeMhz = 2900.0) else it }).main) // busy, still below
        val pegged = classify(capped.map { if (it.t == 20) it.copy(cpuPrime = 85.0, freqPrimeMhz = 3450.0) else it })
        assertEquals(Culprit.FREQ_CAP, pegged.main)
        assertTrue(pegged.text, pegged.text.contains("cố định cả phiên"))     // same ceiling all session: game mode
        val dropped = classify(session(20) { it.copy(capPrimeMhz = 2800.0, cpuPrime = 85.0, freqPrimeMhz = 2750.0) })
        assertTrue(dropped.text, dropped.text.contains("bị hạ lúc này"))
        // a busy cluster at a low clock with the ceiling far above is "clock not raised yet"
        assertEquals(Culprit.FREQ_LOW, classify(capped.map { if (it.t == 20) it.copy(cpuPrime = 85.0, freqPrimeMhz = 1500.0) else it }).main)
    }

    @Test fun gpuBusyAtALowClockIsNotSaturation() {
        val withClock = (0 until 30).map { calm(it).copy(gpuMhz = 400.0, gpuLoadPct = 22.0) }
        // busy 99 % at 400 of 1100 MHz: the GPU still had more than half its capacity left
        val low = classify(withClock.map { if (it.t == 20) it.copy(gpu = 99.0, gpuLoadPct = 36.0) else it })
        assertEquals(Culprit.NONE, low.main)
        val full = classify(withClock.map { if (it.t == 20) it.copy(gpu = 99.0, gpuMhz = 1050.0, gpuLoadPct = 94.5) else it })
        assertEquals(Culprit.GPU, full.main)
        assertTrue(full.text, full.text.contains("sức tối đa") && full.text.contains("1050 MHz"))
        // without a clock, busy time alone decides, and the text says so
        assertTrue(classify(session(20) { it.copy(gpu = 99.0) }).text.contains("không có xung"))
    }

    @Test fun noEvidenceMeansNoAccusation() {
        val r = classify(session(20) { it })
        assertEquals(Culprit.NONE, r.main)
        assertTrue(r.all.isEmpty())
        // a cluster that is busy at a LOW clock is suspicious; idle at a low clock is not
        assertEquals(Culprit.NONE, classify(session(20) { it.copy(cpuPrime = 20.0, freqPrimeMhz = 1000.0) }).main)
        // usual CPU queueing in a game is not "contention"
        val busyAllAlong = (0 until 30).map { calm(it).copy(psiCpuMs = 180.0) }
        assertEquals(Culprit.NONE, classify(busyAllAlong).main)
        // sessions recorded before 1.0.7 have none of these fields
        val old = (0 until 30).map { SecondSample(it, 60.0, null, null, null, null, null, null, null, null, null, null, null, null, null, null, false, null) }
        assertEquals(Culprit.NO_DATA, classify(old).main)
        assertEquals(Culprit.NO_DATA, classify(emptyList()).main)
    }

    @Test fun sustainedLowLooksAtItsWholeDuration() {
        val ev = StutterEvent(10_000, StutterKind.SUSTAINED_LOW, Severity.MEDIUM, null, 5_000, "")
        val secs = (0 until 30).map { if (it == 14) calm(it).copy(gpu = 98.0) else calm(it) }
        assertEquals(Culprit.GPU, CulpritAnalyzer.classify(ev, secs, PRIME, PERF).main)
        val sum = CulpritAnalyzer.summary(listOf(ev, spike), secs, PRIME, PERF)
        assertEquals(listOf(Culprit.GPU to 1, Culprit.NONE to 1), sum)
    }
}
