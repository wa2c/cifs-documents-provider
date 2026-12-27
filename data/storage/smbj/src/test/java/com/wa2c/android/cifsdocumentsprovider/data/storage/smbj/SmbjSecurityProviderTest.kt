package com.wa2c.android.cifsdocumentsprovider.data.storage.smbj

import com.hierynomus.security.Cipher
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.security.jce.JceMac
import com.wa2c.android.cifsdocumentsprovider.data.storage.smbj.utils.SmbjSecurityProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.spec.GCMParameterSpec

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
    fun aesGcm_platform() {
        // GCM spec (McGrew & Viega) Test Case 3
        val key = hex("feffe9928665731c6d6a8f9467308308")
        val nonce = hex("cafebabefacedbaddecaf888")
        val plain = hex("d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a721c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b391aafd255")
        val cipher = hex("42831ec2217774244b7221b784d0d49ce3aa212f2c02a4e035c17e2329aca12e21d514b25466931c7d8f6a5aac84aa051ba30b396a0aac973d58e091473f5985")
        val tag = hex("4d5c2af327cd64a62cf35abd2ba6fab4")
        val name = "AES/GCM/NoPadding"

        // Encrypt as SMBJ does
        val encrypted = SmbjSecurityProvider().getAEADBlockCipher(name).run {
            init(Cipher.CryptMode.ENCRYPT, key, GCMParameterSpec(128, nonce))
            doFinal(plain, 0, plain.size)
        }
        assertArrayEquals(cipher + tag, encrypted)

        // Decrypt as SMBJ does
        val decrypted = SmbjSecurityProvider().getAEADBlockCipher(name).run {
            init(Cipher.CryptMode.DECRYPT, key, GCMParameterSpec(128, nonce))
            val bytes = update(cipher, 0, cipher.size) ?: ByteArray(0)
            bytes + doFinal(tag, 0, tag.size)
        }
        assertArrayEquals(plain, decrypted)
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
