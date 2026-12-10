package com.opmonitor.performance.adb

import org.conscrypt.Conscrypt
import org.junit.AfterClass
import org.junit.BeforeClass
import java.security.Security
import javax.net.ssl.SSLSocket

/**
 * Same TLS tests as [AdbProtocolTest], but with Conscrypt (BoringSSL) as the TLS provider on both
 * ends. Android's own TLS stack is Conscrypt and adbd uses BoringSSL, so this is much closer to
 * the phone than the JDK's TLS. The pairing key is the real RFC 5705 exported keying material.
 */
class ConscryptAdbProtocolTest : AdbProtocolTest() {
    companion object {
        private val provider = Conscrypt.newProvider()
        @JvmStatic @BeforeClass fun installConscrypt() { Security.insertProviderAt(provider, 1) }
        @JvmStatic @AfterClass fun removeConscrypt() { Security.removeProvider(provider.name) }
    }

    override fun export(ssl: SSLSocket, label: String, len: Int): ByteArray =
        Conscrypt.exportKeyingMaterial(ssl, label, null, len)
}
