package com.wa2c.android.cifsdocumentsprovider.data.storage.jcifsng

import com.wa2c.android.cifsdocumentsprovider.data.storage.jcifsng.utils.JCifsNgCryptoProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class JCifsNgCryptoProviderTest {

    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun aesCmac_rfc4493() {
        // As JCIFS-ng signs SMB 3 messages. (The platform one on Android, BouncyCastle on JVM without it)
        val mac = Mac.getInstance("AESCMAC", JCifsNgCryptoProvider())
        mac.init(SecretKeySpec(hex("2b7e151628aed2a6abf7158809cf4f3c"), "HMAC"))
        mac.update(hex("6bc1bee22e409f96e93d7e117393172a"))
        assertArrayEquals(hex("070a16b46b4d4144f79bdd9dd04a287c"), mac.doFinal())
    }

    @Test
    fun md4_delegated() {
        // Not in the platform. (NTLM)
        val digest = MessageDigest.getInstance("MD4", JCifsNgCryptoProvider())
        assertArrayEquals(hex("a448017aaf21d8525fc10ae87aa6729d"), digest.digest("abc".toByteArray()))
    }
}
