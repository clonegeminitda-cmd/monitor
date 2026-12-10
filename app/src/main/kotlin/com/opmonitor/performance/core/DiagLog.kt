package com.opmonitor.performance.core

import android.util.Log

/** Small in-memory diagnostic log shown on the "Thiết bị" screen (nothing leaves the phone). */
object DiagLog {
    private const val MAX = 300
    private val lines = ArrayDeque<String>()

    @Synchronized fun i(tag: String, msg: String) {
        Log.i("OPM/$tag", msg)
        if (lines.size >= MAX) lines.removeFirst()
        lines.addLast(Fmt.dateTime(System.currentTimeMillis()).substring(11) + " [$tag] " + msg)
    }

    fun e(tag: String, msg: String, t: Throwable? = null) =
        i(tag, msg + (t?.let { ": " + (it.message ?: it.javaClass.simpleName) } ?: ""))

    @Synchronized fun dump(): String = lines.joinToString("\n")
}
