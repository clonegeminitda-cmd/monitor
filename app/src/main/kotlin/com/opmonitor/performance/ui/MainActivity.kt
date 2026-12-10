package com.opmonitor.performance.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.opmonitor.performance.OpmApp
import com.opmonitor.performance.service.MonitorService

/** A full-screen page inside MainActivity (simple View-based navigation, no fragments). */
abstract class Screen(val act: MainActivity) {
    abstract val title: String
    abstract fun build(): View
    /** Optional view at the right end of the title bar (e.g. a delete icon); the screen may hide/show it. */
    open val headerAction: View? get() = null
    open fun onShow() {}
    open fun onHide() {}
    val app get() = act.app
}

class MainActivity : Activity() {
    val app: OpmApp get() = application as OpmApp
    private lateinit var content: FrameLayout
    private lateinit var header: TextView
    private lateinit var actionSlot: FrameLayout
    private lateinit var backBtn: TextView
    private lateinit var nav: LinearLayout
    private val stack = ArrayList<Pair<Screen, View>>()
    private var tab = 0
    private var exportPayload: Pair<String, String>? = null
    /** Android 13+: predictive-back callback (an android.window.OnBackInvokedCallback); older versions use [onBackPressed]. */
    private val backCb: Any? by lazy { if (com.opmonitor.performance.core.Compat.sdk >= 33) Api33.callback { pop() } else null }
    private var backRegistered = false

