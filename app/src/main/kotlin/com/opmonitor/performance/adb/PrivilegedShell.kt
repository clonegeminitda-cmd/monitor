package com.opmonitor.performance.adb

import com.opmonitor.performance.monitoring.LayerResolver

/**
 * The ONLY shell commands this app ever sends over ADB. There is no API for arbitrary commands:
 * every command is a constant, or a constant template whose single parameter is validated
 * (layer names are shell-quoted and must come from SurfaceFlinger's own --list output; file
 * paths come from the fixed [GpuNodes] table). Nothing here writes kernel, governor or thermal
 * settings.
 */
object PrivilegedShell {
    const val SELF = "com.opmonitor.performance"

    const val ID = "id"
    const val GETPROP = "getprop"
    const val SF_LIST = "dumpsys SurfaceFlinger --list"
    const val FOREGROUND = "dumpsys activity activities | grep -E 'topResumedActivity|ResumedActivity'"
    const val THERMAL = "dumpsys thermalservice"
    /** Read-only debug transaction: SurfaceFlinger's page-flip (composited frame) counter. */
    const val SF_FLIP = "service call SurfaceFlinger 1013"
    /** GpuService's per-UID GPU active time (read-only dump; works where kgsl sysfs is denied). */
    const val GPU_WORK = "dumpsys gpu --gpuwork"
    const val CPU_TOPOLOGY = "for p in /sys/devices/system/cpu/cpufreq/policy*; do " +
        "echo \"\${p##*/} \$(cat \$p/related_cpus) \$(cat \$p/cpuinfo_max_freq)\"; done"
    /** Per cpufreq policy: "P policyN <cur kHz> <scaling_max kHz>" then its time_in_state rows. */
    const val CPU_FREQ = "for p in /sys/devices/system/cpu/cpufreq/policy*; do " +
        "echo \"P \${p##*/} \$(cat \$p/scaling_cur_freq 2>/dev/null) \$(cat \$p/scaling_max_freq 2>/dev/null)\"; " +
        "cat \$p/stats/time_in_state 2>/dev/null; done"
    /**
     * Light CPU read between system reads ("Chuyên sâu", 1.0.17): per-core /proc/stat lines and each
     * policy's time_in_state, for the busy-weighted clock of "% sức thực".
     */
    const val CPU_LITE = "echo @@LSTAT; grep '^cpu[0-9]' /proc/stat; echo @@LFREQ; for p in /sys/devices/system/cpu/cpufreq/policy*; do " +
        "echo \"P \${p##*/}\"; cat \$p/stats/time_in_state 2>/dev/null; done"
    /** Pressure stall totals (µs) of CPU, memory and I/O. */
    const val PSI = "grep -H '' /proc/pressure/cpu /proc/pressure/memory /proc/pressure/io 2>&1"
    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /**
     * CPU time of every thread of [pkg]'s main process (read-only /proc files). [pkg] must be a
     * plain package name; anything else gives null and is never sent.
     */
    fun threads(pkg: String, names: Boolean, useStat: Boolean): String? {
        if (!PKG.matches(pkg)) return null
        val run = if (useStat) "grep -H '' /proc/\$p/task/*/stat 2>/dev/null" else "grep -H '' /proc/\$p/task/*/schedstat 2>/dev/null"
        val comm = if (names && !useStat) "; grep -H '' /proc/\$p/task/*/comm 2>/dev/null" else ""
        return "p=\$(pidof -s $pkg); if [ -n \"\$p\" ]; then echo \"PID \$p\"; $run$comm; fi"
    }

    // --- GPU clock through perfetto (traced_probes reads what SELinux denies the shell) ---
    const val PERFETTO_OUT = "/data/misc/perfetto-traces/opm_gpu.pftrace"
    private const val PERFETTO_PROBE_OUT = "/data/misc/perfetto-traces/opm_gpu_probe.pftrace"
    private const val PERFETTO_PID = "/data/local/tmp/opm_perfetto.pid"

    /** Trace config: GPU clock-change events + devfreq polling only. Read-only; nothing is tuned. */
    fun perfettoConfig(durationMs: Long, stream: Boolean, wide: Boolean = false, cpu: Boolean = false): String =
        "buffers { size_kb: 2048 fill_policy: RING_BUFFER } " +
            "data_sources { config { name: \"linux.ftrace\" ftrace_config { ftrace_events: \"power/gpu_frequency\" ftrace_events: \"kgsl/kgsl_gpu_frequency\" ftrace_events: \"power/gpu_work_period\" ftrace_events: \"kgsl/kgsl_pwrlevel\"" +
                (if (wide) " ftrace_events: \"kgsl/*\" ftrace_events: \"power/clock_set_rate\"" else "") +
                (if (cpu) " ftrace_events: \"power/cpu_frequency\"" else "") + " } } } " +
            "data_sources { config { name: \"linux.sys_stats\" sys_stats_config { devfreq_period_ms: 500 } } } " +
            "duration_ms: $durationMs" +
            if (stream) " write_into_file: true file_write_period_ms: 1000 flush_period_ms: 1000 max_file_size_bytes: 64000000" else ""

