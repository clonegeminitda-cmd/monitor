package com.opmonitor.performance.ui

import android.content.Intent
import android.view.View
import android.widget.CheckBox
import com.opmonitor.performance.service.MonitorService

/** "Cài đặt": sampling, report defaults, overlay. Overlay changes apply live while measuring. */
class SettingsScreen(act: MainActivity) : Screen(act) {
    override val title = "Cài đặt"

    private fun overlayChanged() { MonitorService.instance?.applyOverlaySettings() }

    override fun build(): View = act.scroll(act.vbox(act.dp(16)) {
        val c = act
        val p = app.prefs

        addv(c.sectionTitle("ĐO"))
        addv(c.card {
            addv(c.text("Chế độ lấy mẫu", 15f))
            addv(c.chipNoteRow(listOf("Tiết kiệm", "Cân bằng", "Chuyên sâu"), p.samplingMode, { listOf(
                "Đọc CPU, GPU mỗi 2 giây. Nhẹ pin nhất.",
                "Đọc CPU, GPU mỗi giây.",
                "Đọc CPU 4 lần, GPU 2 lần mỗi giây. Bắt được giật lag ngắn, tốn pin hơn.")[it] }) { p.samplingMode = it }, top = c.dp(8))
            addv(c.divider(), h = 1, top = c.dp(12))
            addv(c.switchRow("Dùng quyền root", "Máy đã root thì đọc GPU, áp lực RAM bằng root, chính xác hơn.",
                "Chỉ dùng quyền shell qua gỡ lỗi không dây.", p.useRoot) { on ->
                p.useRoot = on
                app.io.execute { app.adb.disconnect(); app.adb.connectBlocking() }
            }, top = c.dp(4))
            addv(c.divider(), h = 1, top = c.dp(12))
            addv(c.sliderRow("Lưu phiên dài tối thiểu", 5, 120, p.minSessionSeconds, " giây", { "Phiên ngắn hơn $it giây không được lưu." }) { p.minSessionSeconds = it }, top = c.dp(4))
            addv(c.sliderRow("Bỏ giây đầu phiên", 0, 15, p.trimStartSeconds, " giây", { if (it == 0) "Tính từ giây đầu tiên." else "Không tính $it giây đầu, lúc game còn chuyển cảnh." }) { p.trimStartSeconds = it })
            addv(c.sliderRow("Bỏ giây cuối phiên", 0, 15, p.trimEndSeconds, " giây", { if (it == 0) "Tính đến giây cuối cùng." else "Không tính $it giây cuối, lúc hết trận hoặc với tay bấm dừng." }) { p.trimEndSeconds = it })
        })

        addv(c.sectionTitle("PIN KÉP (DUAL-CELL)"))
        addv(c.card {
            val bm = app.engine.batteryModel
            addv(c.chipNoteRow(listOf("Tự động", "Ép ×1", "Ép ×2"), p.powerFactorOverride, { i -> when (i) {
                1 -> "Công suất = điện áp × dòng, không nhân thêm."
                2 -> "Nhân đôi công suất, cho máy pin kép báo số của 1 cell."
                else -> bm.device?.let { "Máy được nhận diện là pin kép: dùng ×%.0f.".format(it.factor) }
                    ?: "Tự chọn theo số đo của máy, hiện đang ×%.0f.".format(bm.calibration().factor)
            } }) { p.powerFactorOverride = it; bm.override = if (it == 0) null else it.toDouble() })
        })

        addv(c.sectionTitle("LỚP PHỦ FPS"))
        val ov = c.vbox()
        addv(c.card {
            if (!act.canOverlay()) {
                addv(c.text("Chưa có quyền \"Hiển thị trên ứng dụng khác\".", 14f, C.YELLOW))
                addv(c.button("Cấp quyền lớp phủ", false) { act.requestOverlay() }, top = c.dp(8), bottom = c.dp(8))
            }
            addv(ov)
            ov.addv(c.text("Kiểu", 15f), top = c.dp(8))
            val proBox = c.vbox()
            ov.addv(c.chipNoteRow(listOf("Mini", "Chuẩn", "Pro"), p.overlayMode, { listOf(
                "Chỉ FPS và frame time.",
                "FPS, frame time, vòng CPU/GPU và nhiệt pin.",
                "Tự chọn mục hiện ở bên dưới.")[it] }) { p.overlayMode = it; proBox.visibility = if (it == 2) View.VISIBLE else View.GONE; overlayChanged() }, top = c.dp(8))
            proBox.visibility = if (p.overlayMode == 2) View.VISIBLE else View.GONE
            ov.addv(proBox, top = c.dp(4))
            val items = listOf(
                "fps" to "FPS", "ft" to "Frame time", "low1" to "1% Low (từ đầu phiên)", "cpu" to "Vòng CPU tổng %", "prime" to "Nhân Prime %",
                "gpu" to "Vòng GPU %", "gpumhz" to "Xung GPU", "ram" to "Vòng RAM %", "temp" to "Nhiệt pin", "tcpu" to "Nhiệt CPU", "tgpu" to "Nhiệt GPU", "power" to "Công suất pin",
                "time" to "Thời gian phiên", "freq" to "Xung cụm Prime",
            )
            items.chunked(2).forEach { pair ->
                proBox.addv(c.hbox {
                    pair.forEach { (k, label) ->
                        addv(CheckBox(c).apply {
                            text = label; setTextColor(C.TEXT); textSize = 14f; isChecked = p.overlayItem(k)
                            setOnCheckedChangeListener { _, b -> p.setOverlayItem(k, b); overlayChanged() }
                        }, 0, weight = 1f)
                    }
                    if (pair.size == 1) addv(View(c), 0, weight = 1f)
                })
            }
            ov.addv(c.divider(), h = 1, top = c.dp(10))
            ov.addv(c.text("Vòng CPU hiển thị", 15f), top = c.dp(4))
            ov.addv(c.chipNoteRow(listOf("Sức thực", "CPU bận"), p.cpuRing, { listOf(
                "Sức CPU đang chạy / sức tối đa. Không đo được xung nhịp thì tự chuyển sang CPU bận.",
                "Thời gian CPU có việc, không xét xung nhịp.")[it] }) { p.cpuRing = it; overlayChanged() }, top = c.dp(8))
            ov.addv(c.text("Vòng GPU hiển thị", 15f), top = c.dp(10))
            ov.addv(c.chipNoteRow(listOf("Sức thực", "GPU bận"), p.gpuRing, { listOf(
                "Sức GPU đang chạy / sức tối đa. Không đo được xung nhịp thì tự chuyển sang GPU bận.",
                "Thời gian GPU có việc, không xét xung nhịp.")[it] }) { p.gpuRing = it; overlayChanged() }, top = c.dp(8))
            ov.addv(c.divider(), h = 1, top = c.dp(10))
            ov.addv(c.switchRow("Đường FPS 30 giây", "Hiện FPS 30 giây gần nhất ở đáy lớp phủ.", "Không hiện đường FPS.", p.overlayFpsLine) { p.overlayFpsLine = it; overlayChanged() })
            ov.addv(c.sliderRow("Độ đậm", 20, 100, p.overlayAlpha, "%") { p.overlayAlpha = it; overlayChanged() }, top = c.dp(4))
            ov.addv(c.sliderRow("Cỡ chữ", 70, 160, p.overlayScale, "%") { p.overlayScale = it; overlayChanged() })
            ov.addv(c.text("Màu nhãn", 15f), top = c.dp(4))
            ov.addv(c.chipRow(listOf("Trắng", "Xanh dương", "Xanh lá", "Vàng"), p.overlayColor) { p.overlayColor = it; overlayChanged() }, top = c.dp(8))
            ov.addv(c.switchRow("Nền tối", "Có nền tối sau chữ, dễ đọc trên cảnh sáng.", "Chữ hiện thẳng trên game, không có nền.", p.overlayBackground) { p.overlayBackground = it; overlayChanged() }, top = c.dp(6))
            ov.addv(c.switchRow("Xếp ngang", "Mọi mục nằm trên một dòng.", "Mỗi mục một dòng.", p.overlayHorizontal) { p.overlayHorizontal = it; overlayChanged() })
            ov.addv(c.switchRow("Khóa vị trí, chạm xuyên qua", "Đo được 2 giây thì lớp phủ khóa, chạm xuyên xuống game. Dừng đo bằng thông báo.", "Lớp phủ luôn kéo và chạm được.", p.overlayLocked) { p.overlayLocked = it; overlayChanged() })
        })

        addv(c.sectionTitle("QUYỀN RIÊNG TƯ"))
        addv(c.card {
            addv(c.text("App không gửi dữ liệu đi đâu. Dữ liệu chỉ ra ngoài khi bạn tự xuất.", 13f, C.SUB))
            addv(c.button("Mở trang thông tin app (quyền, bộ nhớ)", false) {
                runCatching { act.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + act.packageName))) }
            }, top = c.dp(10))
        })
        addv(c.text("Monitor ${runCatching { act.packageManager.getPackageInfo(act.packageName, 0).versionName }.getOrNull() ?: ""}", 12f, C.SUB, gravity = android.view.Gravity.CENTER), top = c.dp(16))
    })
}
