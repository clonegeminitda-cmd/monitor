package com.opmonitor.performance.core

import android.content.Context
import android.content.SharedPreferences

/** Persistent settings. Defaults are documented in README_VI.md. */
class Prefs(ctx: Context) {
    val sp: SharedPreferences = ctx.getSharedPreferences("opm", Context.MODE_PRIVATE)

    private fun int(k: String, d: Int) = sp.getInt(k, d)
    private fun bool(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun put(k: String, v: Any?) = sp.edit().apply {
        when (v) { is Int -> putInt(k, v); is Boolean -> putBoolean(k, v); is String -> putString(k, v); is Float -> putFloat(k, v); null -> remove(k) }
    }.apply()

    /** 0 = tiết kiệm, 1 = cân bằng, 2 = chuyên sâu */
    var samplingMode: Int get() = int("sampling", 1); set(v) = put("sampling", v)
    var targetFps: Int get() = int("targetFps", 45); set(v) = put("targetFps", v)
    /** temperature series shown on the report chart: 0 pin, 1 CPU, 2 vỏ máy */
    var chartTempSource: Int get() = int("chartTemp", 0); set(v) = put("chartTemp", v)
    var minSessionSeconds: Int get() = int("minSession", 15); set(v) = put("minSession", v)
    /** Seconds cut from the end of every session (end screen, reaching for the stop button). */
    var trimEndSeconds: Int get() = int("trimEnd", 5); set(v) = put("trimEnd", v)
    /** Seconds dropped from the start of each session (the tap that starts it, the game settling). */
    var trimStartSeconds: Int get() = int("trimStart", 3); set(v) = put("trimStart", v)
    /** 0 = tự động, 1 = ×1, 2 = ×2 */
    var powerFactorOverride: Int get() = int("powerFactor", 0); set(v) = put("powerFactor", v)

    /** 0 mini, 1 chuẩn, 2 pro */
    var overlayMode: Int get() = int("ovMode", 1); set(v) = put("ovMode", v)
    var overlayAlpha: Int get() = int("ovAlpha", 80); set(v) = put("ovAlpha", v)
    var overlayScale: Int get() = int("ovScale", 100); set(v) = put("ovScale", v)
    var overlayLocked: Boolean get() = bool("ovLock", false); set(v) = put("ovLock", v)
    var overlayBackground: Boolean get() = bool("ovBg", true); set(v) = put("ovBg", v)
    var overlayHorizontal: Boolean get() = bool("ovHoriz", false); set(v) = put("ovHoriz", v)
    /** 0 trắng, 1 xanh dương, 2 xanh lá, 3 vàng */
    var overlayColor: Int get() = int("ovColor", 0); set(v) = put("ovColor", v)
    /** Thin FPS line of the last 30 s at the bottom of the overlay. */
    var overlayFpsLine: Boolean get() = bool("ovFpsLine", true); set(v) = put("ovFpsLine", v)
    fun overlayItem(key: String): Boolean = bool("ovItem_$key", key !in setOf("ram", "freq", "gpumhz", "tgpu"))
    /** What the GPU ring shows: 0 = share of full capacity (busy × clock / max, like Game Assistant), 1 = busy time. */
    var gpuRing: Int get() = int("gpuRing", 0); set(v) = put("gpuRing", v)
    /** What the CPU ring shows: 0 = "sức thực" (busy × clock / max clock), 1 = busy time (like Scene). */
    var cpuRing: Int get() = int("cpuRing", 0); set(v) = put("cpuRing", v)
    /** Highest GPU clock seen through perfetto (MHz), so "share of capacity" uses the real maximum. */
    var gpuMaxSeenMhz: Int get() = int("gpuMaxSeen", 0); set(v) = put("gpuMaxSeen", v)
    /** Result of the 1-minute benchmark (JSON, see benchmark/Benchmark.kt); "" = never run or cleared. */
    var benchJson: String get() = sp.getString("bench", "") ?: ""; set(v) = put("bench", v)
    fun setOverlayItem(key: String, on: Boolean) = put("ovItem_$key", on)

    /** Start Scene's ADB mode (scene-daemon) every time wireless debugging connects. */
    var sceneAutoStart: Boolean get() = bool("sceneAuto", false); set(v) = put("sceneAuto", v)

    /** 1.0.33: read through su when the phone is rooted (the app's own su, else su from the shell). */
    var useRoot: Boolean get() = bool("useRoot", true); set(v) = put("useRoot", v)
    var paired: Boolean get() = bool("paired", false); set(v) = put("paired", v)
    var lastConnectPort: Int get() = int("lastPort", 0); set(v) = put("lastPort", v)
    var capabilityJson: String? get() = sp.getString("caps", null); set(v) = put("caps", v)
    var capabilityFingerprint: String? get() = sp.getString("capsFp", null); set(v) = put("capsFp", v)
}
