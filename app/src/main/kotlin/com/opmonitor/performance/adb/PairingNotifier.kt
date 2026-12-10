package com.opmonitor.performance.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import com.opmonitor.performance.OpmApp
import com.opmonitor.performance.R
import com.opmonitor.performance.core.DiagLog

/**
 * Pairing without leaving Settings: the "Pair device with pairing code" dialog closes when the
 * user switches apps, so the code is typed into this notification's inline reply field while
 * the dialog stays open. The pairing port is discovered automatically via mDNS.
 */
object PairingNotifier {
    const val CHANNEL = "pairing"
    const val ID = 41
    private const val KEY_CODE = "code"
    private const val ACTION = "com.opmonitor.performance.PAIR_CODE"

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ghép nối gỡ lỗi không dây", NotificationManager.IMPORTANCE_HIGH))
    }

    fun showInput(ctx: Context, message: String = "Mở Gỡ lỗi không dây → \"Ghép nối thiết bị bằng mã\", rồi nhập mã 6 số vào đây.") {
        ensureChannel(ctx)
        val intent = Intent(ACTION).setClass(ctx, PairingReceiver::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 1, intent, (1 shl 25) /* FLAG_MUTABLE, Android 12+; ignored before */ or PendingIntent.FLAG_UPDATE_CURRENT)
        val input = RemoteInput.Builder(KEY_CODE).setLabel("Mã ghép nối 6 số").build()
        val action = Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat), "Nhập mã ghép nối", pi)
            .addRemoteInput(input).build()
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Ghép nối Monitor")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .addAction(action)
            .setOngoing(true)
            .setOnlyAlertOnce(false)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ID, n)
    }

    private const val WAIT_CHANNEL = "pairing_wait"
    private val watch = java.util.concurrent.atomic.AtomicInteger()
    /** How long the app waits for the pairing dialog after the button was pressed. */
    const val WATCH_MS = 180_000L

    /**
     * 1.0.23, like Shizuku: a quiet "searching" notification now; the moment this phone shows a
     * pairing code (its `_adb-tls-pairing._tcp` service appears), the code field pops up as a
     * heads-up notification over Settings, so the code can be read and typed at the same time.
     * [find] blocks until the pairing port is found or the time is over (null).
     */
    fun watchForCode(ctx: Context, find: (Long) -> Int?) {
        val app = ctx.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(WAIT_CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(WAIT_CHANNEL, "Đang chờ mã ghép nối", NotificationManager.IMPORTANCE_LOW))
        val text = "Bật Gỡ lỗi không dây → \"Ghép nối thiết bị bằng mã ghép nối\". Khi mã hiện ra, ô nhập mã sẽ tự nảy lên."
        nm.notify(ID, Notification.Builder(app, WAIT_CHANNEL).setSmallIcon(R.drawable.ic_stat).setContentTitle("Đang chờ mã ghép nối…")
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setOngoing(true).setProgress(0, 0, true).build())
        val mine = watch.incrementAndGet()
        Thread({
            val port = runCatching { find(WATCH_MS) }.getOrNull()
            if (watch.get() != mine) return@Thread // a newer press took over, or pairing already went on
            DiagLog.i("pair", if (port != null) "Thấy mã ghép nối (cổng $port): hiện ô nhập mã" else "Chưa thấy mã ghép nối sau ${WATCH_MS / 1000} s: vẫn hiện ô nhập mã")
            // a new notification on the high-importance channel is what makes it pop up
            nm.cancel(ID)
            showInput(app, if (port != null) "Nhập mã 6 số đang hiện trên màn hình vào đây." else "Chưa thấy mã ghép nối. Mở \"Ghép nối thiết bị bằng mã ghép nối\" rồi nhập mã 6 số vào đây.")
        }, "opm-pair-watch").start()
    }

    /** Stops waiting for the code (a result or the connection came first). */
    fun stopWatch() { watch.incrementAndGet() }

    fun showResult(ctx: Context, ok: Boolean, text: String) {
        ensureChannel(ctx)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (ok) "Ghép nối thành công" else "Ghép nối chưa thành công")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ID, n)
        if (!ok) showInputLater(ctx, text)
    }

    private fun showInputLater(ctx: Context, reason: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ showInput(ctx, "$reason\nNhập lại mã:") }, 2500)
    }

    fun cancel(ctx: Context) { stopWatch(); ctx.getSystemService(NotificationManager::class.java).cancel(ID) }

    fun codeFrom(intent: Intent): String? = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString()
}

class PairingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = PairingNotifier.codeFrom(intent) ?: return
        PairingNotifier.stopWatch()
        val app = context.applicationContext as OpmApp
        val pending: PendingResult? = goAsync()  // null only when called outside a broadcast (tests)
        runCatching { PairingNotifier.showResult(context, true, "Đang ghép nối với mã $code…") }
        Thread({
            try {
                val r = app.adb.pairBlocking(code, null)
                if (r.isSuccess) PairingNotifier.showResult(context, true, "Đã ghép nối. Bạn có thể quay lại Monitor.")
                else PairingNotifier.showResult(context, false, r.exceptionOrNull()?.message ?: "Lỗi không rõ")
            } catch (t: Throwable) {
                DiagLog.e("pair", "Ghép nối lỗi", t)
                runCatching { PairingNotifier.showResult(context, false, "Lỗi: " + (t.message ?: t.javaClass.simpleName)) }
            } finally { pending?.finish() }
        }, "opm-pair").start()
    }
}