    /**
     * Starts a background trace (at most 2 h) that appends to [PERFETTO_OUT] every second.
     * Prints "PID <pid>", perfetto's own messages, then "FILE <size>" when the trace file exists.
     *
     * 1.0.19: perfetto's output is taken through a pipe. On the OnePlus 13 redirecting it into a
     * file under /data/local/tmp gave an empty file (the log said "không chạy được perfetto: PID"),
     * most likely because SELinux does not let the perfetto domain write there; the scan's trace,
     * which pipes, worked. Traces left by earlier failed starts are stopped first (`pkill` only
     * reaches the shell user's own perfetto processes).
     */
    val PERFETTO_START = perfettoStart(false)

    /** The benchmark's trace (1.0.22): the same, plus CPU clock changes, for about 2 minutes at most. */
    val PERFETTO_START_BENCH = perfettoStart(true)

    private fun perfettoStart(cpu: Boolean) = "[ -f $PERFETTO_PID ] && kill \$(cat $PERFETTO_PID) 2>/dev/null; pkill -x perfetto 2>/dev/null; rm -f $PERFETTO_OUT; " +
        "rm -f $PERFETTO_PID; echo '${perfettoConfig(if (cpu) 120_000 else 7_200_000, true, cpu = cpu)}' | timeout 6 perfetto --txt -c - -o $PERFETTO_OUT --background 2>&1 | " +
        // 1.0.20: read at most three lines, each with a time limit, so a perfetto that hangs (or a
        // background process that keeps the pipe open) cannot hold the sampler; the pid is the first line that is a number
        "(read -t 4 A; read -t 1 B; read -t 1 C; for L in \"\$A\" \"\$B\" \"\$C\"; do case \"\$L\" in ''|*[!0-9]*) ;; *) echo \$L > $PERFETTO_PID; break;; esac; done; echo \"OUT \$A | \$B | \$C\"); " +
        "echo PID \$(cat $PERFETTO_PID 2>/dev/null); sleep 0.5; echo FILE \$(stat -c %s $PERFETTO_OUT 2>/dev/null)"
    /** Stops the background trace and deletes its file. */
    const val PERFETTO_STOP = "[ -f $PERFETTO_PID ] && kill \$(cat $PERFETTO_PID) 2>/dev/null; pkill -x perfetto 2>/dev/null; rm -f $PERFETTO_PID $PERFETTO_PID.err $PERFETTO_OUT; echo stopped"
    /**
     * Capability scan: a 2.5 s trace, then its size and bytes (base64).
     * 1.0.20: perfetto is stopped after 7 s if it hangs (the scan of 1.0.19 timed out on the phone),
     * and at most 256 KiB of the trace are sent back.
     */
    val PERFETTO_PROBE = "echo @@LOG; rm -f $PERFETTO_PROBE_OUT; echo '${perfettoConfig(2500, false, wide = true)}' | timeout 7 perfetto --txt -c - -o $PERFETTO_PROBE_OUT 2>&1 | tail -3; " +
        "echo @@SIZE; stat -c %s $PERFETTO_PROBE_OUT 2>&1; echo @@DATA; head -c 262144 $PERFETTO_PROBE_OUT 2>/dev/null | base64; rm -f $PERFETTO_PROBE_OUT"

    /** Bytes of the running trace from the 4 KiB block that holds [offset]: "SIZE n" then base64. */
    fun perfettoRead(offset: Long, blocks: Int = 0): String {
        val blk = maxOf(0L, offset) / 4096
        // [blocks] > 0 (benchmark): at most that many 4 KiB blocks, so one answer stays under the 4 MiB limit of a shell reply
        return "echo SIZE \$(stat -c %s $PERFETTO_OUT 2>/dev/null); dd if=$PERFETTO_OUT bs=4096 skip=$blk${if (blocks > 0) " count=$blocks" else ""} 2>/dev/null | base64"
    }

    const val BATTERY_SYSFS = "cd /sys/class/power_supply/battery 2>&1 && for f in voltage_now current_now charge_counter " +
        "charge_full charge_full_design capacity temp status; do echo \"\$f=\$(cat \$f 2>&1)\"; done"

