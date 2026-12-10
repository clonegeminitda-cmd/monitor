package com.opmonitor.performance.core

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Vietnamese number formatting (decimal comma) and "—" for values that were not measured. */
object Fmt {
    const val NA = "—"
    private val sym = DecimalFormatSymbols(Locale("vi", "VN")).apply { decimalSeparator = ','; groupingSeparator = '.' }
    private val f0 = DecimalFormat("#,##0", sym)
    private val f1 = DecimalFormat("#,##0.0", sym)
    private val f2 = DecimalFormat("#,##0.00", sym)

    fun n(v: Double?, decimals: Int = 1): String = when {
        v == null || v.isNaN() || v.isInfinite() -> NA
        decimals <= 0 -> f0.format(v)
        decimals == 1 -> f1.format(v)
        else -> f2.format(v)
    }

    fun pct(v: Double?, decimals: Int = 0) = if (v == null || v.isNaN()) NA else n(v, decimals) + "%"
    fun temp(v: Double?) = if (v == null || v.isNaN()) NA else n(v, 1) + "°C"
    fun watt(v: Double?) = if (v == null || v.isNaN()) NA else n(v, 2) + " W"

    fun duration(seconds: Long): String {
        val h = seconds / 3600; val m = (seconds % 3600) / 60; val s = seconds % 60
        return when { h > 0 -> "%dh%02dm".format(h, m); m > 0 -> "%dm%02ds".format(m, s); else -> "${s}s" }
    }

    fun clock(seconds: Long): String {
        val h = seconds / 3600; val m = (seconds % 3600) / 60; val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    fun dateTime(ms: Long): String = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale("vi", "VN")).format(Date(ms))
    fun date(ms: Long): String = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("vi", "VN")).format(Date(ms))
    fun fileStamp(ms: Long): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(ms))
}
