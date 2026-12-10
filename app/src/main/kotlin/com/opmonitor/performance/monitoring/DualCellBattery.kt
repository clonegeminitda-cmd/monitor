package com.opmonitor.performance.monitoring

import kotlin.math.abs

/**
 * OnePlus 13 dual-cell (2S, ~2 x 3000 mAh, marketed "6000 mAh equivalent") power model.
 *
 * BatteryManager / power_supply values on series-cell phones can be reported in two domains:
 *   (a) "equivalent single cell": voltage ~3.4–4.6 V and charge/current scaled to the 6000 mAh
 *       equivalent  -> P = V x I is already the pack power;
 *   (b) "pack": voltage ~6.8–9.2 V with the real 3000 mAh pack current -> P = V x I;
 *   (c) mixed: single-cell-level voltage but pack current/charge (3000 mAh scale)
 *       -> V x I is half of the real power, factor 2.
 * The domain is inferred from evidence (voltage level, full charge implied by charge counter and
 * level, and agreement between integrated current and the charge counter) — never assumed.
 */
class DualCellBatteryModel(
    nominalEquivalentMah: Double? = 6000.0,
) {
    /**
     * Rated capacity the phone advertises (the "equivalent" figure on a 2S phone); a 2S pack holds
     * half of it. 1.0.28: set from the phone's own power profile, so the capacity test works on
     * other phones too; null = unknown (the capacity test is skipped).
     */
    var nominalEquivalentMah: Double? = nominalEquivalentMah
    private val nominalPackMah get() = nominalEquivalentMah?.div(2)
    /** 1.0.28: what the phone model is known to need ([DualCellProfile]); used in "Tự động" before the measured evidence. */
    var device: DualCellProfile.Match? = null

    enum class Domain(val vi: String) {
        UNKNOWN("Chưa xác định"),
        EQUIVALENT_CELL("Quy đổi 1 cell (6000 mAh tương đương)"),
        PACK("Điện áp cả bộ pin (2 cell nối tiếp)"),
        MIXED_CELL_VOLTAGE_PACK_CURRENT("Điện áp 1 cell + dòng của bộ pin"),
    }

    enum class Confidence(val vi: String) { UNVERIFIED("Chưa xác minh"), LIKELY("Khả năng cao"), VERIFIED("Đã đối chiếu bộ đếm") }

    data class Calibration(
        val currentUnitIsMicroAmp: Boolean?,
        val dischargeIsNegative: Boolean?,
        val voltageLevel: String,
        val impliedFullMah: Double?,
        val counterAgreement: Double?,
        val domain: Domain,
        val factor: Double,
        val confidence: Confidence,
        val notes: List<String>,
    )

    data class Sample(
        val tNs: Long,
        val currentRaw: Long?,      // BATTERY_PROPERTY_CURRENT_NOW (documented µA; OEMs vary)
        val voltageMv: Int?,        // ACTION_BATTERY_CHANGED EXTRA_VOLTAGE
        val chargeCounterUah: Long?,
        val levelPct: Double?,
        val pluggedIn: Boolean,
    )

    private val unpluggedCurrents = ArrayList<Long>()
    private val anyCurrents = ArrayList<Long>()
    private val voltages = ArrayList<Int>()
    private val fullEstimates = ArrayList<Double>()
    // charge-counter agreement accumulators (unplugged only)
    private var integMah = 0.0
    private var ccStart: Long? = null
    private var ccLast: Long? = null
    private var prev: Sample? = null
    var override: Double? = null   // user override of the factor (1 or 2), null = auto

    fun add(s: Sample) {
        if (s.voltageMv != null && s.voltageMv > 0) { voltages += s.voltageMv; if (voltages.size > 600) voltages.removeAt(0) }
        if (s.currentRaw != null && s.currentRaw != Long.MIN_VALUE && s.currentRaw != 0L) {
            anyCurrents += s.currentRaw; if (anyCurrents.size > 600) anyCurrents.removeAt(0)
        }
        if (!s.pluggedIn && s.currentRaw != null && s.currentRaw != Long.MIN_VALUE && s.currentRaw != 0L) {
            unpluggedCurrents += s.currentRaw; if (unpluggedCurrents.size > 600) unpluggedCurrents.removeAt(0)
        }
        if (s.chargeCounterUah != null && s.chargeCounterUah > 0 && s.levelPct != null && s.levelPct >= 20) {
            fullEstimates += s.chargeCounterUah / 1000.0 / (s.levelPct / 100.0)
            if (fullEstimates.size > 120) fullEstimates.removeAt(0)
        }
        val p = prev
        val cal = calibrationBasics()
        if (p != null && !s.pluggedIn && !p.pluggedIn && cal.first != null) {
            val dtH = (s.tNs - p.tNs) / 3.6e12
            val ia = currentMa(p.currentRaw, cal.first, cal.second); val ib = currentMa(s.currentRaw, cal.first, cal.second)
            if (dtH > 0 && dtH < 10.0 / 3600 && ia != null && ib != null) {
                integMah += (ia + ib) / 2 * dtH  // discharge positive
                if (ccStart == null) ccStart = p.chargeCounterUah
                ccLast = s.chargeCounterUah
            } else resetAgreement()
        } else if (s.pluggedIn) resetAgreement()
        prev = s
    }

    private fun resetAgreement() { integMah = 0.0; ccStart = null; ccLast = null }

    private fun median(v: List<Long>): Long? = if (v.isEmpty()) null else v.sorted()[v.size / 2]

    /** (unit is µA?, discharge reported negative?) */
    private fun calibrationBasics(): Pair<Boolean?, Boolean?> {
        val m = median(unpluggedCurrents)
            ?: return (median(anyCurrents.map { abs(it) })?.let { it >= 10_000 }) to null
        // Under any real load a phone draws > 10 mA, so |value| < 10000 can only be mA.
        val micro = abs(m) >= 10_000
        return micro to (m < 0)
    }

    /** Discharge current in mA (positive = discharging), or null if unknown/unsupported. */
    fun currentMa(raw: Long?, micro: Boolean?, dischargeNegative: Boolean?): Double? {
        if (raw == null || raw == Long.MIN_VALUE || raw == Int.MIN_VALUE.toLong() || micro == null) return null
        val ma = if (micro) raw / 1000.0 else raw.toDouble()
        return if (dischargeNegative != false) -ma else ma
    }

    fun calibration(): Calibration {
        val (micro, neg) = calibrationBasics()
        val notes = ArrayList<String>()
        val vMed = median(voltages.map { it.toLong() })?.toDouble()?.div(1000.0)
        val vLevel = when {
            vMed == null -> "không có"
            vMed in 2.8..4.8 -> "mức 1 cell (%.2f V)".format(vMed)
            vMed in 5.6..9.6 -> "mức cả bộ pin (%.2f V)".format(vMed)
            else -> "bất thường (%.2f V)".format(vMed)
        }
        val full = if (fullEstimates.size >= 5) fullEstimates.sorted()[fullEstimates.size / 2] else null
        val cs = ccStart; val cl = ccLast
        val agreement = if (cs != null && cl != null && integMah >= 15.0) ((cs - cl) / 1000.0) / integMah else null

        if (micro == null) notes += "Chưa có mẫu dòng điện lúc rút sạc để xác định đơn vị và chiều dòng."
        else {
            notes += if (micro) "Dòng điện báo theo µA (đúng tài liệu Android)." else "Dòng điện có vẻ báo theo mA (khác tài liệu Android)."
            notes += if (neg == true) "Khi xả, dòng điện mang dấu âm (đúng quy ước Android)." else "Khi xả, dòng điện mang dấu dương: đã đảo dấu."
        }
        full?.let { notes += "Dung lượng đầy suy ra từ bộ đếm điện tích: ~%.0f mAh.".format(it) }
        agreement?.let { notes += "Tỷ lệ bộ đếm điện tích / tích phân dòng điện: %.2f.".format(it) }

        var domain = Domain.UNKNOWN
        var factor = 1.0
        var conf = Confidence.UNVERIFIED
        val eq = nominalEquivalentMah; val pack = nominalPackMah
        val fullIsEquivalent = full != null && eq != null && full in eq * 0.7..eq * 1.25
        val fullIsPack = full != null && pack != null && full in pack * 0.7..pack * 1.25
        val currentMatchesCounter = agreement != null && agreement in 0.8..1.25
        when {
            vMed != null && vMed in 5.6..9.6 -> { domain = Domain.PACK; factor = 1.0; conf = Confidence.LIKELY }
            vMed != null && vMed in 2.8..4.8 && fullIsEquivalent -> {
                domain = Domain.EQUIVALENT_CELL; factor = 1.0
                conf = if (currentMatchesCounter) Confidence.VERIFIED else Confidence.LIKELY
            }
            vMed != null && vMed in 2.8..4.8 && fullIsPack -> {
                domain = Domain.MIXED_CELL_VOLTAGE_PACK_CURRENT; factor = 2.0
                conf = if (currentMatchesCounter) Confidence.VERIFIED else Confidence.LIKELY
            }
            else -> notes += "Chưa đủ bằng chứng xác định miền đo: tạm dùng P = V × I (hệ số 1), đánh dấu chưa xác minh."
        }
        if (agreement != null && !currentMatchesCounter) {
            notes += "Dòng điện và bộ đếm điện tích không khớp nhau: công suất có thể lệch."
            if (conf == Confidence.VERIFIED) conf = Confidence.LIKELY
        }
        val dev = device
        if (override == null && dev != null) {
            val agrees = domain != Domain.UNKNOWN && factor == dev.factor
            if (domain != Domain.UNKNOWN && !agrees) notes += "Số đo gợi ý ×%.0f nhưng máy này đã được nhận diện: ưu tiên nhận diện.".format(factor)
            factor = dev.factor
            if (!agrees) conf = Confidence.LIKELY
            notes += "Nhận diện máy: ${dev.why} → ×%.0f.".format(dev.factor)
        }
        override?.let { factor = it; notes += "Đang dùng hệ số do bạn chọn: ×%.0f.".format(it) }
        return Calibration(micro, neg, vLevel, full, agreement, domain, factor, conf, notes)
    }

    /** Battery discharge power in W (positive = discharging, negative = charging), or null. */
    fun powerW(s: Sample, cal: Calibration = calibration()): Double? {
        val ma = currentMa(s.currentRaw, cal.currentUnitIsMicroAmp, cal.dischargeIsNegative) ?: return null
        val v = s.voltageMv ?: return null
        if (v <= 0) return null
        val w = v / 1000.0 * ma / 1000.0 * cal.factor
        return if (abs(w) > 60) null else w // > 60 W from a phone battery is not physical
    }
}

