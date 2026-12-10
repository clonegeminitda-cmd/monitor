package com.opmonitor.performance.core

/** How a value was obtained (MeasurementQualityEngine vocabulary). */
enum class Validity(val vi: String) {
    DIRECT("Đo trực tiếp"),
    CALCULATED("Tính từ dữ liệu đo"),
    ESTIMATED("Ước tính"),
    MISSING("Thiếu dữ liệu"),
    PERMISSION_DENIED("Không đủ quyền"),
    UNSUPPORTED("Firmware không hỗ trợ"),
    TEMP_UNAVAILABLE("Tạm thời không có"),
    INVALID("Giá trị không hợp lệ");

    val hasValue get() = this == DIRECT || this == CALCULATED || this == ESTIMATED
}

/**
 * One metric reading. [value] is null whenever [validity] has no value — missing data is
 * never encoded as 0.
 */
data class Reading(
    val metricId: String,
    val value: Double?,
    val unit: String,
    val timestampNs: Long,
    val sourceId: String,
    val method: String,
    val validity: Validity,
    val estimated: Boolean = validity == Validity.ESTIMATED,
    val errorReason: String? = null,
) {
    val ok get() = value != null && validity.hasValue

    companion object {
        fun missing(metricId: String, unit: String, ts: Long, source: String, validity: Validity, reason: String) =
            Reading(metricId, null, unit, ts, source, "", validity, false, reason)
    }
}

/** Capability scan entry: whether a metric source works on this firmware, and why not. */
data class Capability(
    val id: String,
    val label: String,
    val status: Validity,
    val source: String,
    val detail: String,
)
