package com.wa2c.android.cifsdocumentsprovider.data.storage.apache

import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils.normalizePrivateKey
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.BEROctetString
import org.bouncycastle.asn1.BERSequence
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyPairGenerator
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class PrivateKeyNormalizerTest {

    private val passphrase = "test-passphrase"

    /** Encrypted PKCS#8 key (DER) generated for each test */
    private val derKey: ByteArray by lazy {
        val algorithm = "PBEWithHmacSHA512AndAES_256"
        val privateKey = KeyPairGenerator.getInstance("RSA").run {
            initialize(2048)
            generateKeyPair().private
        }
        val secretKey = SecretKeyFactory.getInstance(algorithm).generateSecret(PBEKeySpec(passphrase.toCharArray()))
        val cipher = Cipher.getInstance(algorithm).apply { init(Cipher.ENCRYPT_MODE, secretKey) }
        // PBES2 AlgorithmIdentifier
        val parameters = ASN1Sequence.getInstance(cipher.parameters.encoded)
        val algorithmId = if (parameters.getObjectAt(0) is ASN1ObjectIdentifier) {
            parameters
        } else {
            DERSequence(arrayOf(PKCSObjectIdentifiers.id_PBES2, parameters))
        }
        DERSequence(arrayOf(algorithmId, DEROctetString(cipher.doFinal(privateKey.encoded)))).getEncoded("DER")
    }

    /** Same key whose encrypted data is a constructed OCTET STRING */
    private val berKey: ByteArray by lazy {
        val sequence = ASN1Sequence.getInstance(derKey)
        val data = ASN1OctetString.getInstance(sequence.getObjectAt(1)).octets
        BERSequence(arrayOf(sequence.getObjectAt(0), BEROctetString(arrayOf(DEROctetString(data))))).getEncoded("BER")
    }

    private fun ByteArray.toPem(): ByteArray {
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(this)
        return "-----BEGIN ENCRYPTED PRIVATE KEY-----\n$body\n-----END ENCRYPTED PRIVATE KEY-----\n".toByteArray()
    }

    private fun loadByJSch(key: ByteArray) {
        JSch().addIdentity("test", key, null, passphrase.toByteArray())
    }

    @Test
    fun berKey_isReadableAfterNormalization() {
        loadByJSch(derKey.toPem())
        assertThrows(JSchException::class.java) { loadByJSch(berKey.toPem()) }
        val normalized = normalizePrivateKey(berKey.toPem())
        assertArrayEquals(derKey.toPem(), normalized)
        loadByJSch(normalized)
    }

    @Test
    fun otherKeys_areReturnedAsIs() {
        val der = derKey.toPem()
        assertSame(der, normalizePrivateKey(der))
        val openSsh = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----\n".toByteArray()
        assertSame(openSsh, normalizePrivateKey(openSsh))
        val broken = "broken".toByteArray().toPem()
        assertSame(broken, normalizePrivateKey(broken))
    }

}
