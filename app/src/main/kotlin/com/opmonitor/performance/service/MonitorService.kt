package com.opmonitor.performance.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import com.opmonitor.performance.OpmApp
import com.opmonitor.performance.R
import com.opmonitor.performance.core.Fmt
import com.opmonitor.performance.monitoring.LiveSnapshot
import com.opmonitor.performance.overlay.OverlayController
import com.opmonitor.performance.ui.MainActivity

/**
 * Foreground service (type specialUse) that keeps the overlay on screen. It lives from "Hiện lớp
 * phủ" to "Ẩn lớp phủ"; measuring runs only between two taps on the overlay (or the
 * notification's button; with the lock on, the notification only stops and the start is a tap on the overlay). Started only
 * from the visible activity, as Android 14+ requires.
 *
 * The notification is ongoing, but Android 14+ still lets the user swipe away a foreground-service
 * notification. Its deleteIntent (ACTION_REPOST) puts it straight back while the overlay is shown,
 * so it only really goes away with "Ẩn lớp phủ" (ACTION_STOP).
 */
class MonitorService : Service() {
    private lateinit var app: OpmApp
    private var overlay: OverlayController? = null
    private var lastNotifyMs = 0L
    private var lastRunning: Boolean? = null
    private val listener: (LiveSnapshot) -> Unit = { s -> overlay?.update(s); maybeNotify(s) }

