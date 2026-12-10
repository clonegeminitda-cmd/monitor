package com.opmonitor.performance.adb

import android.net.ssl.SSLSockets
import com.opmonitor.performance.core.Compat
import com.opmonitor.performance.core.DiagLog
import java.security.Provider
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * TLS 1.3 for wireless debugging. Pairing needs the TLS "exported keying material"
 * (RFC 5705/8446), which the platform only offers from Android 12
 * (`SSLSockets.exportKeyingMaterial`). On Android 11 the app therefore uses its own copy of
 * Conscrypt (org.conscrypt, bundled in the APK with its native library), as Shizuku does.
 */
object Tls {
    /** The bundled Conscrypt provider on Android 11; null on Android 12+ (platform TLS is used). */
    private val bundled: Provider? by lazy {
        if (Compat.sdk >= 31) null
        else runCatching { Bundled.provider() }.onFailure { DiagLog.e("tls", "Không nạp được Conscrypt kèm app", it) }.getOrNull()
    }

    fun context(): SSLContext = bundled?.let { SSLContext.getInstance("TLSv1.3", it) } ?: SSLContext.getInstance("TLSv1.3")

    fun exportKeyingMaterial(s: SSLSocket, label: String, context: ByteArray?, len: Int): ByteArray =
        if (bundled != null) Bundled.export(s, label, context, len)
        else if (Compat.sdk >= 31) Platform.export(s, label, context, len)
        else throw AdbException("Android 11 cần thư viện TLS kèm app nhưng không nạp được (máy không phải ARM?)")

    private object Bundled {
        fun provider(): Provider = org.conscrypt.Conscrypt.newProvider()
        fun export(s: SSLSocket, label: String, context: ByteArray?, len: Int): ByteArray = org.conscrypt.Conscrypt.exportKeyingMaterial(s, label, context, len)
    }
    private object Platform {
        fun export(s: SSLSocket, label: String, context: ByteArray?, len: Int): ByteArray = SSLSockets.exportKeyingMaterial(s, label, context, len)
    }
}
