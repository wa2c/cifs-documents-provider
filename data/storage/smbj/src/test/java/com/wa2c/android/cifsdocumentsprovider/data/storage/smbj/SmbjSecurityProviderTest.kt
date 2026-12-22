package com.wa2c.android.cifsdocumentsprovider.data.storage.smbj

import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.security.jce.JceMac
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbjSecurityProviderTest {

    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun mac(provider: com.hierynomus.security.SecurityProvider, name: String, key: ByteArray, data: ByteArray): ByteArray {
        return provider.getMac(name).run {
            init(key)
            update(data, 0, data.size)
            doFinal()
        }
    }

    @Test
    fun aesCmac_rfc4493() {
        // RFC 4493 Example 2. (The platform one on Android, BouncyCastle on JVM without it)
        val key = hex("2b7e151628aed2a6abf7158809cf4f3c")
        val data = hex("6bc1bee22e409f96e93d7e117393172a")
        assertArrayEquals(hex("070a16b46b4d4144f79bdd9dd04a287c"), mac(SmbjSecurityProvider(), "AesCmac", key, data))
    }

    @Test
    fun hmacSha256_platform() {
        val provider = SmbjSecurityProvider()
        assertTrue(provider.getMac("HmacSHA256") is JceMac)

        // RFC 4231 Test Case 2
        val key = "Jefe".toByteArray()
        val data = "what do ya want for nothing?".toByteArray()
        val expected = hex("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843")
        assertArrayEquals(expected, mac(provider, "HmacSHA256", key, data))
        assertArrayEquals(expected, mac(BCSecurityProvider(), "HmacSHA256", key, data))
    }

    @Test
    fun others_delegated() {
        // Not in the platform. (NTLM)
        val digest = SmbjSecurityProvider().getDigest("MD4")
        val data = "abc".toByteArray()
        digest.update(data)
        assertArrayEquals(hex("a448017aaf21d8525fc10ae87aa6729d"), digest.digest())
    }
}