    companion object {
        private const val OLD_CHANNEL = "monitor"
        /** 1.0.26: default importance without sound, so Android no longer files it under "Silent" where the stop button is hard to find. */
        private const val CHANNEL = "monitor_controls"
        /** Heads-up shown for a few seconds when a measurement starts with the lock on. */
        private const val ALERT_CHANNEL = "monitor_started"
        private const val ID = 7
        private const val ALERT_ID = 8
        private const val ALERT_MS = 6000L
        /** Hides the overlay and ends the service (a running measurement is stopped and saved). */
        const val ACTION_STOP = "com.opmonitor.performance.STOP"
        /** Starts or stops measuring (notification button). */
        const val ACTION_TOGGLE = "com.opmonitor.performance.TOGGLE"
        /** Sent by the notification's deleteIntent when it is swiped away: post it again. */
        const val ACTION_REPOST = "com.opmonitor.performance.REPOST"
        fun start(ctx: Context) = ctx.startForegroundService(Intent(ctx, MonitorService::class.java))
        fun stop(ctx: Context) = ctx.startService(Intent(ctx, MonitorService::class.java).setAction(ACTION_STOP))
        /** Running instance (main thread only): non-null while the overlay is shown. */
        @Volatile var instance: MonitorService? = null; private set
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        app = application as OpmApp
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        runCatching { nm.deleteNotificationChannel(OLD_CHANNEL) }
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Điều khiển đo (Dừng đo, Ẩn lớp phủ)", NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null); enableVibration(false) })
        if (nm.getNotificationChannel(ALERT_CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Báo đã bắt đầu đo (khi khóa lớp phủ)", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null); enableVibration(false) })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            app.engine.stop(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY // onDestroy releases the trace
        }
        if (intent?.action == ACTION_REPOST) {
            // swiped away by mistake: the overlay is still on screen, so the controls come back
            if (overlay != null) repost() else stopSelf() // never revive a service whose overlay is gone
            return START_NOT_STICKY
        }
        // the "specialUse" type exists from Android 14; before that a typeless foreground service is what the manifest means
        if (com.opmonitor.performance.core.Compat.sdk >= 34) startForeground(ID, notification(app.engine.running, null), 1 shl 30 /* FOREGROUND_SERVICE_TYPE_SPECIAL_USE */)
        else startForeground(ID, notification(app.engine.running, null))
        app.engine.addListener(listener)
        if (overlay == null && android.provider.Settings.canDrawOverlays(this)) {
            overlay = OverlayController(this, app.prefs) { toggleMeasuring() }.also { it.show() }
            app.io.execute { app.engine.prewarmTrace() } // GPU clock known from the first second of a session
        }
        // 1.0.23: with the lock on, the notification only stops a measurement; starting is a tap on the overlay
        if (intent?.action == ACTION_TOGGLE && (app.engine.running || !app.prefs.overlayLocked)) toggleMeasuring()
        return START_NOT_STICKY
    }

    /** Tap on the overlay: start measuring the app in front, or stop and save. */
    fun toggleMeasuring() {
        if (app.engine.running) app.engine.stop() else app.engine.start()
        lastNotifyMs = 0
        repost(null)
        val nm = getSystemService(NotificationManager::class.java)
        if (app.engine.running && app.prefs.overlayLocked) nm.notify(ALERT_ID, startedAlert()) else nm.cancel(ALERT_ID)
    }

    /**
     * 1.0.26: with the lock on the overlay stops taking taps 2 s after the start, so a heads-up
     * with the stop button pops up for a few seconds to show where stopping now lives.
     */
    private fun startedAlert(): Notification {
        val toggle = PendingIntent.getService(this, 2, Intent(this, MonitorService::class.java).setAction(ACTION_TOGGLE), PendingIntent.FLAG_IMMUTABLE)
        val text = "Lớp phủ khóa sau 2 giây. Muốn dừng: bấm Dừng đo ở đây, hoặc kéo thanh thông báo xuống."
        return Notification.Builder(this, ALERT_CHANNEL).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Đã bắt đầu đo").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_STATUS).setTimeoutAfter(ALERT_MS).setAutoCancel(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat), "Dừng đo", toggle).build())
            .build()
    }

    private var lastText: String? = null
    private fun repost(text: String? = lastText) {
        lastText = text
        getSystemService(NotificationManager::class.java).notify(ID, notification(app.engine.running, text))
    }

    /** Re-reads overlay preferences (mode, alpha, scale, lock, rings, FPS line). */
    fun applyOverlaySettings() { overlay?.applySettings(); repost(null) }

    private fun notification(running: Boolean, text: String?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val toggle = PendingIntent.getService(this, 2, Intent(this, MonitorService::class.java).setAction(ACTION_TOGGLE), PendingIntent.FLAG_IMMUTABLE)
        val hide = PendingIntent.getService(this, 1, Intent(this, MonitorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val repost = PendingIntent.getService(this, 3, Intent(this, MonitorService::class.java).setAction(ACTION_REPOST), PendingIntent.FLAG_IMMUTABLE)
        val locked = app.prefs.overlayLocked
        val icon = Icon.createWithResource(this, R.drawable.ic_stat)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (running) "Monitor đang đo" else "Monitor · lớp phủ đang hiện")
            .setContentText(text ?: when {
                locked && running -> "Lớp phủ đang khóa · bấm Dừng đo bên dưới để lưu"
                locked -> "Chạm lớp phủ để bắt đầu đo (sau 2 giây đo lớp phủ sẽ khóa)"
                running -> "Chạm lớp phủ hoặc bấm Dừng đo để lưu"
                else -> "Chạm lớp phủ hoặc bấm Bắt đầu đo"
            })
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setDeleteIntent(repost)
            .setCategory(Notification.CATEGORY_SERVICE)
            .apply { if (com.opmonitor.performance.core.Compat.sdk >= 31) Api31.immediate(this) }
            .apply { if (running || !locked) addAction(Notification.Action.Builder(icon, if (running) "Dừng đo" else "Bắt đầu đo", toggle).build()) }
            .addAction(Notification.Action.Builder(icon, "Ẩn lớp phủ", hide).build())
            .build()
    }

    private object Api31 { fun immediate(b: Notification.Builder) { b.setForegroundServiceBehavior(1 /* FOREGROUND_SERVICE_IMMEDIATE */) } }

    private fun maybeNotify(s: LiveSnapshot) {
        val now = System.currentTimeMillis()
        val changed = lastRunning != s.running
        if (changed && !s.running) getSystemService(NotificationManager::class.java).cancel(ALERT_ID)
        if (!changed && (!s.running || now - lastNotifyMs < 5000)) return
        lastRunning = s.running; lastNotifyMs = now
        val text = when {
            !s.running -> s.note
            s.recording -> "${s.label} · ${Fmt.n(s.fps, 0)} FPS · ${Fmt.clock(s.sessionSeconds.toLong())}"
            else -> s.fpsStatus
        }
        repost(text)
    }

    override fun onDestroy() {
        app.engine.removeListener(listener)
        getSystemService(NotificationManager::class.java).cancel(ALERT_ID)
        if (app.engine.running) app.engine.stop()
        // after the engine's own stop work (it runs on the sampler thread): 1 s later, off the main thread
        val a = app
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ a.io.execute { a.engine.releaseTrace() } }, 1000)
        overlay?.hide(); overlay = null
        if (instance === this) instance = null
        super.onDestroy()
    }
}
