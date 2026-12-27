package com.wa2c.android.cifsdocumentsprovider.data.storage.smbj

import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.Cipher
import com.hierynomus.security.SecurityException
import com.hierynomus.security.bc.BCSecurityProvider
import com.wa2c.android.cifsdocumentsprovider.data.storage.smbj.utils.AesCcmCipher
import com.wa2c.android.cifsdocumentsprovider.data.storage.smbj.utils.SmbjSecurityProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.spec.GCMParameterSpec
import kotlin.random.Random

class AesCcmCipherTest {

    private fun hex(text: String): ByteArray = text.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** Encrypt as SMBJ does */
    private fun AEADBlockCipher.encrypt(key: ByteArray, nonce: ByteArray, tagBits: Int, aad: ByteArray, plain: ByteArray): ByteArray {
        init(Cipher.CryptMode.ENCRYPT, key, GCMParameterSpec(tagBits, nonce))
        updateAAD(aad, 0, aad.size)
        return doFinal(plain, 0, plain.size)
    }

    /** Decrypt as SMBJ does */
    private fun AEADBlockCipher.decrypt(key: ByteArray, nonce: ByteArray, tagBits: Int, aad: ByteArray, encrypted: ByteArray): ByteArray {
        val tagSize = tagBits / 8
        init(Cipher.CryptMode.DECRYPT, key, GCMParameterSpec(tagBits, nonce))
        updateAAD(aad, 0, aad.size)
        val bytes = update(encrypted, 0, encrypted.size - tagSize) ?: ByteArray(0)
        return bytes + doFinal(encrypted, encrypted.size - tagSize, tagSize)
    }

    @Test
    fun rfc3610_packetVector1() {
        val key = hex("C0 C1 C2 C3 C4 C5 C6 C7 C8 C9 CA CB CC CD CE CF")
        val nonce = hex("00 00 00 03 02 01 00 A0 A1 A2 A3 A4 A5")
        val aad = hex("00 01 02 03 04 05 06 07")
        val plain = hex("08 09 0A 0B 0C 0D 0E 0F 10 11 12 13 14 15 16 17 18 19 1A 1B 1C 1D 1E")
        val expected = hex("58 8C 97 9A 61 C6 63 D2 F0 66 D0 C2 C0 F9 89 80 6D 5F 6B 61 DA C3 84 17 E8 D1 2C FD F9 26 E0")

        assertArrayEquals(expected, AesCcmCipher().encrypt(key, nonce, 64, aad, plain))
        assertArrayEquals(plain, AesCcmCipher().decrypt(key, nonce, 64, aad, expected))
    }

    @Test
    fun smb_sameAsBouncyCastle() {
        // SMB 3.0: 11 bytes nonce, 16 bytes tag, 32 bytes additional data
        val random = Random(1)
        listOf(0, 1, 15, 16, 17, 64, 1000, 131072 + 64, 1048576 + 3).forEach { size ->
            val key = random.nextBytes(16)
            val nonce = random.nextBytes(11)
            val aad = random.nextBytes(32)
            val plain = random.nextBytes(size)
            val bc = BCSecurityProvider().getAEADBlockCipher("AES/CCM/NoPadding")

            val encrypted = AesCcmCipher().encrypt(key, nonce, 128, aad, plain)
            assertArrayEquals("size=$size", bc.encrypt(key, nonce, 128, aad, plain), encrypted)
            assertArrayEquals("size=$size", plain, AesCcmCipher().decrypt(key, nonce, 128, aad, encrypted))
            assertArrayEquals("size=$size", plain, BCSecurityProvider().getAEADBlockCipher("AES/CCM/NoPadding").decrypt(key, nonce, 128, aad, encrypted))
        }
    }

    @Test
    fun tampered_fails() {
        val random = Random(2)
        val key = random.nextBytes(16)
        val nonce = random.nextBytes(11)
        val aad = random.nextBytes(32)
        val plain = random.nextBytes(100)
        val encrypted = AesCcmCipher().encrypt(key, nonce, 128, aad, plain)

        // Data, tag, additional data
        listOf(0, 99, 100, 115).forEach { index ->
            val tampered = encrypted.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows(SecurityException::class.java) { AesCcmCipher().decrypt(key, nonce, 128, aad, tampered) }
        }
        val tamperedAad = aad.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(SecurityException::class.java) { AesCcmCipher().decrypt(key, nonce, 128, tamperedAad, encrypted) }
    }

    @Test
    fun provider_usesThis() {
        assertTrue(SmbjSecurityProvider().getAEADBlockCipher("AES/CCM/NoPadding") is AesCcmCipher)
    }
}
