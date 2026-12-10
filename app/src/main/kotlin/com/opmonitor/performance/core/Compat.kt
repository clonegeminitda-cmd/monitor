package com.opmonitor.performance.core

import android.os.Build

/**
 * Android 11–14 support (1.0.27, minSdk 30). Everything that needs a newer API than Android 11
 * goes through here or through an SDK_INT check next to it; `./gradlew compileKotlin
 * -Popm.auditApi=11-robolectric-6757853` lists every such place.
 */
object Compat {
    /** SDK level; a plain JVM test without the framework counts as the newest. */
    val sdk: Int = runCatching { Build.VERSION.SDK_INT }.getOrDefault(Int.MAX_VALUE)

    /** SoC model (`Build.SOC_MODEL`, Android 12+); the board/hardware name before that. */
    fun socModel(): String = if (sdk >= 31) Api31.socModel() else (Build.BOARD.takeIf { it.isNotBlank() && it != Build.UNKNOWN } ?: Build.HARDWARE)

    private object Api31 { fun socModel(): String = Build.SOC_MODEL }
}