/**
 * 1.0.28: which phones need ×2 for battery power, by model. Only models whose factor was checked
 * on a real phone are listed (the OnePlus 13: single-cell voltage with the pack's current, the
 * owner compared it with an external meter and uses ×2). Every other phone is decided by the
 * measured evidence in [DualCellBatteryModel.calibration] against its own rated capacity.
 */
object DualCellProfile {
    class Match(val factor: Double, val why: String)

    private val confirmed = mapOf(
        "CPH2653" to "OnePlus 13", "CPH2655" to "OnePlus 13", "CPH2649" to "OnePlus 13", "PJZ110" to "OnePlus 13",
    )

    fun detect(manufacturer: String?, model: String?): Match? {
        val m = model?.trim()?.uppercase() ?: return null
        val name = confirmed[m] ?: return null
        return Match(2.0, "$name ($m) dùng 2 cell nối tiếp, Android báo điện áp 1 cell với dòng của cả bộ pin")
    }

    /** Rated capacity (mAh) from the phone's power profile, the figure Android's battery stats use; null when hidden. */
    fun ratedCapacityMah(ctx: android.content.Context): Double? = runCatching {
        val c = Class.forName("com.android.internal.os.PowerProfile")
        val o = c.getConstructor(android.content.Context::class.java).newInstance(ctx)
        (c.getMethod("getBatteryCapacity").invoke(o) as Double).takeIf { it in 1000.0..20000.0 }
    }.getOrNull()
}
