package com.opmonitor.performance.core

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Records an uncaught exception to a private file before the process dies, so the next launch
 * can show it and the user can copy it. Nothing is sent anywhere.
 */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "last_crash.txt")

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
                file(app).writeText(
                    "Monitor $version · ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${Build.DISPLAY}\n" +
                        "Thời điểm: ${Fmt.dateTime(System.currentTimeMillis())} · luồng: ${thread.name}\n\n" + sw +
                        "\n--- Nhật ký gần nhất ---\n" + DiagLog.dump().takeLast(4000)
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Returns the last crash report and deletes it. */
    fun take(ctx: Context): String? {
        val f = file(ctx)
        if (!f.exists()) return null
        return runCatching { f.readText() }.getOrNull().also { f.delete() }
    }
}