    private val tabs = listOf("Đo", "Lịch sử", "Kết nối", "Cài đặt")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.BG) }
        // targetSdk 35+: edge-to-edge is enforced, so system bar insets are applied as padding.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val sb = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom); insets
        }
        val top = hbox {
            setPadding(dp(16), dp(10), dp(16), dp(6))
            backBtn = text("‹", 30f, C.TEXT).apply { setPadding(0, 0, dp(12), dp(4)); setOnClickListener { pop() }; visibility = View.GONE }
            addv(backBtn, ViewGroup.LayoutParams.WRAP_CONTENT)
            header = text("Monitor", 21f, C.TEXT, bold = true)
            addv(header, 0, weight = 1f)
            actionSlot = FrameLayout(this@MainActivity)
            addv(actionSlot, ViewGroup.LayoutParams.WRAP_CONTENT)
            val donateBtn = text("Xin Ăn", 13f, Color.WHITE, bold = true, gravity = Gravity.CENTER).apply {
                background = rounded(0xFFFF6D00.toInt(), dp(16).toFloat(), dp(1.5f), 0xFFFFD54F.toInt())
                setPadding(dp(12), dp(6), dp(12), dp(6))
                isClickable = true
                setOnClickListener { DonateDialog.show(this@MainActivity) }
            }
            addv(donateBtn, ViewGroup.LayoutParams.WRAP_CONTENT, start = dp(8))
        }
        root.addv(top)
        content = FrameLayout(this)
        root.addv(content, h = 0, weight = 1f)
        nav = hbox { setPadding(dp(8), dp(4), dp(8), dp(6)); setBackgroundColor(0xFF0B0F18.toInt()) }
        root.addv(nav)
        setContentView(root)
        renderNav()
        showTab(0)
        com.opmonitor.performance.core.CrashLog.take(this)?.let { showCrash(it) }
        // a runtime permission only from Android 13
        if (com.opmonitor.performance.core.Compat.sdk >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
    }

    private fun renderNav() {
        nav.removeAllViews()
        tabs.forEachIndexed { i, t ->
            val sel = i == tab
            nav.addv(text(t, 13.5f, if (sel) C.ACCENT else C.SUB, bold = sel, gravity = Gravity.CENTER).apply {
                setPadding(0, dp(10), 0, dp(10)); setOnClickListener { showTab(i) }
            }, 0, weight = 1f)
        }
    }

    fun showTab(i: Int) {
        tab = i
        stack.forEach { it.first.onHide() }
        stack.clear()
        renderNav()
        val s: Screen = when (i) { 0 -> HomeScreen(this); 1 -> HistoryScreen(this); 2 -> DeviceScreen(this); else -> SettingsScreen(this) }
        setRoot(s)
    }

    private fun setRoot(s: Screen) {
        val v = s.build()
        stack += s to v
        display()
    }

    fun push(s: Screen) {
        stack.lastOrNull()?.first?.onHide()
        stack += s to s.build()
        display()
    }

    fun pop(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.size - 1).first.onHide()
        display()
        return true
    }

    /** Rebuilds the current screen (after data changes). */
    fun refresh() {
        val (s, _) = stack.lastOrNull() ?: return
        s.onHide()
        stack[stack.size - 1] = s to s.build()
        display()
    }

    private fun display() {
        val (s, v) = stack.last()
        content.removeAllViews()
        (v.parent as? ViewGroup)?.removeView(v)
        content.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        header.text = s.title
        actionSlot.removeAllViews()
        s.headerAction?.let { a -> (a.parent as? ViewGroup)?.removeView(a); actionSlot.addView(a) }
        backBtn.visibility = if (stack.size > 1) View.VISIBLE else View.GONE
        s.onShow()
        val needBack = stack.size > 1
        val cb = backCb
        if (cb != null) {
            if (needBack && !backRegistered) { Api33.register(this, cb); backRegistered = true }
            if (!needBack && backRegistered) { Api33.unregister(this, cb); backRegistered = false }
        }
    }

    /** Android 11–12 (no predictive back): Back closes the open sub-screen first. */
    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() { if (stack.size > 1) pop() else super.onBackPressed() }

    private object Api33 {
        fun callback(f: () -> Unit): Any = android.window.OnBackInvokedCallback { f() }
        fun register(a: android.app.Activity, cb: Any) = a.onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb as android.window.OnBackInvokedCallback)
        fun unregister(a: android.app.Activity, cb: Any) = a.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb as android.window.OnBackInvokedCallback)
    }

    override fun onResume() { super.onResume(); stack.lastOrNull()?.first?.onShow() }
    override fun onPause() { stack.lastOrNull()?.first?.onHide(); super.onPause() }

    // ---- helpers used by screens -------------------------------------------------------------

    /** Shown once after the app crashed, so the user can copy the report and send it. */
    private fun showCrash(report: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Lần trước app bị lỗi")
            .setMessage("Bấm Sao chép rồi gửi nội dung này để sửa lỗi:\n\n" + report.take(3000))
            .setPositiveButton("Sao chép") { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("OPM crash", report))
                toast("Đã sao chép báo lỗi")
            }
            .setNegativeButton("Đóng", null).show()
    }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    fun canOverlay() = Settings.canDrawOverlays(this)

    fun requestOverlay() {
        toast("Cho phép \"Hiển thị trên ứng dụng khác\" để bật lớp phủ FPS.")
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    fun openDeveloperOptions() {
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            .onFailure { toast("Không mở được Tùy chọn nhà phát triển. Hãy bật nó trước (Giới thiệu thiết bị → Phiên bản → chạm 7 lần Số hiệu bản dựng).") }
    }

    /** The overlay is the start/stop control, so it needs the "display over other apps" permission. */
    fun showOverlay() {
        if (!canOverlay()) { requestOverlay(); return }
        MonitorService.start(this)
    }

    fun hideOverlay() = MonitorService.stop(this)

    val overlayShown get() = MonitorService.instance != null

    /** Storage Access Framework: the user picks the destination; no storage permission needed. */
    fun exportFile(name: String, mime: String, body: String) {
        exportPayload = name to body
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name), 77)
    }

    @Deprecated("Activity result API (no AndroidX in this build)")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 77 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val body = exportPayload?.second ?: return
            app.io.execute {
                val r = runCatching { contentResolver.openOutputStream(uri)!!.use { it.write(body.toByteArray(Charsets.UTF_8)) } }
                runOnUiThread { toast(if (r.isSuccess) "Đã xuất ${exportPayload?.first}" else "Xuất thất bại: ${r.exceptionOrNull()?.message}") }
            }
        }
    }
}
