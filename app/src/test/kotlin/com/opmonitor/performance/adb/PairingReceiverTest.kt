package com.opmonitor.performance.adb

import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import com.opmonitor.performance.OpmApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The notification reply path must never crash the app, whatever the pairing outcome. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = OpmApp::class, manifest = Config.NONE)
class PairingReceiverTest {
    private fun replyIntent(code: String): Intent {
        val app = RuntimeEnvironment.getApplication()
        val intent = Intent().setClass(app, PairingReceiver::class.java)
        val results = Bundle().apply { putCharSequence("code", code) }
        RemoteInput.addResultsToIntent(arrayOf(RemoteInput.Builder("code").build()), intent, results)
        return intent
    }

    @Test fun codeReplyWithoutWirelessDebuggingFailsGracefully() {
        val app = RuntimeEnvironment.getApplication() as OpmApp
        assertEquals("123456", PairingNotifier.codeFrom(replyIntent("123456")))
        val errors = ArrayList<Throwable>()
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> errors += e }
        try {
            PairingReceiver().onReceive(app, replyIntent("123456"))
            // No adbd/mDNS in the test: pairing must end with a failure status, not an exception.
            val deadline = System.currentTimeMillis() + 30_000
            fun pairThreadAlive() = Thread.getAllStackTraces().keys.any { it.name == "opm-pair" && it.isAlive }
            Thread.sleep(200)
            while (pairThreadAlive() && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(100)
            }
            assertTrue("pairing thread still running", !pairThreadAlive())
            shadowOf(Looper.getMainLooper()).idle()
        } finally { Thread.setDefaultUncaughtExceptionHandler(prev) }
        assertTrue("uncaught: $errors", errors.isEmpty())
        assertTrue(app.adb.status.state != AdbManager.State.PAIRING)
    }

    @Test fun shortCodeIsRejectedBeforeNetwork() {
        val app = RuntimeEnvironment.getApplication() as OpmApp
        assertTrue(app.adb.pairBlocking("12a", null).isFailure)
    }
}
