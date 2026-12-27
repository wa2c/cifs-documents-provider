package com.wa2c.android.cifsdocumentsprovider.data.storage.smbj.utils

import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.Cipher
import com.hierynomus.security.SecurityException
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-CCM (RFC 3610) with the platform AES-CTR and AES-CBC, which are much faster than the BouncyCastle AES.
 * The platform has no fast AES-CCM. The data is processed at the end, so update() returns no data.
 */
internal class AesCcmCipher : AEADBlockCipher {

    private var isEncrypt = true
    private var key: SecretKeySpec? = null
    private var nonce = ByteArray(0)
    private var tagLength = 0
    private val aad = ByteArrayOutputStream()
    private val data = ByteArrayOutputStream()

    override fun init(cryptMode: Cipher.CryptMode, bytes: ByteArray, gcmParameterSpec: GCMParameterSpec) {
        val nonce = gcmParameterSpec.iv
        val tagLength = gcmParameterSpec.tLen / 8
        if (nonce.size !in 7..13) throw SecurityException("Invalid nonce length: ${nonce.size}")
        if (tagLength !in 4..16 || tagLength % 2 != 0) throw SecurityException("Invalid tag length: $tagLength")
        this.isEncrypt = cryptMode == Cipher.CryptMode.ENCRYPT
        this.key = SecretKeySpec(bytes, "AES")
        this.nonce = nonce.copyOf()
        this.tagLength = tagLength
        reset()
    }

    override fun updateAAD(aad: ByteArray, aadOffset: Int, aadLength: Int) {
        this.aad.write(aad, aadOffset, aadLength)
    }

    override fun update(`in`: ByteArray, inOffset: Int, inLength: Int): ByteArray {
        data.write(`in`, inOffset, inLength)
        return ByteArray(0)
    }

    override fun doFinal(`in`: ByteArray, inOffset: Int, inLength: Int): ByteArray {
        data.write(`in`, inOffset, inLength)
        val input = data.toByteArray()
        val aadBytes = aad.toByteArray()
        reset()

        try {
            return if (isEncrypt) {
                val tag = computeTag(aadBytes, input, input.size)
                val output = crypt(input, input.size, tagLength)
                xor(tag, s0(), 0, output, input.size, tagLength)
                output
            } else {
                if (input.size < tagLength) throw SecurityException("Data is too short.")
                val messageLength = input.size - tagLength
                val output = crypt(input, messageLength, 0)
                val expected = computeTag(aadBytes, output, messageLength)
                val actual = ByteArray(tagLength)
                xor(input.copyOfRange(messageLength, input.size), s0(), 0, actual, 0, tagLength)
                if (!MessageDigest.isEqual(expected.copyOf(tagLength), actual)) throw SecurityException("Authentication tag mismatch.")
                output
            }
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            throw SecurityException(e)
        }
    }

    override fun reset() {
        aad.reset()
        data.reset()
    }

    /** L: Length of the length field */
    private val lengthSize: Int get() = 15 - nonce.size

    /** Counter block A_i */
    private fun counter(i: Int): ByteArray {
        return ByteArray(BLOCK_SIZE).also {
            it[0] = (lengthSize - 1).toByte()
            nonce.copyInto(it, 1)
            it[BLOCK_SIZE - 1] = i.toByte()
        }
    }

    /** S_0 = E(K, A_0), to encrypt the tag */
    private fun s0(): ByteArray {
        return javax.crypto.Cipher.getInstance(ECB).run {
            init(javax.crypto.Cipher.ENCRYPT_MODE, key)
            doFinal(counter(0))
        }
    }

    /** Encrypt or decrypt the message with the counter from A_1. */
    private fun crypt(input: ByteArray, length: Int, extraSize: Int): ByteArray {
        val output = ByteArray(length + extraSize)
        if (length > 0) {
            javax.crypto.Cipher.getInstance(CTR).run {
                init(javax.crypto.Cipher.ENCRYPT_MODE, key, IvParameterSpec(counter(1)))
                doFinal(input, 0, length, output, 0)
            }
        }
        return output
    }

    /** CBC-MAC of B_0, the additional data and the message. (Not encrypted) */
    private fun computeTag(aadBytes: ByteArray, message: ByteArray, messageLength: Int): ByteArray {
        val b0 = ByteArray(BLOCK_SIZE)
        b0[0] = ((if (aadBytes.isNotEmpty()) 0x40 else 0) or (((tagLength - 2) / 2) shl 3) or (lengthSize - 1)).toByte()
        nonce.copyInto(b0, 1)
        var length = messageLength.toLong()
        for (i in BLOCK_SIZE - 1 downTo 1 + nonce.size) {
            b0[i] = length.toByte()
            length = length ushr 8
        }
        if (length != 0L) throw SecurityException("Data is too long.")

        // The encoded length of the additional data
        val aadLengthBytes = when {
            aadBytes.isEmpty() -> ByteArray(0)
            aadBytes.size < 0xFF00 -> byteArrayOf((aadBytes.size ushr 8).toByte(), aadBytes.size.toByte())
            else -> byteArrayOf(0xFF.toByte(), 0xFE.toByte(), (aadBytes.size ushr 24).toByte(), (aadBytes.size ushr 16).toByte(), (aadBytes.size ushr 8).toByte(), aadBytes.size.toByte())
        }
        val aadBlockSize = padded(aadLengthBytes.size + aadBytes.size)
        val input = ByteArray(BLOCK_SIZE + aadBlockSize + padded(messageLength))
        b0.copyInto(input, 0)
        aadLengthBytes.copyInto(input, BLOCK_SIZE)
        aadBytes.copyInto(input, BLOCK_SIZE + aadLengthBytes.size)
        message.copyInto(input, BLOCK_SIZE + aadBlockSize, 0, messageLength)

        val encrypted = javax.crypto.Cipher.getInstance(CBC).run {
            init(javax.crypto.Cipher.ENCRYPT_MODE, key, IvParameterSpec(ByteArray(BLOCK_SIZE)))
            doFinal(input)
        }
        return encrypted.copyOfRange(encrypted.size - BLOCK_SIZE, encrypted.size)
    }

    private fun padded(size: Int): Int = (size + BLOCK_SIZE - 1) / BLOCK_SIZE * BLOCK_SIZE

    private fun xor(a: ByteArray, b: ByteArray, offset: Int, output: ByteArray, outputOffset: Int, length: Int) {
        for (i in 0 until length) {
            output[outputOffset + i] = (a[offset + i].toInt() xor b[offset + i].toInt()).toByte()
        }
    }

    companion object {
        private const val BLOCK_SIZE = 16
        private const val ECB = "AES/ECB/NoPadding"
        private const val CTR = "AES/CTR/NoPadding"
        private const val CBC = "AES/CBC/NoPadding"

        /** True if the platform algorithms are available. */
        val isAvailable: Boolean by lazy {
            try {
                listOf(ECB, CTR, CBC).forEach { javax.crypto.Cipher.getInstance(it) }
                true
            } catch (e: Exception) {
                false
            }
        }
    }
}