    /** Lets the app read foreground-app events itself (cheaper than dumpsys) and draw the overlay. */
    /**
     * 1.0.18: `pm grant` first. On OxygenOS 16 the shell uid may not change app-op modes
     * ("uid 2000 does not have android.permission.MANAGE_APP_OPS_MODES"), but both permissions are
     * "development" permissions that `pm grant` can give; with the app-op left at its default mode,
     * Android then decides by the granted permission. `appops set` stays as a second try, quietly.
     */
    const val GRANT_SELF = "pm grant $SELF android.permission.PACKAGE_USAGE_STATS 2>&1 | grep -v '^\$' | head -3 | tr '\\n' ' ' | cut -c1-300; " +
        "pm grant $SELF android.permission.SYSTEM_ALERT_WINDOW 2>/dev/null; " +
        "appops set $SELF GET_USAGE_STATS allow 2>/dev/null; appops set $SELF SYSTEM_ALERT_WINDOW allow 2>/dev/null; " +
        "pm grant $SELF android.permission.POST_NOTIFICATIONS 2>/dev/null; echo done"

    /**
     * Fixed table of GPU nodes probed (existence is never assumed). 1.0.27 adds the publicly
     * documented nodes of other GPU families next to Adreno/kgsl: the Arm Mali kbase driver
     * (`utilization`, `cur_freq`/`clock`), Samsung's `/sys/kernel/gpu` (Exynos), MediaTek's GED
     * module, HiSilicon's devfreq governor. Formats: "percent" = one number 0–100, "gpubusy" =
     * "busy total", "first" = several numbers of which the first is the load %.
     */
    object GpuNodes {
        val BUSY = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage" to "percent",
            "/sys/class/kgsl/kgsl-3d0/gpubusy" to "gpubusy",
            "/sys/kernel/gpu/gpu_busy" to "percent",                       // Adreno (newer) and Exynos
            "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load" to "percent",
            "/sys/class/misc/mali0/device/utilization" to "percent",       // Mali kbase (Exynos, Tensor, Kirin, MediaTek)
            "/sys/kernel/ged/hal/gpu_utilization" to "first",              // MediaTek GED: "loading block idle"
            "/sys/module/ged/parameters/gpu_loading" to "percent",         // MediaTek GED
            "/sys/class/devfreq/gpufreq/mali_ondemand/utilisation" to "percent", // HiSilicon Kirin
        )
        val CLOCK = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/kernel/gpu/gpu_clock",                                    // Adreno (newer) and Exynos
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/clock_mhz",
            "/sys/class/misc/mali0/device/cur_freq",                        // Mali kbase with devfreq
            "/sys/class/misc/mali0/device/clock",                           // Mali kbase on Exynos
            "/sys/kernel/ged/hal/current_freqency",                         // MediaTek GED (spelled this way): "opp_index kHz"
        )
        val MAXCLOCK = listOf("/sys/class/kgsl/kgsl-3d0/max_gpuclk", "/sys/kernel/gpu/gpu_max_clock")
        fun allowed(path: String) = BUSY.any { it.first == path } || path in CLOCK || path in MAXCLOCK || DEVFREQ_NODE.matches(path) || MALI_NODE.matches(path)
    }

    /**
     * 1.0.27, capability scan only: Mali platform devices are named after their bus address
     * (`1c500000.mali` on a Pixel, `13000000.mali` on a MediaTek phone), so they are found by glob.
     */
    const val MALI_HUNT = "for f in /sys/devices/platform/*mali*/utilization /sys/devices/platform/soc/*mali*/utilization " +
        "/sys/devices/platform/*mali*/cur_freq /sys/devices/platform/soc/*mali*/cur_freq /sys/devices/platform/*mali*/clock; do " +
        "echo \"\$f=\$(cat \$f 2>&1 | head -1)\"; done 2>&1 | head -20"
    private val MALI_NODE = Regex("^/sys/devices/platform/(soc/)?[A-Za-z0-9.,:_@-]*mali[A-Za-z0-9.,:_@-]*/(utilization|cur_freq|clock)$")

    /**
     * 1.0.27: kernel thermal zones, for phones whose Thermal HAL does not report CPU or GPU
     * temperatures. One "type value" line per zone (value in m°C on almost every kernel).
     */
    const val THERMAL_ZONES = "for z in /sys/class/thermal/thermal_zone*; do echo \"\$(cat \$z/type 2>/dev/null) \$(cat \$z/temp 2>/dev/null)\"; done 2>/dev/null | head -160"

    /** 1.0.27, capability report only: every power supply the kernel exposes, and Android's own battery dump. */
    const val POWER_SUPPLIES = "for d in /sys/class/power_supply/*; do echo \"\${d##*/}: type=\$(cat \$d/type 2>/dev/null) cur=\$(cat \$d/current_now 2>&1 | head -1) " +
        "volt=\$(cat \$d/voltage_now 2>&1 | head -1) temp=\$(cat \$d/temp 2>/dev/null)\"; done 2>&1 | head -12; " +
        "dumpsys battery 2>&1 | grep -iE 'level|voltage|temperature|current|technology' | head -10"

    /**
     * 1.0.18, capability scan only: what else could give the GPU clock on this firmware. Lists the
     * kgsl trace events the kernel has, the devfreq devices, and tries to read each one's cur_freq.
     */
    const val GPU_HUNT = "echo @@TRACEFS; ls /sys/kernel/tracing/events/kgsl 2>&1 | head -60 | tr '\\n' ' '; echo; " +
        "echo @@DEVFREQ; for f in /sys/class/devfreq/*/cur_freq; do echo \"\$f=\$(cat \$f 2>&1 | head -1)\"; done 2>&1 | head -30"

    /** 1.0.33 (root): kgsl busy time per clock level (µs, cumulative), its clock table and the driver's max clock. */
    const val KGSL = "/sys/class/kgsl/kgsl-3d0"
    const val KGSL_CS = "$KGSL/gpu_clock_stats"
    const val KGSL_CLOCK_STATS_PROBE = "echo @@TABLE; cat $KGSL/freq_table_mhz 2>/dev/null || cat $KGSL/gpu_available_frequencies 2>&1; " +
        "echo @@STATS; cat $KGSL_CS 2>&1; echo @@MAX; cat $KGSL/max_clock_mhz 2>&1"

    /** A devfreq clock node found by [GPU_HUNT] (the device name is firmware-specific, so it is pattern-checked). */
    private val DEVFREQ_NODE = Regex("^/sys/class/devfreq/[A-Za-z0-9.,:_@-]+/cur_freq$")

    /** Reads every candidate GPU node once, printing "@@<path>" headers (capability scan). */
    val PROBE_GPU: String = (GpuNodes.BUSY.map { it.first } + GpuNodes.CLOCK + GpuNodes.MAXCLOCK)
        .joinToString("; ") { "echo '@@$it'; cat '$it' 2>&1; cat '$it' 2>&1" }

    /** HWC layer table rows of [pkg]'s SurfaceView (render size). [full] = the whole dump, for firmware without --hwclayers. */
    fun hwcLayers(pkg: String, full: Boolean): String? {
        if (!PKG.matches(pkg)) return null
        return "dumpsys SurfaceFlinger${if (full) "" else " --hwclayers"} 2>/dev/null | grep -F -A2 'SurfaceView[$pkg/' | head -40"
    }

    fun sfLatency(layer: String): String? = LayerResolver.quote(layer)?.let { "dumpsys SurfaceFlinger --latency $it" }

    /**
     * One sampling round in a single exec (one process spawn instead of several).
     * Sections: @@FLIP (composited-frame counter), @@SF (frame timestamps), @@STAT (/proc/stat), @@GPU, @@GPUWORK,
     * @@GPUCLK, @@THERMAL, @@FREQ (CPU clocks), @@PSI (pressure stall), @@THREADS (game threads), @@GPUFREQ (perfetto GPU clock).
     */
    fun tick(layer: String?, cpu: Boolean, gpuBusy: String?, gpuClock: String?, thermal: Boolean, flips: Boolean = false,
             gpuWork: Boolean = false, culprits: Boolean = false, threads: String? = null, gpuFreqOffset: Long? = null,
             cpuLite: Boolean = false, thermalZones: Boolean = false, gpuClockStats: Boolean = false): String {
        val parts = ArrayList<String>()
        if (flips) parts += "echo @@FLIP; $SF_FLIP"
        if (layer != null) sfLatency(layer)?.let { parts += "echo @@SF; $it" }
        if (cpu) parts += "echo @@STAT; cat /proc/stat"
        else if (cpuLite) parts += CPU_LITE
        if (gpuBusy != null && GpuNodes.allowed(gpuBusy)) parts += "echo @@GPU; cat '$gpuBusy' 2>&1"
        if (gpuWork) parts += "echo @@GPUWORK; $GPU_WORK 2>&1"
        if (gpuClock != null && GpuNodes.allowed(gpuClock)) parts += "echo @@GPUCLK; cat '$gpuClock' 2>&1"
        if (gpuClockStats) parts += "echo @@GPUCS; cat $KGSL_CS 2>&1; echo @@GPUTL; cat $KGSL/thermal_pwrlevel 2>&1"
        if (thermal) parts += "echo @@THERMAL; $THERMAL"
        if (thermal && thermalZones) parts += "echo @@TZONES; $THERMAL_ZONES"
        if (culprits) { parts += "echo @@FREQ; $CPU_FREQ"; parts += "echo @@PSI; $PSI" }
        if (threads != null) parts += "echo @@THREADS; $threads"
        if (gpuFreqOffset != null) parts += "echo @@GPUFREQ; ${perfettoRead(gpuFreqOffset)}"
        return parts.joinToString("; ")
    }
}
